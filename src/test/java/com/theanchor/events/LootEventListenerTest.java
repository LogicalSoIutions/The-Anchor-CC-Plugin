package com.theanchor.events;

import com.theanchor.model.AnchorModels;
import com.theanchor.service.BingoService;
import com.theanchor.service.PartyTracker;
import com.theanchor.service.RulesService;
import com.theanchor.wrapped.WrappedTrackerService;
import java.util.List;
import net.runelite.api.NPCComposition;
import net.runelite.client.events.ServerNpcLoot;
import net.runelite.client.game.ItemStack;
import net.runelite.client.plugins.loottracker.LootReceived;
import net.runelite.http.api.loottracker.LootRecordType;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class LootEventListenerTest
{
	private static final int EGG = 25838;
	private final FakeItems fake = new FakeItems();
	private final RewardObservations rewards = mock(RewardObservations.class);
	private final WrappedTrackerService wrapped = mock(WrappedTrackerService.class);
	private final LootEventListener loot = new LootEventListener();
	private final List<ItemStack> items = List.of(new ItemStack(EGG, 1));

	@Before
	public void setUp() throws Exception
	{
		fake.item(EGG, "Parasitic egg", false);
		RulesService rules = mock(RulesService.class);
		when(rules.current()).thenReturn(new AnchorModels.Rules());
		inject("itemManager", fake.manager);
		inject("rules", rules);
		inject("rewards", rewards);
		inject("wrapped", wrapped);
		inject("bingo", mock(BingoService.class));
		inject("parties", mock(PartyTracker.class));
	}

	@Test
	public void npcEventOnlySuppliesTheIdForTheNextTrackerEvent()
	{
		NPCComposition npc = mock(NPCComposition.class);
		when(npc.getName()).thenReturn("Phosani's Nightmare");
		when(npc.getId()).thenReturn(9416);
		loot.onServerNpcLoot(new ServerNpcLoot(npc, items));
		verifyNoInteractions(rewards, wrapped);

		tracker("Phosani's Nightmare", LootRecordType.NPC);
		tracker("Phosani's Nightmare", LootRecordType.NPC);
		ArgumentCaptor<AnchorModels.Source> source = ArgumentCaptor.forClass(AnchorModels.Source.class);
		verify(rewards, times(2)).observeLoot(source.capture(), any(), any(), any());
		assertEquals(Integer.valueOf(9416), source.getAllValues().get(0).id);
		assertNull(source.getAllValues().get(1).id);
	}

	@Test
	public void anotherNpcsIdIsNotUsed()
	{
		NPCComposition npc = mock(NPCComposition.class);
		when(npc.getName()).thenReturn("Goblin");
		loot.onServerNpcLoot(new ServerNpcLoot(npc, items));
		tracker("Phosani's Nightmare", LootRecordType.NPC);
		ArgumentCaptor<AnchorModels.Source> source = ArgumentCaptor.forClass(AnchorModels.Source.class);
		verify(rewards).observeLoot(source.capture(), any(), any(), any());
		assertNull(source.getValue().id);
	}

	@Test
	public void aKillCountsOnce()
	{
		tracker("Phosani's Nightmare", LootRecordType.NPC);
		verify(rewards, times(1)).observeLoot(any(), any(), any(), any());
		verify(wrapped, times(1)).recordLoot("Phosani's Nightmare", items, LootRecordType.NPC);
	}

	@Test
	public void raidAndChestLootCountsOnce()
	{
		tracker("Theatre of Blood", LootRecordType.EVENT);
		verify(rewards, times(1)).observeLoot(any(), any(), any(), any());
		verify(wrapped, times(1)).recordLoot("Theatre of Blood", items, LootRecordType.EVENT);
	}

	private void tracker(String name, LootRecordType type)
	{
		loot.onLootReceived(new LootReceived(name, 0, type, items, 1, null));
	}

	private void inject(String field, Object value) throws ReflectiveOperationException
	{
		java.lang.reflect.Field declared = LootEventListener.class.getDeclaredField(field);
		declared.setAccessible(true);
		declared.set(loot, value);
	}
}
