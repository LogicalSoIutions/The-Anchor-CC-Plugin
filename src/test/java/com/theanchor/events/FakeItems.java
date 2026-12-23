package com.theanchor.events;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import net.runelite.api.Client;
import net.runelite.api.EnumComposition;
import net.runelite.api.ItemComposition;
import net.runelite.api.StructComposition;
import net.runelite.client.game.ItemManager;
import net.runelite.http.api.item.ItemPrice;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** A small collection log cache, plus a GE search that returns partial matches like the real one. */
final class FakeItems
{
	final Client client = mock(Client.class);
	final ItemManager manager = mock(ItemManager.class);
	private final List<Integer> logIds = new ArrayList<>();
	private final List<ItemPrice> priced = new ArrayList<>();

	FakeItems()
	{
		untradeable(28285, "Ultor vestige");
		untradeable(28279, "Bellator vestige");
		untradeable(28323, "Siren's staff");
		untradeable(29788, "Araxyte head");
		untradeable(13273, "Unsired");
		untradeable(31130, "Dom");
		untradeable(29836, "Nid");
		untradeable(6798, "Earth warrior champion scroll");
		untradeable(11850, "Graceful hood");
		untradeable(21061, "Graceful hood");
		item(20997, "Twisted bow", true);
		price(20997, "Twisted bow", 1_500_000_000);
		logIds.add(20997);
		item(11832, "Saradomin sword", true);
		price(11832, "Saradomin sword", 40_000);
		when(manager.search(anyString())).thenAnswer(call ->
		{
			String query = call.<String>getArgument(0).toLowerCase();
			return priced.stream().filter(price -> price.getName().toLowerCase().contains(query)).collect(Collectors.toList());
		});
		cache();
	}

	CollectionItemResolver resolver() { return new CollectionItemResolver(client, manager); }

	void cache()
	{
		enumOf(2102, 471);
		struct(471, 683, 2103);
		enumOf(2103, 476);
		struct(476, 690, 2109);
		enumOf(2109, logIds.stream().mapToInt(Integer::intValue).toArray());
	}

	private void untradeable(int id, String name) { item(id, name, false); logIds.add(id); }

	ItemComposition item(int id, String name, boolean tradeable)
	{
		ItemComposition composition = mock(ItemComposition.class);
		when(composition.getName()).thenReturn(name);
		when(composition.getMembersName()).thenReturn(name);
		when(composition.getNote()).thenReturn(-1);
		when(composition.isTradeable()).thenReturn(tradeable);
		when(manager.getItemComposition(id)).thenReturn(composition);
		return composition;
	}

	void price(int id, String name, long value)
	{
		ItemPrice price = new ItemPrice();
		price.setId(id);
		price.setName(name);
		priced.add(price);
		when(manager.getItemPrice(id)).thenReturn(value);
	}

	private void enumOf(int id, int... values)
	{
		EnumComposition composition = mock(EnumComposition.class);
		when(composition.getIntVals()).thenReturn(values);
		when(client.getEnum(id)).thenReturn(composition);
	}

	private void struct(int id, int param, int value)
	{
		StructComposition struct = mock(StructComposition.class);
		when(struct.getIntValue(param)).thenReturn(value);
		when(client.getStructComposition(id)).thenReturn(struct);
	}
}
