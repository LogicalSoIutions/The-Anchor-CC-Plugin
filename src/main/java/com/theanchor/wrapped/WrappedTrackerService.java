package com.theanchor.wrapped;

import com.google.gson.Gson;
import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.Hitsplat;
import net.runelite.api.HitsplatID;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.WidgetNode;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.AnimationChanged;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.FakeXpDrop;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.VarPlayerID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.client.util.Filepath;
import net.runelite.client.util.Text;
import net.runelite.http.api.loottracker.LootRecordType;

@Slf4j
@Singleton
public class WrappedTrackerService
{
	private static final long FLUSH_INTERVAL_SECONDS = 3_600L;
	private static final long FLUSH_JITTER_SECONDS = 300L;
	private static final long LOGOUT_FLUSH_COOLDOWN_MS = 5 * 60_000L;
	private static final long LOCAL_PERSIST_INTERVAL_MS = 5 * 60_000L;
	private static final long DIRECT_LOOT_DEDUPE_MS = 2_000L;
	private static final int MAX_MAP_KEYS = 100;
	private static final int MAX_TOP_DROPS = 10;
	private static final int MAX_PENDING_BATCHES = 24;
	private static final int MAX_PLAUSIBLE_SINGLE_HIT = 200;

	private static final Pattern EAT_PATTERN = Pattern.compile("^You eat (?:the |some |a )(.+?)\\.$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DRINK_PATTERN = Pattern.compile("^You drink (?:some of your |a dose of )(.+?)\\.$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DEATH_FEE_PATTERN = Pattern.compile("^Death charges you ([0-9,]+) (?:x )?coins?\\b", Pattern.CASE_INSENSITIVE);
	private static final Pattern DEATH_PAYMENT_PATTERN = Pattern.compile("^Payment has been taken from your (bank|coffer): ([0-9,]+) (?:x )?coins?\\.?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DEATH_STORED_PATTERN = Pattern.compile(
		"^(?:Some of your dropped items are being held in a gravestone|"
			+ "A magical chest has retrieved some of your items|"
			+ "Your items have been (?:retrieved|sent to|placed in)|"
			+ "Your items are being held by)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern GZ_PATTERN = Pattern.compile("\\b(gz+|gratz|grats|congrats|congratulations)\\b", Pattern.CASE_INSENSITIVE);
	private static final Pattern CLUE_TIER_PATTERN = Pattern.compile("^Clue Scroll \\(([^)]+)\\)$", Pattern.CASE_INSENSITIVE);

	private final Client client;
	private final AnchorConfig config;
	private final AnchorApiClient api;
	private final ItemManager itemManager;
	private final Gson gson;
	private final ScheduledExecutorService executor;
	private final Filepath wrappedDir;

	private final Object stateLock = new Object();
	private final List<DirectLootEntry> directLoot = new ArrayList<>();
	private final Map<Integer, GeSlotSnapshot> geSlots = new HashMap<>();

	private ScheduledFuture<?> flushTask;
	private String activeAccountHash;
	private String activePlayerName;
	private WrappedModels.PersistedAccountState accountState;

	private long lastUploadAttemptMs;
	private long lastPersistMs;
	private boolean uploadInFlight;

	// Ephemeral per-session state (not persisted)
	private boolean hopping;
	private int loggedInTicks;
	private long currentSessionTicks;
	private int lastWorld = -1;
	private WorldPoint lastWorldPoint;
	private String lastAttackerName;
	private long lastAttackerSeenMs;
	private int lastAttackAnim = -1;
	private int lastSlayerStreak = -1;
	private int lastSlayerPoints = -1;
	private int lastSlayerCount = -1;
	private String lastInteractedNpcName;
	private int lastCombatXpTick = -100;
	private final Map<Skill, Integer> lastCombatXp = new HashMap<>();

	// Death fee settlement state (prevents double-counting charge + coffer/bank lines and ignores unrelated bank payments)
	private boolean deathGravestoneActive;
	private int deathReclaimTicks;
	private long pendingDeathCharge;
	private long pendingDeathPayment;
	private int deathPaymentAge;
	private boolean deathPaymentConfirmed;

	@Inject
	public WrappedTrackerService(
		Client client,
		AnchorConfig config,
		AnchorApiClient api,
		ItemManager itemManager,
		Gson gson,
		ScheduledExecutorService executor,
		@Named("anchorDirectory") Filepath anchorDirectory)
	{
		this.client = client;
		this.config = config;
		this.api = api;
		this.itemManager = itemManager;
		this.gson = gson;
		this.executor = executor;
		this.wrappedDir = anchorDirectory.joinSegment("wrapped");
	}

	public void startUp()
	{
		if (flushTask != null) return;
		long initialDelay = FLUSH_INTERVAL_SECONDS + ThreadLocalRandom.current().nextLong(0, FLUSH_JITTER_SECONDS + 1);
		flushTask = executor.scheduleWithFixedDelay(
			() -> flushPending("hourly", false),
			initialDelay,
			FLUSH_INTERVAL_SECONDS,
			TimeUnit.SECONDS);
	}

	public void shutDown()
	{
		if (flushTask != null)
		{
			flushTask.cancel(false);
			flushTask = null;
		}
		persistStateToDisk();
		flushPending("shutdown", true);
		resetSessionTracking();
	}

	public void onActivated(String playerName, long accountHash)
	{
		if (playerName == null || playerName.isBlank() || accountHash == 0L) return;
		String hash = Long.toString(accountHash);
		synchronized (stateLock)
		{
			if (!hash.equals(activeAccountHash))
			{
				if (activeAccountHash != null)
				{
					persistStateToDiskLocked();
				}
				activeAccountHash = hash;
				activePlayerName = playerName;
				accountState = loadStateFromDisk(hash);
				resetSessionTracking();
			}
			else
			{
				activePlayerName = playerName;
			}
		}
		if (!hopping && config.wrappedEnabled() && config.wrappedHabits())
		{
			synchronized (stateLock)
			{
				WrappedModels.WrappedBatchRequest batch = ensureActiveBatchLocked();
				ensureHabits(batch).sessions++;
			}
		}
		hopping = false;
		// Drain any pending batches from a previous offline session.
		executor.execute(() -> drainPendingQueue());
	}

	public void onDeactivated(boolean isLogout)
	{
		persistStateToDisk();
		if (isLogout)
		{
			flushPending("logout", true);
			resetSessionTracking();
		}
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.HOPPING)
		{
			// Bossing world-hop protection: persist locally, never fire an HTTP request on hop.
			hopping = true;
			persistStateToDisk();
		}
		else if (state == GameState.LOGIN_SCREEN)
		{
			hopping = false;
			persistStateToDisk();
			flushPending("logout", true);
			resetSessionTracking();
		}
		else if (state == GameState.LOGGED_IN)
		{
			loggedInTicks = 0;
			lastWorldPoint = null;
			geSlots.clear();
		}
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		if (!isTrackingActive()) return;
		Player local = client.getLocalPlayer();
		if (local == null) return;

		loggedInTicks++;
		long now = System.currentTimeMillis();
		pruneDirectLoot(now);
		settleDeathFeeTick();

		// Track last attacker & interacted NPC for death/slayer attribution.
		Actor interacting = local.getInteracting();
		if (interacting instanceof NPC && interacting.getName() != null)
		{
			lastInteractedNpcName = cleanName(interacting.getName());
		}
		if (config.wrappedCombat())
		{
			for (NPC npc : client.getNpcs())
			{
				if (npc != null && npc.getInteracting() == local && npc.getName() != null)
				{
					lastAttackerName = cleanName(npc.getName());
					lastAttackerSeenMs = now;
					break;
				}
			}
		}

		if (config.wrappedHabits())
		{
			currentSessionTicks++;
			WorldPoint wp = local.getWorldLocation();
			int tilesDelta = 0;
			if (wp != null && lastWorldPoint != null && wp.getPlane() == lastWorldPoint.getPlane())
			{
				int dist = wp.distanceTo2D(lastWorldPoint);
				if (dist >= 1 && dist <= 2)
				{
					tilesDelta = dist;
				}
			}
			if (wp != null) lastWorldPoint = wp;

			int world = client.getWorld();
			boolean hoppedWorld = world > 0 && lastWorld > 0 && lastWorld != world;
			if (world > 0) lastWorld = world;

			ZonedDateTime localNow = ZonedDateTime.now();
			String hourKey = Integer.toString(localNow.getHour());
			String dowKey = Integer.toString(localNow.getDayOfWeek().getValue());
			String dayKey = LocalDate.now().toString();
			String regionKey = wp == null ? null : Integer.toString(wp.getRegionID());
			String worldKey = world > 0 ? Integer.toString(world) : null;

			synchronized (stateLock)
			{
				WrappedModels.WrappedBatchRequest batch = ensureActiveBatchLocked();
				WrappedModels.HabitsDelta habits = ensureHabits(batch);
				habits.activeTicks++;
				if (hoppedWorld) habits.worldHops++;
				if (currentSessionTicks > habits.longestSessionTicks)
				{
					habits.longestSessionTicks = currentSessionTicks;
				}
				if (tilesDelta > 0) habits.tilesWalked += tilesDelta;
				if (!habits.activeDays.contains(dayKey)) habits.activeDays.add(dayKey);
				incrementMap(habits.hourTicks, hourKey, 1L);
				incrementMap(habits.dowTicks, dowKey, 1L);
				if (regionKey != null) incrementMap(habits.regionTicks, regionKey, 1L);
				if (worldKey != null) incrementMap(habits.worldTicks, worldKey, 1L);
			}
		}

		if (now - lastPersistMs >= LOCAL_PERSIST_INTERVAL_MS)
		{
			persistStateToDisk();
		}
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied event)
	{
		if (!isTrackingActive() || !config.wrappedCombat()) return;
		Player local = client.getLocalPlayer();
		if (local == null) return;
		Hitsplat splat = event.getHitsplat();
		if (splat == null) return;

		int amount = splat.getAmount();
		int type = splat.getHitsplatType();

		if (event.getActor() == local)
		{
			synchronized (stateLock)
			{
				WrappedModels.CombatDelta combat = ensureCombat(ensureActiveBatchLocked());
				if (type == HitsplatID.HEAL)
				{
					if (amount > 0) combat.healed += amount;
				}
				else if (amount > 0)
				{
					combat.damageTaken += amount;
				}
			}
			return;
		}

		if (!splat.isMine()) return;
		synchronized (stateLock)
		{
			WrappedModels.CombatDelta combat = ensureCombat(ensureActiveBatchLocked());
			if (amount > 0)
			{
				boolean directHit = isDirectPlayerDamageType(type);
				if (directHit && amount <= MAX_PLAUSIBLE_SINGLE_HIT)
				{
					combat.damageDealt += amount;
					if (loggedInTicks - lastCombatXpTick <= 2 && amount > combat.maxHit)
					{
						combat.maxHit = amount;
					}
					if (isMaxHitType(type)) combat.maxHitSplats++;
				}
				else if (!directHit && amount <= MAX_PLAUSIBLE_SINGLE_HIT)
				{
					combat.damageDealt += amount;
				}
			}
			else if (type == HitsplatID.BLOCK_ME)
			{
				combat.zeroHits++;
			}
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		if (!isTrackingActive()) return;
		Skill skill = event.getSkill();
		if (skill != Skill.ATTACK && skill != Skill.STRENGTH && skill != Skill.DEFENCE
			&& skill != Skill.RANGED && skill != Skill.MAGIC && skill != Skill.HITPOINTS)
		{
			return;
		}
		int xp = event.getXp();
		Integer prev = lastCombatXp.put(skill, xp);
		if (prev != null && xp > prev)
		{
			lastCombatXpTick = loggedInTicks;
		}
	}

	@Subscribe
	public void onActorDeath(ActorDeath event)
	{
		if (!isTrackingActive() || !config.wrappedCombat()) return;
		Player local = client.getLocalPlayer();
		if (local == null || event.getActor() != local) return;

		long now = System.currentTimeMillis();
		String killer = (lastAttackerName != null && now - lastAttackerSeenMs <= 30_000L)
			? lastAttackerName : "Unknown";
		WorldPoint wp = local.getWorldLocation();
		String regionKey = wp == null ? null : Integer.toString(wp.getRegionID());
		deathGravestoneActive = true;

		synchronized (stateLock)
		{
			WrappedModels.CombatDelta combat = ensureCombat(ensureActiveBatchLocked());
			combat.deaths++;
			incrementMap(combat.deathsBySource, killer, 1L);
			if (regionKey != null) incrementMap(combat.deathsByRegion, regionKey, 1L);
		}
	}

	@Subscribe
	public void onAnimationChanged(AnimationChanged event)
	{
		if (!isTrackingActive() || !config.wrappedCombat()) return;
		Player local = client.getLocalPlayer();
		if (local == null || event.getActor() != local) return;

		int anim = local.getAnimation();
		if (anim == -1)
		{
			lastAttackAnim = -1;
			return;
		}
		if (anim == lastAttackAnim || local.getInteracting() == null) return;
		lastAttackAnim = anim;

		ItemContainer worn = client.getItemContainer(InventoryID.WORN);
		if (worn == null) return;
		Item weapon = worn.getItem(EquipmentInventorySlot.WEAPON.getSlotIdx());
		String weaponName = (weapon == null || weapon.getId() <= 0)
			? "Unarmed"
			: cleanName(itemManager.getItemComposition(weapon.getId()).getName());
		if (weaponName.isEmpty()) return;

		synchronized (stateLock)
		{
			WrappedModels.CombatDelta combat = ensureCombat(ensureActiveBatchLocked());
			incrementMap(combat.weaponAttacks, weaponName, 1L);
		}
	}

	@Subscribe(priority = 90)
	public void onServerNpcLoot(ServerNpcLoot event)
	{
		if (!isTrackingActive()) return;
		NPCComposition comp = event.getComposition();
		if (comp == null || comp.getId() != NpcID.YAMA) return;
		String source = cleanName(comp.getName());
		recordDirectLoot(source, event.getItems());
		recordLootAndKill(source, event.getItems(), true, false);
	}

	@Subscribe(priority = 90)
	public void onNpcLootReceived(NpcLootReceived event)
	{
		if (!isTrackingActive()) return;
		NPC npc = event.getNpc();
		String source = npc == null ? "Unknown" : cleanName(npc.getName());
		recordDirectLoot(source, event.getItems());
		recordLootAndKill(source, event.getItems(), true, false);
	}

	@Subscribe
	public void onLootReceived(LootReceived event)
	{
		if (!isTrackingActive()) return;
		if (event.getType() == LootRecordType.PLAYER) return;
		String source = cleanName(event.getName());
		if (consumeDirectLoot(source, event.getItems())) return;
		boolean isNpc = event.getType() == LootRecordType.NPC;
		boolean isEvent = event.getType() == LootRecordType.EVENT;
		recordLootAndKill(source, event.getItems(), isNpc, isEvent);
	}

	private void recordLootAndKill(String source, Collection<ItemStack> items, boolean countKill, boolean isEvent)
	{
		if (source.isEmpty()) source = "Unknown";
		if (countKill && config.wrappedCombat())
		{
			synchronized (stateLock)
			{
				WrappedModels.CombatDelta combat = ensureCombat(ensureActiveBatchLocked());
				incrementMap(combat.killsByNpc, source, 1L);
			}
		}

		if (!config.wrappedLoot() || items == null || items.isEmpty()) return;

		long dropTotalGp = 0L;
		List<WrappedModels.TopDrop> candidates = new ArrayList<>();
		String nowIso = Instant.now().toString();
		for (ItemStack stack : items)
		{
			if (stack == null || stack.getQuantity() <= 0) continue;
			int itemId = itemManager.canonicalize(stack.getId());
			int qty = stack.getQuantity();
			long unitPrice = itemPrice(itemId);
			long valueGp = unitPrice * (long) qty;
			dropTotalGp += valueGp;
			if (valueGp >= 100_000L)
			{
				ItemComposition comp = itemManager.getItemComposition(itemId);
				String itemName = comp == null ? ("Item " + itemId) : cleanName(comp.getName());
				candidates.add(new WrappedModels.TopDrop(itemId, itemName, qty, valueGp, source, nowIso));
			}
		}

		String clueTier = null;
		if (isEvent)
		{
			Matcher m = CLUE_TIER_PATTERN.matcher(source);
			if (m.matches())
			{
				clueTier = m.group(1).trim().toLowerCase(Locale.ROOT);
			}
		}

		synchronized (stateLock)
		{
			WrappedModels.LootDelta loot = ensureLoot(ensureActiveBatchLocked());
			if (dropTotalGp > 0L)
			{
				loot.totalGp += dropTotalGp;
				incrementMap(loot.lootGpBySource, source, dropTotalGp);
			}
			if (clueTier != null)
			{
				incrementMap(loot.cluesByTier, clueTier, 1L);
				loot.clueGp += dropTotalGp;
				if (dropTotalGp > loot.bestClueValueGp)
				{
					loot.bestClueValueGp = dropTotalGp;
					loot.bestClueTier = clueTier;
				}
			}
			if (!candidates.isEmpty())
			{
				loot.topDrops.addAll(candidates);
				loot.topDrops.sort(Comparator.comparingLong((WrappedModels.TopDrop d) -> d.valueGp).reversed());
				if (loot.topDrops.size() > MAX_TOP_DROPS)
				{
					loot.topDrops = new ArrayList<>(loot.topDrops.subList(0, MAX_TOP_DROPS));
				}
			}
		}
	}

	@Subscribe
	public void onFakeXpDrop(FakeXpDrop event)
	{
		if (!isTrackingActive() || !config.wrappedSkilling()) return;
		if (event.getSkill() == null || event.getXp() <= 0) return;
		synchronized (stateLock)
		{
			WrappedModels.SkillingDelta skilling = ensureSkilling(ensureActiveBatchLocked());
			incrementMap(skilling.post200mXp, event.getSkill().getName(), event.getXp());
		}
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		if (!isTrackingActive() || !config.wrappedSkilling() || loggedInTicks < 5) return;
		int varbitId = event.getVarbitId();
		int varpId = event.getVarpId();

		if (varbitId == VarbitID.SLAYER_TASKS_COMPLETED)
		{
			int streak = event.getValue();
			if (lastSlayerStreak >= 0 && streak == lastSlayerStreak + 1)
			{
				synchronized (stateLock)
				{
					WrappedModels.SkillingDelta skilling = ensureSkilling(ensureActiveBatchLocked());
					skilling.slayerTasksCompleted++;
					if (streak > skilling.maxSlayerStreak) skilling.maxSlayerStreak = streak;
				}
			}
			else if (streak > 0)
			{
				synchronized (stateLock)
				{
					WrappedModels.SkillingDelta skilling = ensureSkilling(ensureActiveBatchLocked());
					if (streak > skilling.maxSlayerStreak) skilling.maxSlayerStreak = streak;
				}
			}
			lastSlayerStreak = streak;
		}
		else if (varbitId == VarbitID.SLAYER_POINTS)
		{
			int points = event.getValue();
			if (lastSlayerPoints >= 0 && points > lastSlayerPoints)
			{
				int gained = points - lastSlayerPoints;
				synchronized (stateLock)
				{
					ensureSkilling(ensureActiveBatchLocked()).slayerPointsEarned += gained;
				}
			}
			lastSlayerPoints = points;
		}
		else if (varpId == VarPlayerID.SLAYER_COUNT)
		{
			int count = event.getValue();
			if (lastSlayerCount > 0 && count == lastSlayerCount - 1 && lastInteractedNpcName != null && !lastInteractedNpcName.isEmpty())
			{
				synchronized (stateLock)
				{
					WrappedModels.SkillingDelta skilling = ensureSkilling(ensureActiveBatchLocked());
					incrementMap(skilling.slayerKillsByMonster, lastInteractedNpcName, 1L);
				}
			}
			lastSlayerCount = count;
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		if (!isTrackingActive()) return;
		ChatMessageType type = event.getType();
		String raw = event.getMessage();
		if (raw == null || raw.isBlank()) return;
		String normalizedRaw = raw.replace("<br>", "\n").replace("<BR>", "\n");
		String msg = Text.removeTags(normalizedRaw).replace('\u00a0', ' ').trim();
		String firstLine = msg.indexOf('\n') >= 0 ? msg.substring(0, msg.indexOf('\n')).trim() : msg;

		// Local player's own clan chat messages ONLY.
		if (type == ChatMessageType.CLAN_CHAT)
		{
			if (!config.wrappedClanChat()) return;
			Player local = client.getLocalPlayer();
			if (local == null || local.getName() == null || event.getName() == null) return;
			String sender = Text.standardize(Text.removeTags(event.getName()));
			String self = Text.standardize(local.getName());
			if (!self.equals(sender)) return;
			boolean isGz = GZ_PATTERN.matcher(msg).find();
			String hourKey = Integer.toString(ZonedDateTime.now().getHour());
			synchronized (stateLock)
			{
				WrappedModels.ClanChatDelta cc = ensureClanChat(ensureActiveBatchLocked());
				cc.messagesSent++;
				if (isGz) cc.gzSent++;
				incrementMap(cc.hourMessages, hourKey, 1L);
			}
			return;
		}

		if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM) return;

		if (config.wrappedCombat())
		{
			Matcher eat = EAT_PATTERN.matcher(firstLine);
			if (eat.matches())
			{
				String food = cleanName(eat.group(1));
				if (!food.isEmpty())
				{
					synchronized (stateLock)
					{
						incrementMap(ensureCombat(ensureActiveBatchLocked()).foodEaten, food, 1L);
					}
					return;
				}
			}
			Matcher drink = DRINK_PATTERN.matcher(firstLine);
			if (drink.matches())
			{
				String potion = cleanName(drink.group(1));
				if (!potion.isEmpty())
				{
					synchronized (stateLock)
					{
						incrementMap(ensureCombat(ensureActiveBatchLocked()).potionsSipped, potion, 1L);
					}
					return;
				}
			}
		}

		if (config.wrappedLoot())
		{
			if (handleDeathFeeMessage(msg))
			{
				return;
			}
		}

		if (config.wrappedSkilling())
		{
			if (msg.startsWith("You dismantle and discard the trap"))
			{
				synchronized (stateLock)
				{
					ensureSkilling(ensureActiveBatchLocked()).birdhousesLooted++;
				}
			}
			else if (msg.equals("The herb patch is now empty."))
			{
				synchronized (stateLock)
				{
					ensureSkilling(ensureActiveBatchLocked()).herbPatchesHarvested++;
				}
			}
			else if (msg.startsWith("You've completed a Farming contract"))
			{
				synchronized (stateLock)
				{
					ensureSkilling(ensureActiveBatchLocked()).farmingContractsCompleted++;
				}
			}
			else if (msg.startsWith("You have unlocked a new music track:"))
			{
				synchronized (stateLock)
				{
					ensureSkilling(ensureActiveBatchLocked()).musicTracksUnlocked++;
				}
			}
		}
	}

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		if (!isTrackingActive() || !config.wrappedLoot()) return;
		int group = event.getGroupId();
		if (group == InterfaceID.GRAVESTONE_GENERIC
			|| group == InterfaceID.GRAVESTONE_RETRIEVAL
			|| group == InterfaceID.DEATH_OFFICE)
		{
			deathReclaimTicks = 2;
		}
	}

	@Subscribe
	public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event)
	{
		if (!isTrackingActive() || !config.wrappedGeVolume()) return;
		GrandExchangeOffer offer = event.getOffer();
		int slot = event.getSlot();
		if (offer == null || offer.getState() == GrandExchangeOfferState.EMPTY)
		{
			geSlots.remove(slot);
			return;
		}

		GrandExchangeOfferState state = offer.getState();
		boolean isBuy = state == GrandExchangeOfferState.BUYING
			|| state == GrandExchangeOfferState.BOUGHT
			|| state == GrandExchangeOfferState.CANCELLED_BUY;
		boolean isSell = state == GrandExchangeOfferState.SELLING
			|| state == GrandExchangeOfferState.SOLD
			|| state == GrandExchangeOfferState.CANCELLED_SELL;
		if (!isBuy && !isSell) return;

		GeSlotSnapshot current = new GeSlotSnapshot(
			offer.getItemId(), isBuy, offer.getPrice(), offer.getTotalQuantity(),
			offer.getQuantitySold(), offer.getSpent(), state);
		GeSlotSnapshot prev = geSlots.put(slot, current);

		// Existing GE offers arrive asynchronously on login. Only accept an unseen order's
		// instant fill when the GE interface is actually open.
		boolean continuing = prev != null && prev.sameOrder(current);
		if (!continuing && !isGeOpen()) return;

		long filledDelta = current.filled - (continuing ? prev.filled : 0L);
		long deltaGp = current.spent - (continuing ? prev.spent : 0L);
		boolean justCompleted = (state == GrandExchangeOfferState.BOUGHT || state == GrandExchangeOfferState.SOLD)
			&& (!continuing || prev.state != state);
		boolean hasFillDelta = filledDelta > 0L && deltaGp > 0L;
		boolean hasCompletion = justCompleted && current.spent > 0L;

		if (!hasFillDelta && !hasCompletion) return;

		int itemId = itemManager.canonicalize(current.itemId);
		ItemComposition comp = itemManager.getItemComposition(itemId);
		String itemName = comp == null ? ("Item " + itemId) : cleanName(comp.getName());
		long totalOfferGp = Math.max(deltaGp, current.spent);

		synchronized (stateLock)
		{
			WrappedModels.GeDelta ge = ensureGe(ensureActiveBatchLocked());
			if (isBuy)
			{
				if (hasFillDelta) ge.boughtGp += deltaGp;
				if (hasCompletion && totalOfferGp > ge.biggestBuyGp)
				{
					ge.biggestBuyGp = totalOfferGp;
					ge.biggestBuyItem = itemName;
				}
			}
			else
			{
				if (hasFillDelta) ge.soldGp += deltaGp;
				if (hasCompletion && totalOfferGp > ge.biggestSellGp)
				{
					ge.biggestSellGp = totalOfferGp;
					ge.biggestSellItem = itemName;
				}
			}
			if (hasCompletion) ge.tradesCompleted++;
			if (hasFillDelta && !itemName.isEmpty())
			{
				incrementMap(ge.itemVolumeGp, itemName, deltaGp);
			}
		}
	}

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		if (!isTrackingActive() || !config.wrappedBankValue()) return;
		if (event.getContainerId() != InventoryID.BANK) return;
		ItemContainer container = event.getItemContainer();
		if (container == null) return;

