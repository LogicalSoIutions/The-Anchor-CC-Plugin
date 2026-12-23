package com.theanchor.events;

import com.theanchor.evidence.EventPipeline;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.BingoService;
import com.theanchor.service.BossRegistry;
import com.theanchor.service.PartyTracker;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.events.GameTick;
import net.runelite.client.eventbus.Subscribe;

/** Correlates reward signals on the client thread, where RuneLite delivers the observations. */
@Slf4j
@Singleton
public class RewardObservations
{
	private static final long MATCH_MILLIS = 8_000L;
	private static final long DELAYED_LOOT_MATCH_MILLIS = 30_000L;
	private static final long SIGNAL_SETTLE_MILLIS = 3_000L;
	private static final long BINGO_SETTLE_MILLIS = 4_000L;

	@Inject private Client client;
	@Inject private EventPipeline pipeline;
	@Inject private BingoService bingo;
	@Inject private PartyTracker parties;

	private final List<Reward> rewards = new ArrayList<>();
	private final List<Signal> signals = new ArrayList<>();

	void observeLoot(AnchorModels.Source source, List<AnchorModels.Item> items, List<AnchorModels.Item> eligible,
		Map<String, Object> lootDetails)
	{
		if (items.isEmpty() || client.getLocalPlayer() == null) return;
		long account = client.getAccountHash();
		int world = client.getWorld();
		long now = System.currentTimeMillis();
		Reward reward = matchingSignalOnlyReward(account, world, now, source, items);
		if (reward == null)
		{
			reward = new Reward(account, world, now, source, items, true);
			rewards.add(reward);
		}
		else
		{
			reward.actualLoot = true;
			reward.source = source;
			reward.items = items;
			reward.lastSignalAt = Math.max(reward.lastSignalAt, now);
		}
		reward.hasLoot = !eligible.isEmpty();
		if (reward.hasLoot || BossRegistry.isRaid(source.name))
			reward.party = parties.snapshot(source.name, false);

		List<AnchorModels.Item> matches = bingo.matchingItems(source.id, source.name, items);
		CompletableFuture<BufferedImage> proof = reward.hasLoot || !matches.isEmpty() ? pipeline.captureProof() : null;
		if (!matches.isEmpty()) offerBingo(reward, matches, "item", Map.of(), proof);
		if (reward.hasLoot)
			pipeline.captureObserved("loot", reward.id, groupTypes(reward, "loot"), source, eligible, lootDetails,
				true, reward.party, null, true, proof);
	}

	void observeCollectionLog(AnchorModels.Source source, List<AnchorModels.Item> items, Map<String, Object> details)
	{
		observeSignal("collection_log", source, items, details);
	}

	void observePet(AnchorModels.Source source, List<AnchorModels.Item> items, Map<String, Object> details)
	{
		observeSignal("pet", source, items, details);
	}

	private void observeSignal(String type, AnchorModels.Source source, List<AnchorModels.Item> items, Map<String, Object> details)
	{
		if (client.getLocalPlayer() == null) return;
		signals.add(new Signal(client.getAccountHash(), client.getWorld(), System.currentTimeMillis(),
			type, source, items, details, bingo.canCapture() ? bingo.rulesVersion() : null, pipeline.captureProof()));
	}

	@Subscribe public void onGameTick(GameTick event) { tick(System.currentTimeMillis()); }

	void tick(long now)
	{
		if (client.getLocalPlayer() == null) return;
		long account = client.getAccountHash();
		int world = client.getWorld();
		signals.removeIf(signal -> signal.account != account || signal.world != world);
		rewards.removeIf(reward -> reward.account != account || reward.world != world);
		// Prefer the game pet signal when the same pet also unlocked a log slot.
		resolveSignals("pet", now);
		resolveSignals("collection_log", now);
		for (Reward reward : rewards)
			if (reward.candidate != null && !reward.bingoCaptured
				&& now - reward.lastSignalAt >= BINGO_SETTLE_MILLIS
				&& signals.stream().noneMatch(signal -> matches(reward, signal))) captureBingo(reward);
		rewards.removeIf(reward -> now - reward.observedAt > (reward.actualLoot ? MATCH_MILLIS : DELAYED_LOOT_MATCH_MILLIS)
			&& (reward.candidate == null || reward.bingoCaptured)
			&& signals.stream().noneMatch(signal -> matches(reward, signal)));
	}

