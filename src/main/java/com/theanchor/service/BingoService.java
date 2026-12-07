package com.theanchor.service;


import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.WorldType;

@Singleton
public class BingoService
{
	private static final Set<WorldType> EXCLUDED_RACE_WORLDS = EnumSet.of(
		WorldType.DEADMAN, WorldType.SEASONAL, WorldType.PVP_ARENA, WorldType.TOURNAMENT_WORLD);
	private final AnchorApiClient api;
	private final AnchorDataService data;
	@Inject private AnchorConfig config;
	@Inject private Client client;
	private volatile AnchorModels.BingoEvent event;
	private volatile AnchorModels.BingoRules rules;
	private volatile Set<Integer> itemIds = java.util.Collections.emptySet();
	private volatile Set<Integer> bossIds = java.util.Collections.emptySet();
	private long lastBossSourceAccount;
	private int lastBossSourceWorld;
	private volatile long lastBossSourceAt;

	@Inject
	public BingoService(AnchorApiClient api, AnchorDataService data)
	{
		this.api = api;
		this.data = data;
	}

	public AnchorModels.BingoEvent current() { return event; }
	public AnchorModels.BingoRules currentRules() { return rules; }
	public AnchorModels.BingoTeam currentTeam()
	{
		AnchorModels.BingoEvent active = event;
		AnchorModels.Profile profile = data.profile();
		if (active == null || active.teamsByDiscordId == null || profile == null || profile.member == null
			|| profile.member.discordId == null) return null;
		return active.teamsByDiscordId.get(profile.member.discordId.trim());
	}

	public boolean canCapture()
	{
		AnchorModels.BingoEvent active = event;
		AnchorModels.BingoRules activeRules = rules;
		AnchorModels.BingoTeam team = currentTeam();
		if (active == null || !active.active || activeRules == null || team == null
			|| (active.eventId != null && !active.eventId.equals(activeRules.eventId))
			|| isExcludedRaceWorld(activeRules)) return false;
		Instant now = Instant.now();
		try
		{
			if ((active.startsAt != null && now.isBefore(Instant.parse(active.startsAt)))
				|| (active.endsAt != null && now.isAfter(Instant.parse(active.endsAt)))) return false;
		}
		catch (DateTimeParseException ignored) { return false; }
		Player player = client.getLocalPlayer();
		return player != null && player.getName() != null && (team.rsns == null
			|| team.rsns.stream().anyMatch(name -> name != null && rsnKey(name).equals(rsnKey(player.getName()))));
	}

	private static String rsnKey(String name)
	{
		return name.toLowerCase(Locale.ROOT).replaceAll("[ _\u00a0]+", " ").trim();
	}

	public void refresh()
	{
		api.getBingo(result ->
		{
			if (!result.isSuccessful())
			{
				if (result.statusCode == 401 || result.statusCode == 403) clear();
				return;
			}
			if (result.value == null || !result.value.active)
			{
				clear();
				return;
			}
			event = result.value;
		});
		api.getBingoRules(result ->
		{
			if (!result.isSuccessful())
			{
				if (result.statusCode == 401 || result.statusCode == 403) clearRules();
				return;
			}
			if (result.value == null) { clearRules(); return; }
			itemIds = immutableSet(result.value.itemIds);
			bossIds = immutableSet(result.value.bossIds);
			rules = result.value;
		});
	}

	public void clear()
	{
		event = null;
		clearRules();
	}

	private void clearRules()
	{
		rules = null;
		itemIds = java.util.Collections.emptySet();
		bossIds = java.util.Collections.emptySet();
		lastBossSourceAt = 0;
	}

	public List<AnchorModels.Item> matchingItems(Integer bossId, List<AnchorModels.Item> items)
	{
		return matchingItems(bossId, null, items);
	}

