package com.theanchor.events;

import com.theanchor.model.AnchorModels;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.ItemComposition;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.Text;
import net.runelite.http.api.item.ItemPrice;

/**
 * Resolves collection log item names, including untradeables, to item IDs.
 * Only exact names resolve; a name shared by several items stays unresolved so that
 * {@link RewardObservations} can take the ID from the loot. Client thread only.
 */
@Slf4j
@Singleton
public class CollectionItemResolver
{
	// Verified against the live game cache of 2026-12-16 (OpenRS2 archive 2807):
	// tabs enum -> tab struct -> pages enum -> page struct -> items enum.
	static final int TABS_ENUM = 2102;
	static final int TAB_PAGES_PARAM = 683;
	static final int PAGE_ITEMS_PARAM = 690;

	private final Client client;
	private final ItemManager itemManager;
	private Map<String, Set<Integer>> idsByName = Collections.emptyMap();

	@Inject
	CollectionItemResolver(Client client, ItemManager itemManager)
	{
		this.client = client;
		this.itemManager = itemManager;
	}

	/** Reads the collection log from the game cache once; a failed read is retried on the next call. */
	public void prepare()
	{
		if (!idsByName.isEmpty()) return;
		try
		{
			Map<String, Set<Integer>> loaded = new HashMap<>();
			for (int tab : enumValues(TABS_ENUM))
				for (int page : enumValues(client.getStructComposition(tab).getIntValue(TAB_PAGES_PARAM)))
					for (int itemId : enumValues(client.getStructComposition(page).getIntValue(PAGE_ITEMS_PARAM)))
					{
						String key = key(name(itemManager.getItemComposition(itemId)));
						if (!key.isEmpty()) loaded.computeIfAbsent(key, ignored -> new TreeSet<>()).add(itemId);
					}
			idsByName = loaded;
			log.debug("Loaded {} collection log item names", loaded.size());
		}
		catch (RuntimeException e)
		{
			log.warn("Could not read collection log items from the game cache", e);
		}
	}

	/** Always returns an item with the given name; its ID is 0 when the name is unknown or ambiguous. */
	AnchorModels.Item resolve(String itemName)
	{
		AnchorModels.Item item = new AnchorModels.Item();
		item.name = itemName;
		item.quantity = 1;
		try
		{
			applyId(item, findId(key(itemName)));
		}
		catch (RuntimeException e)
		{
			log.debug("Could not resolve item \"{}\"", itemName, e);
		}
		return item;
	}

	private int findId(String key)
	{
		if (key.isEmpty()) return 0;
		prepare();
		Set<Integer> ids = idsByName.get(key);
		if (ids == null) ids = exactPricedIds(key);
		return ids.size() == 1 ? ids.iterator().next() : 0;
	}

	/** Covers tradeables if the cache layout changes. The search itself also returns partial matches. */
	private Set<Integer> exactPricedIds(String key)
	{
		Set<Integer> ids = new TreeSet<>();
		List<ItemPrice> matches = itemManager.search(key);
		if (matches == null) return ids;
		for (ItemPrice match : matches)
		{
			ItemComposition composition = itemManager.getItemComposition(match.getId());
			if (composition != null && composition.getNote() == -1 && key.equals(key(name(composition))))
				ids.add(match.getId());
		}
		return ids;
	}

	private void applyId(AnchorModels.Item item, int itemId)
	{
		if (itemId <= 0) return;
		item.itemId = itemId;
		ItemComposition composition = itemManager.getItemComposition(itemId);
		if (composition == null) return;
		item.tradeable = composition.isTradeable();
		item.stackable = composition.isStackable();
		// RuneLite prices some untradeables by their components; those have no GE value of their own.
		if (!item.tradeable) return;
		long price = itemManager.getItemPrice(itemId);
		if (price <= 0) price = itemManager.getItemPriceWithSource(itemId, true);
		item.unitGeValue = price;
		item.totalGeValue = price * item.quantity;
	}

	private int[] enumValues(int enumId)
	{
		EnumComposition values = client.getEnum(enumId);
		return values.getIntVals();
	}

	/** On free worlds getName() has a " (Members)" suffix, which must not end up in the session's map. */
	private static String name(ItemComposition composition)
	{
		if (composition == null) return null;
		String name = composition.getMembersName();
		return name == null ? composition.getName() : name;
	}

	private static String key(String name)
	{
		return name == null ? "" : Text.removeTags(name).replace('\u00a0', ' ').trim().toLowerCase(Locale.ROOT);
	}
}
