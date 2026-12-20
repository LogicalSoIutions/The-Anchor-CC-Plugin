package com.theanchor.wrapped;

import com.theanchor.model.AnchorModels;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class WrappedModels
{
	private WrappedModels() {}

	public static final class TopDrop
	{
		public int itemId;
		public String itemName;
		public int quantity;
		public long valueGp;
		public String source;
		public String at;

		public TopDrop() {}

		public TopDrop(int itemId, String itemName, int quantity, long valueGp, String source, String at)
		{
			this.itemId = itemId;
			this.itemName = itemName;
			this.quantity = quantity;
			this.valueGp = valueGp;
			this.source = source;
			this.at = at;
		}
	}

	public static final class CombatDelta
	{
		public long deaths;
		public long damageDealt;
		public long damageTaken;
		public long healed;
		public int maxHit;
		public long maxHitSplats;
		public long zeroHits;
		public Map<String, Long> killsByNpc = new LinkedHashMap<>();
		public Map<String, Long> deathsBySource = new LinkedHashMap<>();
		public Map<String, Long> deathsByRegion = new LinkedHashMap<>();
		public Map<String, Long> weaponAttacks = new LinkedHashMap<>();
		public Map<String, Long> foodEaten = new LinkedHashMap<>();
		public Map<String, Long> potionsSipped = new LinkedHashMap<>();

		public boolean isEmpty()
		{
			return deaths == 0 && damageDealt == 0 && damageTaken == 0 && healed == 0
				&& maxHit == 0 && maxHitSplats == 0 && zeroHits == 0
				&& killsByNpc.isEmpty() && deathsBySource.isEmpty() && deathsByRegion.isEmpty()
				&& weaponAttacks.isEmpty() && foodEaten.isEmpty() && potionsSipped.isEmpty();
		}
	}

	public static final class LootDelta
	{
		public long totalGp;
		public long clueGp;
		public long deathFeesGp;
		public Map<String, Long> lootGpBySource = new LinkedHashMap<>();
		public Map<String, Long> cluesByTier = new LinkedHashMap<>();
		public List<TopDrop> topDrops = new ArrayList<>();
		public long bestClueValueGp;
		public String bestClueTier;

		public boolean isEmpty()
		{
			return totalGp == 0 && clueGp == 0 && deathFeesGp == 0
				&& lootGpBySource.isEmpty() && cluesByTier.isEmpty()
				&& topDrops.isEmpty() && bestClueValueGp == 0;
		}
	}

	public static final class HabitsDelta
	{
		public long activeTicks;
		public long sessions;
		public long longestSessionTicks;
		public List<String> activeDays = new ArrayList<>();
		public long worldHops;
		public long tilesWalked;
		public Map<String, Long> hourTicks = new LinkedHashMap<>();
		public Map<String, Long> dowTicks = new LinkedHashMap<>();
		public Map<String, Long> regionTicks = new LinkedHashMap<>();
		public Map<String, Long> worldTicks = new LinkedHashMap<>();

		public boolean isEmpty()
		{
			return activeTicks == 0 && sessions == 0 && longestSessionTicks == 0
				&& activeDays.isEmpty() && worldHops == 0 && tilesWalked == 0
				&& hourTicks.isEmpty() && dowTicks.isEmpty()
				&& regionTicks.isEmpty() && worldTicks.isEmpty();
		}
	}

	public static final class SkillingDelta
	{
		public long slayerTasksCompleted;
		public int maxSlayerStreak;
		public long slayerPointsEarned;
		public Map<String, Long> slayerKillsByMonster = new LinkedHashMap<>();
		public Map<String, Long> post200mXp = new LinkedHashMap<>();
		public long birdhousesLooted;
		public long herbPatchesHarvested;
		public long farmingContractsCompleted;
		public long musicTracksUnlocked;

		public boolean isEmpty()
		{
			return slayerTasksCompleted == 0 && maxSlayerStreak == 0 && slayerPointsEarned == 0
				&& slayerKillsByMonster.isEmpty() && post200mXp.isEmpty()
				&& birdhousesLooted == 0 && herbPatchesHarvested == 0
				&& farmingContractsCompleted == 0 && musicTracksUnlocked == 0;
		}
	}

	public static final class ClanChatDelta
	{
		public long messagesSent;
		public long gzSent;
		public Map<String, Long> hourMessages = new LinkedHashMap<>();

		public boolean isEmpty()
		{
			return messagesSent == 0 && gzSent == 0 && hourMessages.isEmpty();
		}
	}

	public static final class GeDelta
	{
		public long boughtGp;
		public long soldGp;
		public long tradesCompleted;
		public long biggestBuyGp;
		public String biggestBuyItem;
		public long biggestSellGp;
		public String biggestSellItem;
		public Map<String, Long> itemVolumeGp = new LinkedHashMap<>();

		public boolean isEmpty()
		{
			return boughtGp == 0 && soldGp == 0 && tradesCompleted == 0
				&& biggestBuyGp == 0 && biggestSellGp == 0 && itemVolumeGp.isEmpty();
		}
	}

	public static final class BankDelta
	{
		public Long startValueGp;
		public Long latestValueGp;
		public Long peakValueGp;
		public Long minValueGp;
		public String observedAt;

		public void observe(long value, String at)
		{
			if (startValueGp == null) startValueGp = latestValueGp == null ? value : latestValueGp;
			latestValueGp = value;
			observedAt = at;
			if (peakValueGp == null || value > peakValueGp) peakValueGp = value;
			if (minValueGp == null || value < minValueGp) minValueGp = value;
		}

		public boolean isEmpty()
		{
			return latestValueGp == null;
		}
	}

	public static final class WrappedBatchRequest
	{
		public int schemaVersion = 1;
		public String batchId;
		public String windowStart;
		public String windowEnd;
		public int year;
		public int month;
		public String reason;
		public AnchorModels.PlayerIdentity player;
		public CombatDelta combat;
		public LootDelta loot;
		public HabitsDelta habits;
		public SkillingDelta skilling;
		public ClanChatDelta clanChat;
		public GeDelta ge;
		public BankDelta bank;

		public boolean hasAnyData()
		{
			return (combat != null && !combat.isEmpty())
				|| (loot != null && !loot.isEmpty())
				|| (habits != null && !habits.isEmpty())
				|| (skilling != null && !skilling.isEmpty())
				|| (clanChat != null && !clanChat.isEmpty())
				|| (ge != null && !ge.isEmpty())
				|| (bank != null && !bank.isEmpty());
		}
	}

	public static final class PersistedAccountState
	{
		public WrappedBatchRequest active;
		public List<WrappedBatchRequest> pending = new ArrayList<>();
	}
}