	public void reset()
	{
		signals.clear();
		rewards.clear();
	}

	private void resolveSignals(String type, long now)
	{
		for (Iterator<Signal> pending = signals.iterator(); pending.hasNext();)
		{
			Signal signal = pending.next();
			if (!type.equals(signal.type) || now - signal.observedAt < SIGNAL_SETTLE_MILLIS) continue;
			List<Reward> matches = matchingRewards(signal);
			Reward reward = matches.size() == 1 ? matches.get(0) : null;
			if (reward == null && now - signal.observedAt < MATCH_MILLIS) continue;
			resolveSignal(signal, reward, matches.size() > 1);
			pending.remove();
		}
	}

	private void resolveSignal(Signal signal, Reward reward, boolean ambiguous)
	{
		if (reward == null)
		{
			reward = new Reward(signal.account, signal.world, signal.observedAt, signal.source, signal.items, false);
			rewards.add(reward);
		}
		reward.lastSignalAt = Math.max(reward.lastSignalAt, signal.observedAt);
		if (!reward.signalTypes.contains(signal.type)) reward.signalTypes.add(signal.type);

		if (!reward.actualLoot && signal.source != null && (reward.source == null || sourceKey(reward.source).isEmpty()))
			reward.source = signal.source;
		AnchorModels.Source source = reward.source;
		boolean pet = "pet".equals(signal.type);
		AnchorModels.Source entrySource = pet ? source : collectionLogSource(source);
		AnchorModels.Party party = !pet && BossRegistry.isRaid(entrySource.name) ? reward.party : null;
		boolean includeParty = !pet && BossRegistry.isRaid(entrySource.name);
		List<AnchorModels.Item> observed = reward.actualLoot
			? matchingItems(reward.items, signal.items) : signal.items;
		for (AnchorModels.Item item : signal.items)
		{
			if (item.itemId == 0 && reward.actualLoot) copyLootId(item, observed);
			if (item.itemId == 0) log.debug("Unresolved {} item name: \"{}\"", signal.type, item.name);
		}
		boolean sameRules = signal.bingoRulesVersion != null && Objects.equals(signal.bingoRulesVersion, bingo.rulesVersion());
		if (!ambiguous && sameRules && (pet ? bingo.shouldCapturePet(source == null ? null : source.id, source == null ? null : source.name,
			signal.items.stream().map(item -> item.itemId).collect(Collectors.toList()))
			: bingo.shouldCaptureCollectionLog(source == null ? null : source.id, source == null ? null : source.name, observed)))
		{
			offerBingo(reward, observed, signal.type, signal.details, signal.proof);
		}
		pipeline.captureObserved(signal.type, reward.id, groupTypes(reward, signal.type), entrySource,
			signal.items, signal.details, includeParty, party, null, true, signal.proof);
	}

	private Reward matchingSignalOnlyReward(long account, int world, long now,
		AnchorModels.Source source, List<AnchorModels.Item> items)
	{
		List<Reward> matches = rewards.stream()
			.filter(existing -> !existing.actualLoot
				&& existing.account == account
				&& existing.world == world
				&& now - existing.observedAt <= DELAYED_LOOT_MATCH_MILLIS
				&& compatibleSource(source, existing.source)
				&& !matchingItems(items, existing.items).isEmpty())
			.collect(Collectors.toList());
		return matches.size() == 1 ? matches.get(0) : null;
	}

	private List<Reward> matchingRewards(Signal signal)
	{
		List<Reward> matches = rewards.stream().filter(reward -> matches(reward, signal)).collect(Collectors.toList());
		if (matches.stream().anyMatch(reward -> reward.actualLoot)) matches.removeIf(reward -> !reward.actualLoot);
		return matches;
	}

