package com.theanchor.events;

import com.theanchor.model.AnchorModels;
import net.runelite.api.ItemComposition;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

public class CollectionItemResolverTest
{
	private final FakeItems items = new FakeItems();
	private final CollectionItemResolver resolver = items.resolver();

	@Test
	public void resolvesExactNames()
	{
		assertId(28285, "Ultor vestige");
		assertId(28279, "Bellator vestige");
		assertId(28323, "Siren's staff");
		assertId(29788, "Araxyte head");
		assertId(13273, "Unsired");
		assertId(6798, "Earth warrior champion scroll");
		assertId(28285, " <col=ff0000>ULTOR vestige</col>\u00a0");
	}

	@Test
	public void rejectsPartialMatches()
	{
		assertId(31130, "Dom");
		assertId(0, "Saradom");
		assertId(0, "Ultor");
		assertId(0, "");
		// Even with no log entry, the GE search result for "Dom" must not be used.
		when(items.client.getEnum(2102)).thenReturn(null);
		assertEquals(0, items.resolver().resolve("Dom").itemId);
	}

	@Test
	public void leavesSharedAndUnknownNamesUnresolved()
	{
		assertId(0, "Graceful hood");
		assertId(0, "Brand new item");
	}

	@Test
	public void keepsTradeableValueAndInventsNoneForUntradeables()
	{
		AnchorModels.Item bow = resolver.resolve("Twisted bow");
		assertEquals(20997, bow.itemId);
		assertEquals(1_500_000_000L, bow.unitGeValue);
		assertEquals(1_500_000_000L, bow.totalGeValue);
		assertTrue(bow.tradeable);

		when(items.manager.getItemPrice(28285)).thenReturn(123L);
		AnchorModels.Item vestige = resolver.resolve("Ultor vestige");
		assertFalse(vestige.tradeable);
		assertEquals(0L, vestige.unitGeValue);
		assertEquals(0L, vestige.totalGeValue);
	}

	@Test
	public void ignoresTheFreeWorldNameSuffix()
	{
		ItemComposition vestige = items.item(28285, "Ultor vestige", false);
		when(vestige.getName()).thenReturn("Ultor vestige (Members)");
		assertId(28285, "Ultor vestige");
	}

	@Test
	public void readsTheCacheOnceButRetriesAfterFailure()
	{
		when(items.client.getStructComposition(anyInt())).thenThrow(new IllegalStateException("not loaded"));
		assertId(0, "Ultor vestige");
		assertId(20997, "Twisted bow");
		reset(items.client);
		items.cache();
		assertId(28285, "Ultor vestige");
		assertId(28279, "Bellator vestige");
		verify(items.client, times(1)).getEnum(2102);
	}

	private void assertId(int expected, String name)
	{
		AnchorModels.Item item = resolver.resolve(name);
		assertEquals(expected, item.itemId);
		assertEquals(name, item.name);
		assertEquals(1, item.quantity);
	}
}
