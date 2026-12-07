/*
 * Portions adapted from the Llama Club loot notification and tracking code.
 * See LICENSES/llama-LICENSE.txt.
 */
package com.theanchor.events;

import com.theanchor.model.AnchorModels;
import com.theanchor.service.BingoService;
import com.theanchor.service.LootEligibility;
import com.theanchor.service.PartyTracker;
import com.theanchor.service.RulesService;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ItemComposition;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.NpcID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.NpcLootReceived;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.http.api.loottracker.LootRecordType;

@Singleton
public class LootEventListener
{
	@Inject private ItemManager itemManager;
	@Inject private RulesService rules;
	@Inject private RewardObservations rewards;
	@Inject private BingoService bingo;
	@Inject private PartyTracker parties;

	// Loot Tracker republishes the original stack collection for NPC rewards.
	private final Map<Collection<ItemStack>, Boolean> directNpcLoot = new IdentityHashMap<>();

	@Subscribe public void onGameTick(GameTick tick) { directNpcLoot.clear(); }

	/** Yama loot is published by RuneLite as ServerNpcLoot rather than NpcLootReceived. */
	@Subscribe(priority = 100) public void onServerNpcLoot(ServerNpcLoot event)
	{
		NPCComposition composition = event.getComposition();
		if (composition == null || composition.getId() != NpcID.YAMA) return;
		directNpcLoot.put(event.getItems(), true);
		dispatch(event.getItems(), composition.getName(), composition.getId(), "npc");
	}

	@Subscribe(priority = 100) public void onNpcLootReceived(NpcLootReceived event)
	{
		directNpcLoot.put(event.getItems(), true);
		NPC npc = event.getNpc();
		dispatch(event.getItems(), npc == null ? "Unknown" : npc.getName(), npc == null ? null : npc.getId(), "npc");
	}

	@Subscribe public void onLootReceived(LootReceived event)
	{
		if (event.getType() == LootRecordType.PLAYER || directNpcLoot.remove(event.getItems()) != null) return;
		dispatch(event.getItems(), event.getName(), null, event.getType().name().toLowerCase(Locale.ROOT));
	}

	private void dispatch(Collection<ItemStack> stacks, String sourceName, Integer sourceId, String sourceType)
	{
		if (parties != null) parties.observeSource(sourceName);
		bingo.observeSource(sourceId, sourceName);
		Map<Integer, AnchorModels.Item> byId = new LinkedHashMap<>();
		for (ItemStack stack : stacks)
		{
			AnchorModels.Item item = byId.get(stack.getId());
			if (item == null)
			{
				ItemComposition composition = itemManager.getItemComposition(stack.getId());
				if (composition == null) continue;
				item = new AnchorModels.Item();
				item.itemId = stack.getId();
				item.name = composition.getName();
				item.unitGeValue = itemManager.getItemPrice(stack.getId());
				item.tradeable = composition.isTradeable();
				item.stackable = composition.isStackable();
				byId.put(item.itemId, item);
			}
			item.quantity += stack.getQuantity();
			item.totalGeValue = item.unitGeValue * item.quantity;
		}
		List<AnchorModels.Item> allItems = new ArrayList<>(byId.values());
		List<AnchorModels.Item> eligible = new ArrayList<>();
		AnchorModels.Rules current = rules.current();
		for (AnchorModels.Item item : allItems)
			if (LootEligibility.shouldCapture(item, sourceName, current)) eligible.add(item);
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = sourceType;
		source.id = sourceId;
		source.name = sourceName == null || sourceName.isBlank() ? "Unknown" : sourceName;
		rewards.observeLoot(source, allItems, eligible, lootDetails(eligible, source, current));
	}

	private Map<String, Object> lootDetails(List<AnchorModels.Item> items, AnchorModels.Source source, AnchorModels.Rules current)
	{
		Map<String, Object> details = new LinkedHashMap<>();
		if (items.isEmpty()) return details;
		details.put("itemName", items.get(0).name);
		boolean individualAward = items.stream().anyMatch(item ->
			PartyTracker.isIndividualRaidReward(source.name, item.name));
		if (individualAward) details.put("individualAward", true);
		// EventPipeline also requires a confirmed solo encounter for automatic loot submission.
		if (individualAward
			|| items.stream().anyMatch(item -> LootEligibility.isAlwaysSubmit(item, source.name))
			|| items.stream().anyMatch(item -> LootEligibility.meetsMinimumValue(item, current)))
			details.put("autoSubmit", true);
		return details;
	}
}