	private static boolean matches(Reward reward, Signal signal)
	{
		return Math.abs(reward.observedAt - signal.observedAt) <= MATCH_MILLIS
			&& (reward.actualLoot || !reward.signalTypes.contains(signal.type))
			&& compatibleSource(signal.source, reward.source)
			&& !matchingItems(reward.items, signal.items).isEmpty();
	}

	private void offerBingo(Reward reward, List<AnchorModels.Item> items, String trigger,
		Map<String, Object> details, CompletableFuture<BufferedImage> proof)
	{
		if (reward.bingoCaptured || (items.isEmpty()
			&& (!"pet".equals(trigger) || "Unknown pet".equals(details.get("petName"))))) return;
		boolean pet = "pet".equals(trigger);
		BingoCandidate existingCandidate = reward.candidate;
		boolean petProofSupersedesItem = pet && existingCandidate != null && !"pet".equals(existingCandidate.details.get("trigger"))
			&& existingCandidate.items.stream().allMatch(item -> items.stream().anyMatch(petItem -> sameReward(item, petItem)));
		if (existingCandidate == null || petProofSupersedesItem)
		{
			Map<String, Object> bingoDetails = new HashMap<>();
			bingoDetails.put("trigger", trigger);
			if (pet) bingoDetails.put("petName", details.get("petName"));
			bingo.decorateDetails(bingoDetails);
			reward.candidate = new BingoCandidate(bingoDetails, bingo.rulesVersion(), bingo.finalizeSubmission(), proof);
		}
		BingoCandidate candidate = reward.candidate;
		// A pet proof and a stack of regular items have different Bingo triggers.
		if (!Objects.equals(candidate.rulesVersion, bingo.rulesVersion())
			|| pet != "pet".equals(candidate.details.get("trigger"))) return;
		for (AnchorModels.Item item : items)
			if (candidate.items.stream().noneMatch(existing -> sameItem(existing, item))) candidate.items.add(item);
	}

	private void captureBingo(Reward reward)
	{
		BingoCandidate candidate = reward.candidate;
		if (candidate == null || reward.bingoCaptured) return;
		reward.bingoCaptured = true;
		if (!candidate.items.isEmpty()) candidate.details.put("itemName", candidate.items.get(0).name);
		pipeline.captureObserved("bingo", reward.id, groupTypes(reward, "bingo"), reward.source, candidate.items,
			candidate.details, !"pet".equals(candidate.details.get("trigger")), reward.party,
			candidate.rulesVersion, candidate.finalizeSubmission, candidate.proof);
	}

	private static List<String> groupTypes(Reward reward, String type)
	{
		List<String> types = new ArrayList<>(reward.signalTypes);
		if (reward.hasLoot) types.add("loot");
		if (reward.candidate != null) types.add("bingo");
		if (!types.contains(type)) types.add(type);
		return types;
	}

	private static AnchorModels.Source collectionLogSource(AnchorModels.Source encounter)
	{
		AnchorModels.Source source = CollectionLogEventListener.collectionLogSource();
		if (encounter != null)
		{
			source.name = encounter.name;
			source.id = encounter.id;
		}
		return source;
	}

	/** Loot has real IDs, so it can settle a name that is unknown or shared by several log items. */
	private static void copyLootId(AnchorModels.Item item, List<AnchorModels.Item> loot)
	{
		AnchorModels.Item match = null;
		for (AnchorModels.Item candidate : loot)
		{
			if (candidate.itemId <= 0 || !sameName(candidate, item)) continue;
			if (match != null && match.itemId != candidate.itemId) return;
			match = candidate;
		}
		if (match == null) return;
		item.itemId = match.itemId;
		item.tradeable = match.tradeable;
		item.stackable = match.stackable;
		item.unitGeValue = match.tradeable ? match.unitGeValue : 0;
		item.totalGeValue = item.unitGeValue * item.quantity;
	}

