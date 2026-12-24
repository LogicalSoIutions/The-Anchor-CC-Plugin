package com.theanchor.events;

import com.theanchor.evidence.EventPipeline;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.BingoService;
import com.theanchor.service.PartyTracker;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.events.ChatMessage;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.Mock;
import org.mockito.junit.MockitoJUnitRunner;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@RunWith(MockitoJUnitRunner.Silent.class)
public class RewardObservationsTest
{
	private final FakeItems fake = new FakeItems();
	private final Client client = fake.client;
	@Mock private EventPipeline pipeline;
	@Mock private BingoService bingo;
	@Mock private PartyTracker parties;
	private final RewardObservations rewards = new RewardObservations();
	private final List<Event> events = new ArrayList<>();

	@Before
	public void setUp() throws Exception
	{
		inject(rewards, "client", client);
		inject(rewards, "pipeline", pipeline);
		inject(rewards, "bingo", bingo);
		inject(rewards, "parties", parties);
		doReturn(mock(Player.class)).when(client).getLocalPlayer();
		when(bingo.matchingItems(any(), any(), any())).thenReturn(List.of());
		when(parties.resolveCollectionLogSource(any())).thenAnswer(call -> call.getArgument(0));
		doAnswer(call ->
		{
			events.add(new Event(call.getArgument(0), call.getArgument(1), call.getArgument(4)));
			return null;
		}).when(pipeline).captureObserved(any(), any(), any(), any(), any(), any(), anyBoolean(), any(), any(), anyBoolean(), any());
	}

	@Test
	public void oneDropGivesOneLootAndOneLogEventInOneGroup()
	{
		loot(item(28285, "Ultor vestige"));
		unlock("Ultor vestige");
		settle();
		assertOneDrop(28285);
	}

	@Test
	public void staysGroupedWhenTheLootIdDiffersFromTheLogId()
	{
		loot(item(25624, "Unsired"));
		unlock("Unsired");
		settle();
		assertEquals(2, events.size());
		assertEquals(events.get(0).group, events.get(1).group);
		assertEquals(13273, only("collection_log").itemId);
	}

	@Test
	public void sharedNameTakesTheLootId()
	{
		loot(item(21061, "Graceful hood"));
		unlock("Graceful hood");
		settle();
		assertOneDrop(21061);
	}

	@Test
	public void unknownNameTakesTheLootId()
	{
		loot(item(40000, "Brand new item"), item(526, "Bones"));
		unlock("Brand new item");
		settle();
		assertOneDrop(40000);
	}

	@Test
	public void doesNotGuessBetweenSeveralLootIdsOrRewards()
	{
		loot(item(11850, "Graceful hood"), item(21061, "Graceful hood"));
		unlock("Graceful hood");
		settle();
		assertEquals(0, only("collection_log").itemId);

		events.clear();
		rewards.reset();
		loot(item(40000, "Brand new item"));
		loot(item(40000, "Brand new item"));
		unlock("Brand new item");
		rewards.tick(System.currentTimeMillis() + 8_500L);
		assertEquals(0, only("collection_log").itemId);
	}

	@Test
	public void unresolvedUnlockIsStillSentWithItsExactName()
	{
		unlock("Brand New Item");
		rewards.tick(System.currentTimeMillis() + 8_500L);
		AnchorModels.Item sent = only("collection_log");
		assertEquals(0, sent.itemId);
		assertEquals("Brand New Item", sent.name);
	}

	@Test
	public void petsUseTheSameResolverAndHeronKeepsItsSpecialCase() throws Exception
	{
		fake.item(13320, "Heron", false);
		PetEventListener pets = new PetEventListener();
		inject(pets, "rewards", rewards);
		inject(pets, "client", client);
		inject(pets, "itemManager", fake.manager);
		inject(pets, "itemResolver", fake.resolver());
		pets.onChatMessage(chat("Untradeable drop: Nid"));
		pets.onChatMessage(chat("Untradeable drop: Heron"));
		pets.onChatMessage(chat("Untradeable drop: Dom"));
		rewards.tick(System.currentTimeMillis() + 8_500L);
		assertEquals(Arrays.asList(29836, 13320, 31130),
			events.stream().map(event -> event.items.get(0).itemId).collect(Collectors.toList()));
	}