		long totalGp = 0L;
		for (Item item : container.getItems())
		{
			if (item == null || item.getId() <= 0 || item.getQuantity() <= 0) continue;
			totalGp += itemPrice(item.getId()) * (long) item.getQuantity();
		}
		if (totalGp <= 0L) return;

		String nowIso = Instant.now().toString();
		synchronized (stateLock)
		{
			WrappedModels.BankDelta bank = ensureBank(ensureActiveBatchLocked());
			bank.observe(totalGp, nowIso);
		}
	}

	public void flushPending(String reason, boolean respectCooldown)
	{
		if (!config.wrappedEnabled()) return;
		long now = System.currentTimeMillis();
		synchronized (stateLock)
		{
			if (accountState == null || activeAccountHash == null) return;
			if (respectCooldown && now - lastUploadAttemptMs < LOGOUT_FLUSH_COOLDOWN_MS)
			{
				persistStateToDiskLocked();
				return;
			}
			if (accountState.active != null && accountState.active.hasAnyData())
			{
				sealActiveBatchLocked(reason);
			}
			if (accountState.pending.isEmpty()) return;
			lastUploadAttemptMs = now;
			persistStateToDiskLocked();
		}
		drainPendingQueue();
	}

	// Recheck consent after an offline session and between asynchronous retries.
	static WrappedModels.WrappedBatchRequest nextAllowedBatch(
		List<WrappedModels.WrappedBatchRequest> pending, AnchorConfig config)
	{
		if (!config.wrappedEnabled()) return null;
		while (!pending.isEmpty())
		{
			WrappedModels.WrappedBatchRequest batch = pending.get(0);
			if (!config.wrappedCombat()) batch.combat = null;
			if (!config.wrappedLoot()) batch.loot = null;
			if (!config.wrappedHabits()) batch.habits = null;
			if (!config.wrappedSkilling()) batch.skilling = null;
			if (!config.wrappedClanChat()) batch.clanChat = null;
			if (!config.wrappedGeVolume()) batch.ge = null;
			if (!config.wrappedBankValue()) batch.bank = null;
			if (batch.hasAnyData()) return batch;
			pending.remove(0);
		}
		return null;
	}

	private void drainPendingQueue()
	{
		WrappedModels.WrappedBatchRequest next;
		synchronized (stateLock)
		{
			if (uploadInFlight || accountState == null || accountState.pending.isEmpty()) return;
			next = nextAllowedBatch(accountState.pending, config);
			if (next == null)
			{
				persistStateToDiskLocked();
				return;
			}
			uploadInFlight = true;
		}
		api.syncWrapped(next, result ->
		{
			boolean moreToSend = false;
			synchronized (stateLock)
			{
				uploadInFlight = false;
				if (accountState != null && !accountState.pending.isEmpty())
				{
					WrappedModels.WrappedBatchRequest head = accountState.pending.get(0);
					if (head.batchId.equals(next.batchId))
					{
						if (result.isSuccessful() || (!result.isRetryable() && result.statusCode != 0))
						{
							if (!result.isSuccessful())
							{
								log.warn("Dropping rejected Clan Wrapped batch {} (HTTP {}): {}", next.batchId, result.statusCode, result.error);
							}
							accountState.pending.remove(0);
							persistStateToDiskLocked();
							moreToSend = !accountState.pending.isEmpty();
						}
					}
				}
			}
			if (moreToSend) drainPendingQueue();
		});
	}

	private WrappedModels.WrappedBatchRequest ensureActiveBatchLocked()
	{
		ZonedDateTime utcNow = ZonedDateTime.now(ZoneOffset.UTC);
		int year = utcNow.getYear();
		int month = utcNow.getMonthValue();
		if (accountState == null) accountState = new WrappedModels.PersistedAccountState();
		if (accountState.active != null
			&& (accountState.active.year != year || accountState.active.month != month))
		{
			if (accountState.active.hasAnyData())
			{
				sealActiveBatchLocked("month_rollover");
			}
			else
			{
				accountState.active = null;
			}
		}
		if (accountState.active == null)
		{
			WrappedModels.WrappedBatchRequest batch = new WrappedModels.WrappedBatchRequest();
			batch.batchId = UUID.randomUUID().toString();
			batch.windowStart = Instant.now().toString();
			batch.year = year;
			batch.month = month;
			batch.player = playerIdentity(activePlayerName, activeAccountHash);
			accountState.active = batch;
		}
		else if (activePlayerName != null && !activePlayerName.isBlank())
		{
			accountState.active.player = playerIdentity(activePlayerName, activeAccountHash);
		}
		return accountState.active;
	}

	private void sealActiveBatchLocked(String reason)
	{
		WrappedModels.WrappedBatchRequest batch = accountState.active;
		if (batch == null) return;
		batch.windowEnd = Instant.now().toString();
		batch.reason = reason;
		trimMaps(batch);
		accountState.pending.add(batch);
		while (accountState.pending.size() > MAX_PENDING_BATCHES)
		{
			accountState.pending.remove(0);
		}
		accountState.active = null;
	}

	private void trimMaps(WrappedModels.WrappedBatchRequest batch)
	{
		if (batch.combat != null)
		{
			trimMap(batch.combat.killsByNpc);
			trimMap(batch.combat.deathsBySource);
			trimMap(batch.combat.deathsByRegion);
			trimMap(batch.combat.weaponAttacks);
			trimMap(batch.combat.foodEaten);
			trimMap(batch.combat.potionsSipped);
		}
		if (batch.loot != null) trimMap(batch.loot.lootGpBySource);
		if (batch.habits != null)
		{
			trimMap(batch.habits.regionTicks);
			trimMap(batch.habits.worldTicks);
		}
		if (batch.skilling != null) trimMap(batch.skilling.slayerKillsByMonster);
		if (batch.ge != null) trimMap(batch.ge.itemVolumeGp);
	}

	private void trimMap(Map<String, Long> map)
	{
		if (map == null || map.size() <= MAX_MAP_KEYS) return;
		List<Map.Entry<String, Long>> entries = new ArrayList<>(map.entrySet());
		entries.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
		map.clear();
		for (int i = 0; i < MAX_MAP_KEYS; i++)
		{
			Map.Entry<String, Long> e = entries.get(i);
			map.put(e.getKey(), e.getValue());
		}
	}

	private void persistStateToDisk()
	{
		synchronized (stateLock)
		{
			persistStateToDiskLocked();
		}
	}

	private void persistStateToDiskLocked()
	{
		if (activeAccountHash == null || accountState == null) return;
		lastPersistMs = System.currentTimeMillis();
		try
		{
			wrappedDir.createDirectories();
			Filepath target = wrappedDir.joinSegment(activeAccountHash + ".json");
			Filepath temp = wrappedDir.joinSegment(activeAccountHash + ".json.tmp");
			temp.write(gson.toJson(accountState));
			temp.moveTo(target, StandardCopyOption.REPLACE_EXISTING);
		}
		catch (IOException e)
		{
			log.warn("Could not persist Clan Wrapped state for {}", activeAccountHash, e);
		}
	}

	private WrappedModels.PersistedAccountState loadStateFromDisk(String accountHash)
	{
		Filepath target = wrappedDir.joinSegment(accountHash + ".json");
		if (!target.isFile()) return new WrappedModels.PersistedAccountState();
		try (Reader reader = target.openReader())
		{
			WrappedModels.PersistedAccountState loaded = gson.fromJson(reader, WrappedModels.PersistedAccountState.class);
			if (loaded == null) return new WrappedModels.PersistedAccountState();
			if (loaded.pending == null) loaded.pending = new ArrayList<>();
			return loaded;
		}
		catch (IOException | RuntimeException e)
		{
			log.warn("Could not read Clan Wrapped state {}; starting fresh", target, e);
			return new WrappedModels.PersistedAccountState();
		}
	}

	private void resetSessionTracking()
	{
		currentSessionTicks = 0L;
		loggedInTicks = 0;
		lastWorld = -1;
		lastWorldPoint = null;
		lastAttackerName = null;
		lastAttackerSeenMs = 0L;
		lastAttackAnim = -1;
		lastSlayerStreak = -1;
		lastSlayerPoints = -1;
		lastSlayerCount = -1;
		lastInteractedNpcName = null;
		lastCombatXpTick = -100;
		lastCombatXp.clear();
		deathGravestoneActive = false;
		deathReclaimTicks = 0;
		pendingDeathCharge = 0L;
		pendingDeathPayment = 0L;
		deathPaymentAge = 0;
		deathPaymentConfirmed = false;
		geSlots.clear();
		directLoot.clear();
	}

	private boolean isTrackingActive()
	{
		return config.wrappedEnabled()
			&& activeAccountHash != null
			&& client.getGameState() == GameState.LOGGED_IN
			&& client.getLocalPlayer() != null;
	}

	private boolean isGeOpen()
	{
		for (WidgetNode node : client.getComponentTable())
		{
			if (node.getId() == InterfaceID.GE_OFFERS)
			{
				return true;
			}
		}
		return false;
	}

	private long itemPrice(int rawItemId)
	{
		int itemId = itemManager.canonicalize(rawItemId);
		if (itemId == ItemID.COINS) return 1L;
		if (itemId == ItemID.PLATINUM) return 1_000L;
		return Math.max(0L, itemManager.getItemPrice(itemId));
	}

	private static boolean isMaxHitType(int type)
	{
		return type == HitsplatID.DAMAGE_MAX_ME
			|| type == HitsplatID.DAMAGE_MAX_ME_CYAN
			|| type == HitsplatID.DAMAGE_MAX_ME_ORANGE
			|| type == HitsplatID.DAMAGE_MAX_ME_WHITE
			|| type == HitsplatID.DAMAGE_MAX_ME_YELLOW;
	}

	private static boolean isDirectPlayerDamageType(int type)
	{
		return type == HitsplatID.DAMAGE_ME
			|| type == HitsplatID.DAMAGE_ME_CYAN
			|| type == HitsplatID.DAMAGE_ME_ORANGE
			|| type == HitsplatID.DAMAGE_ME_WHITE
			|| type == HitsplatID.DAMAGE_ME_YELLOW
			|| isMaxHitType(type);
	}

	private boolean handleDeathFeeMessage(String msg)
	{
		if (DEATH_STORED_PATTERN.matcher(msg).find())
		{
			deathGravestoneActive = true;
			return true;
		}
		if (msg.equals("You successfully retrieved everything from your gravestone."))
		{
			deathReclaimTicks = 2;
			deathGravestoneActive = false;
			return true;
		}
		Matcher charge = DEATH_FEE_PATTERN.matcher(msg);
		if (charge.find())
		{
			pendingDeathCharge += parseCoins(charge.group(1));
			deathReclaimTicks = 2;
			return true;
		}
		Matcher payment = DEATH_PAYMENT_PATTERN.matcher(msg);
		if (payment.matches())
		{
			pendingDeathPayment += parseCoins(payment.group(2));
			deathPaymentAge = 0;
			if (deathGravestoneActive || "coffer".equalsIgnoreCase(payment.group(1)))
			{
				deathReclaimTicks = Math.max(deathReclaimTicks, 2);
				deathPaymentConfirmed = true;
			}
			return true;
		}
		return false;
	}

	private void settleDeathFeeTick()
	{
		if (deathReclaimTicks > 0)
		{
			deathReclaimTicks--;
			if (pendingDeathPayment > 0L) deathPaymentConfirmed = true;
			if (deathReclaimTicks == 0) deathGravestoneActive = false;
		}

		long settled = 0L;
		if (pendingDeathCharge > 0L)
		{
			// The full charge includes any bank/coffer payment lines announced alongside it.
			settled = pendingDeathCharge;
			pendingDeathCharge = 0L;
			pendingDeathPayment = 0L;
			deathPaymentConfirmed = false;
			deathPaymentAge = 0;
		}
		else if (pendingDeathPayment > 0L)
		{
			if (++deathPaymentAge < (deathPaymentConfirmed ? 2 : 3))
			{
				return;
			}
			if (deathPaymentConfirmed)
			{
				settled = pendingDeathPayment;
			}
			pendingDeathPayment = 0L;
			deathPaymentConfirmed = false;
			deathPaymentAge = 0;
		}

		if (settled > 0L && config.wrappedLoot())
		{
			synchronized (stateLock)
			{
				ensureLoot(ensureActiveBatchLocked()).deathFeesGp += settled;
			}
		}
	}

	private static long parseCoins(String amount)
	{
		String digits = amount.replace(",", "");
		if (digits.isEmpty() || digits.length() > 12) return 0L;
		try
		{
			return Long.parseLong(digits);
		}
		catch (NumberFormatException ignored)
		{
			return 0L;
		}
	}

	private void recordDirectLoot(String source, Collection<ItemStack> stacks)
	{
		Map<Integer, Integer> quantities = itemQuantities(stacks);
		if (quantities.isEmpty()) return;
		long now = System.currentTimeMillis();
		pruneDirectLoot(now);
		directLoot.add(new DirectLootEntry(source.toLowerCase(Locale.ROOT), quantities, now));
	}

	private boolean consumeDirectLoot(String source, Collection<ItemStack> stacks)
	{
		long now = System.currentTimeMillis();
		pruneDirectLoot(now);
		if (directLoot.isEmpty()) return false;
		String key = source.toLowerCase(Locale.ROOT);
		Map<Integer, Integer> quantities = itemQuantities(stacks);
		for (Iterator<DirectLootEntry> it = directLoot.iterator(); it.hasNext();)
		{
			DirectLootEntry entry = it.next();
			if (entry.source.equals(key) && entry.quantities.equals(quantities))
			{
				it.remove();
				return true;
			}
		}
		return false;
	}

	private void pruneDirectLoot(long now)
	{
		directLoot.removeIf(entry -> now - entry.observedAt > DIRECT_LOOT_DEDUPE_MS);
	}

	private static Map<Integer, Integer> itemQuantities(Collection<ItemStack> stacks)
	{
		Map<Integer, Integer> map = new HashMap<>();
		if (stacks == null) return map;
		for (ItemStack s : stacks)
		{
			if (s == null || s.getQuantity() <= 0) continue;
			map.merge(s.getId(), s.getQuantity(), Integer::sum);
		}
		return map;
	}

	private static void incrementMap(Map<String, Long> map, String key, long delta)
	{
		if (key == null || key.isBlank() || delta <= 0L) return;
		map.merge(key, delta, Long::sum);
	}

	private static AnchorModels.PlayerIdentity playerIdentity(String name, String accountHash)
	{
		AnchorModels.PlayerIdentity id = new AnchorModels.PlayerIdentity();
		id.name = name;
		id.accountHash = accountHash;
		return id;
	}

	private static String cleanName(String raw)
	{
		if (raw == null) return "";
		String cleaned = Text.removeTags(raw).trim();
		return cleaned.length() <= 80 ? cleaned : cleaned.substring(0, 80);
	}

	private static WrappedModels.CombatDelta ensureCombat(WrappedModels.WrappedBatchRequest b)
	{
		if (b.combat == null) b.combat = new WrappedModels.CombatDelta();
		return b.combat;
	}

	private static WrappedModels.LootDelta ensureLoot(WrappedModels.WrappedBatchRequest b)
	{
		if (b.loot == null) b.loot = new WrappedModels.LootDelta();
		return b.loot;
	}

	private static WrappedModels.HabitsDelta ensureHabits(WrappedModels.WrappedBatchRequest b)
	{
		if (b.habits == null) b.habits = new WrappedModels.HabitsDelta();
		return b.habits;
	}

	private static WrappedModels.SkillingDelta ensureSkilling(WrappedModels.WrappedBatchRequest b)
	{
		if (b.skilling == null) b.skilling = new WrappedModels.SkillingDelta();
		return b.skilling;
	}

	private static WrappedModels.ClanChatDelta ensureClanChat(WrappedModels.WrappedBatchRequest b)
	{
		if (b.clanChat == null) b.clanChat = new WrappedModels.ClanChatDelta();
		return b.clanChat;
	}

	private static WrappedModels.GeDelta ensureGe(WrappedModels.WrappedBatchRequest b)
	{
		if (b.ge == null) b.ge = new WrappedModels.GeDelta();
		return b.ge;
	}

	private static WrappedModels.BankDelta ensureBank(WrappedModels.WrappedBatchRequest b)
	{
		if (b.bank == null) b.bank = new WrappedModels.BankDelta();
		return b.bank;
	}

	private static final class DirectLootEntry
	{
		final String source;
		final Map<Integer, Integer> quantities;
		final long observedAt;

		DirectLootEntry(String source, Map<Integer, Integer> quantities, long observedAt)
		{
			this.source = source;
			this.quantities = quantities;
			this.observedAt = observedAt;
		}
	}

	private static final class GeSlotSnapshot
	{
		final int itemId;
		final boolean buy;
		final long price;
		final int total;
		final int filled;
		final long spent;
		final GrandExchangeOfferState state;

		GeSlotSnapshot(int itemId, boolean buy, long price, int total, int filled, long spent, GrandExchangeOfferState state)
		{
			this.itemId = itemId;
			this.buy = buy;
			this.price = price;
			this.total = total;
			this.filled = filled;
			this.spent = spent;
			this.state = state;
		}

		boolean sameOrder(GeSlotSnapshot other)
		{
			return itemId == other.itemId && buy == other.buy && price == other.price && total == other.total;
		}
	}
}