	public List<AnchorModels.Item> matchingItems(Integer bossId, String sourceName, List<AnchorModels.Item> items)
	{
		AnchorModels.BingoRules activeRules = rules;
		if (activeRules == null || activeRules.triggers == null || items == null || !canCapture())
			return java.util.Collections.emptyList();
		Set<AnchorModels.Item> matches = new LinkedHashSet<>();
		for (AnchorModels.Item item : items)
			if (item != null && activeRules.triggers.matchingItem && itemIds.contains(item.itemId)) matches.add(item);
		if (activeRules.triggers.ordinaryBossLoot && isBossSource(bossId, sourceName)) matches.addAll(items);
		return new ArrayList<>(matches);
	}

	public boolean shouldCaptureCollectionLog(Integer bossId, String sourceName, List<AnchorModels.Item> items)
	{
		AnchorModels.BingoRules activeRules = rules;
		if (activeRules == null || activeRules.triggers == null || items == null || !canCapture()) return false;
		if (activeRules.triggers.bossCollectionLog && (isBossSource(bossId, sourceName) || hasRecentBossSource()))
			return true;
		if (activeRules.triggers.matchingItem || activeRules.triggers.bossCollectionLog)
			for (AnchorModels.Item item : items)
				if (item != null && itemIds.contains(item.itemId)) return true;
		return false;
	}

	public boolean shouldCapturePet(Integer bossId, String sourceName, List<Integer> petItemIds)
	{
		AnchorModels.BingoRules activeRules = rules;
		if (activeRules == null || activeRules.triggers == null || !activeRules.triggers.bossPet || !canCapture()) return false;
		if (isBossSource(bossId, sourceName)) return true;
		if (hasRecentBossSource()) return true;
		if (petItemIds != null) for (Integer itemId : petItemIds) if (itemId != null && itemIds.contains(itemId)) return true;
		return false;
	}

	public boolean isBossSource(Integer bossId, String sourceName)
	{
		if (bossId != null && bossIds.contains(bossId)) return true;
		// Raid reward chests are emitted by RuneLite as named loot events without an NPC ID.
		return BossRegistry.isRaid(sourceName);
	}

	public void observeSource(Integer bossId, String sourceName)
	{
		AnchorModels.BingoRules activeRules = rules;
		if (activeRules != null && isExcludedRaceWorld(activeRules))
		{
			lastBossSourceAt = 0;
			return;
		}
		if (isBossSource(bossId, sourceName))
		{
			lastBossSourceAccount = client.getAccountHash();
			lastBossSourceWorld = client.getWorld();
			lastBossSourceAt = System.currentTimeMillis();
		}
	}

	private boolean isExcludedRaceWorld(AnchorModels.BingoRules activeRules)
	{
		return activeRules.rulesVersion != null && activeRules.rulesVersion.startsWith("db:")
			&& !Collections.disjoint(client.getWorldType(), EXCLUDED_RACE_WORLDS);
	}

	private boolean hasRecentBossSource()
	{
		return lastBossSourceAt > 0 && System.currentTimeMillis() - lastBossSourceAt <= 10_000L
			&& lastBossSourceAccount == client.getAccountHash() && lastBossSourceWorld == client.getWorld();
	}

	public boolean finalizeSubmission()
	{
		return (config == null || config.autoSubmitEnabled())
			&& (rules == null || rules.evidence == null || rules.evidence.finalizeSubmission);
	}

	public String rulesVersion() { return rules == null ? null : rules.rulesVersion; }

	public void decorateDetails(Map<String, Object> details)
	{
		if (details == null) return;
		AnchorModels.BingoEvent active = event;
		if (active != null && active.eventTitle != null) details.put("eventTitle", active.eventTitle);
		if (rulesVersion() != null) details.put("bingoRulesVersion", rulesVersion());
		AnchorModels.BingoTeam team = currentTeam();
		if (team != null)
		{
			if (team.teamId != null) details.put("teamId", team.teamId);
			if (team.teamName != null) details.put("teamName", team.teamName);
		}
	}

	private static Set<Integer> immutableSet(List<Integer> values)
	{
		if (values == null || values.isEmpty()) return java.util.Collections.emptySet();
		return java.util.Collections.unmodifiableSet(new HashSet<>(values));
	}
}