	@Test
	public void clanBroadcastWithoutTheFinalPeriodIsTheSamePet() throws Exception
	{
		Player local = mock(Player.class);
		when(local.getName()).thenReturn("SasiroJr");
		doReturn(local).when(client).getLocalPlayer();
		PetEventListener pets = new PetEventListener();
		inject(pets, "rewards", rewards);
		inject(pets, "client", client);
		inject(pets, "itemManager", fake.manager);
		inject(pets, "itemResolver", fake.resolver());
		pets.onChatMessage(chat("You have a funny feeling like you're being followed."));
		pets.onChatMessage(chat("New item added to your collection log: Vet'ion jr."));
		ChatMessage broadcast = chat("SasiroJr has a funny feeling like  being followed: Vet'ion jr. at  killcount (Vet'ion),"
			+ "  killcount (Calvar'ion) from Vet'ion.");
		broadcast.setType(ChatMessageType.CLAN_MESSAGE);
		pets.onChatMessage(broadcast);
		rewards.tick(System.currentTimeMillis() + 8_500L);
		assertEquals("Vet'ion jr.", only("pet").name);
	}

	private void loot(AnchorModels.Item... items)
	{
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = "npc";
		source.name = "Vardorvis";
		rewards.observeLoot(source, Arrays.asList(items), Arrays.asList(items), Map.of());
	}

	/** Goes through the real chat listener. */
	private void unlock(String name)
	{
		try
		{
			CollectionLogEventListener listener = new CollectionLogEventListener();
			inject(listener, "rewards", rewards);
			inject(listener, "client", client);
			inject(listener, "itemResolver", fake.resolver());
			inject(listener, "parties", parties);
			listener.onChatMessage(chat("New item added to your collection log: <col=ef1020>" + name + "</col>"));
			listener.onChatMessage(chat("New item added to your collection log: " + name));
		}
		catch (ReflectiveOperationException e) { throw new AssertionError(e); }
	}

	private void settle() { rewards.tick(System.currentTimeMillis() + 3_500L); }

	private void assertOneDrop(int itemId)
	{
		assertEquals(Arrays.asList("loot", "collection_log"), events.stream().map(event -> event.type).collect(Collectors.toList()));
		assertEquals(events.get(0).group, events.get(1).group);
		assertEquals(itemId, only("collection_log").itemId);
	}

	private AnchorModels.Item only(String type)
	{
		List<Event> matches = events.stream().filter(event -> type.equals(event.type)).collect(Collectors.toList());
		assertEquals(1, matches.size());
		return matches.get(0).items.get(0);
	}

	private static ChatMessage chat(String text)
	{
		ChatMessage message = new ChatMessage();
		message.setType(ChatMessageType.GAMEMESSAGE);
		message.setMessage(text);
		return message;
	}

	private static AnchorModels.Item item(int id, String name)
	{
		AnchorModels.Item item = new AnchorModels.Item();
		item.itemId = id;
		item.name = name;
		item.quantity = 1;
		return item;
	}

	private static void inject(Object target, String field, Object value) throws ReflectiveOperationException
	{
		java.lang.reflect.Field declared = target.getClass().getDeclaredField(field);
		declared.setAccessible(true);
		declared.set(target, value);
	}

	private static final class Event
	{
		private final String type;
		private final String group;
		private final List<AnchorModels.Item> items;

		private Event(String type, String group, List<AnchorModels.Item> items)
		{
			this.type = type;
			this.group = group;
			this.items = items;
		}
	}
}