	private static List<AnchorModels.Item> matchingItems(List<AnchorModels.Item> actual, List<AnchorModels.Item> signal)
	{
		List<AnchorModels.Item> matches = new ArrayList<>();
		for (AnchorModels.Item item : actual)
			if (signal.stream().anyMatch(unlock -> sameReward(item, unlock))) matches.add(item);
		return matches;
	}

	private static boolean sameItem(AnchorModels.Item left, AnchorModels.Item right)
	{
		if (left.itemId > 0 && right.itemId > 0) return left.itemId == right.itemId;
		return sameName(left, right);
	}

	/** A log slot can use a different ID than the dropped item, so equal names still mean one reward. */
	private static boolean sameReward(AnchorModels.Item left, AnchorModels.Item right)
	{
		return sameItem(left, right) || sameName(left, right);
	}

	private static boolean sameName(AnchorModels.Item left, AnchorModels.Item right)
	{
		return left.name != null && right.name != null && left.name.equalsIgnoreCase(right.name);
	}

	private static boolean compatibleSource(AnchorModels.Source left, AnchorModels.Source right)
	{
		if (left == null || right == null) return true;
		if (left.id != null && right.id != null && "npc".equals(left.type) && "npc".equals(right.type))
			return left.id.equals(right.id);
		String a = sourceKey(left);
		String b = sourceKey(right);
		return a.isEmpty() || b.isEmpty() || a.equals(b);
	}

	private static String sourceKey(AnchorModels.Source source)
	{
		if (source.name == null || "Collection Log".equalsIgnoreCase(source.name)) return "";
		String raid = BossRegistry.raidKey(source.name);
		return raid.isEmpty() ? source.name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "") : raid;
	}

	private static final class Reward
	{
		private final String id = UUID.randomUUID().toString();
		private final long account;
		private final int world;
		private final long observedAt;
		private AnchorModels.Source source;
		private List<AnchorModels.Item> items;
		private boolean actualLoot;
		private final List<String> signalTypes = new ArrayList<>();
		private long lastSignalAt;
		private boolean hasLoot;
		private AnchorModels.Party party;
		private BingoCandidate candidate;
		private boolean bingoCaptured;

		private Reward(long account, int world, long observedAt, AnchorModels.Source source,
			List<AnchorModels.Item> items, boolean actualLoot)
		{
			this.account = account;
			this.world = world;
			this.observedAt = observedAt;
			this.lastSignalAt = observedAt;
			this.source = source;
			this.items = items;
			this.actualLoot = actualLoot;
		}
	}

	private static final class Signal
	{
		private final long account;
		private final int world;
		private final long observedAt;
		private final String type;
		private final AnchorModels.Source source;
		private final List<AnchorModels.Item> items;
		private final Map<String, Object> details;
		private final String bingoRulesVersion;
		private final CompletableFuture<BufferedImage> proof;

		private Signal(long account, int world, long observedAt, String type, AnchorModels.Source source,
			List<AnchorModels.Item> items, Map<String, Object> details, String bingoRulesVersion,
			CompletableFuture<BufferedImage> proof)
		{
			this.account = account;
			this.world = world;
			this.observedAt = observedAt;
			this.type = type;
			this.source = source;
			this.items = items;
			this.details = details;
			this.bingoRulesVersion = bingoRulesVersion;
			this.proof = proof;
		}
	}

	private static final class BingoCandidate
	{
		private final List<AnchorModels.Item> items = new ArrayList<>();
		private final Map<String, Object> details;
		private final String rulesVersion;
		private final boolean finalizeSubmission;
		private final CompletableFuture<BufferedImage> proof;

		private BingoCandidate(Map<String, Object> details, String rulesVersion, boolean finalizeSubmission,
			CompletableFuture<BufferedImage> proof)
		{
			this.details = details;
			this.rulesVersion = rulesVersion;
			this.finalizeSubmission = finalizeSubmission;
			this.proof = proof;
		}
	}
}
