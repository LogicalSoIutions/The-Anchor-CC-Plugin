package com.theanchor.seacharting;

import com.theanchor.progress.SeaChart;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ItemContainer;
import net.runelite.api.Player;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.ItemID;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class SeaChartingEventTrackerTest
{
	private static final SeaChart CHART = SeaChart.SPYGLASS_WIZARDS_TOWER;

	private final Client client = mock(Client.class, RETURNS_DEEP_STUBS);
	private final SeaChartingEventService service = mock(SeaChartingEventService.class);
	private final WorldView view = mock(WorldView.class);
	private final ItemContainer inventory = mock(ItemContainer.class);
	private SeaChartingEventTracker tracker;

	@Before public void setUp()
	{
		Player player = mock(Player.class);
		when(player.getName()).thenReturn("Player");
		when(player.getWorldView()).thenReturn(view);
		when(view.isTopLevel()).thenReturn(true);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getLocalPlayer()).thenReturn(player);
		when(client.getItemContainer(InventoryID.INV)).thenReturn(inventory);
		when(service.isActive()).thenReturn(true);
		when(service.activeEventId()).thenReturn("event");
		tracker = new SeaChartingEventTracker(client, service);
		tracker.startUp();
	}

	@Test public void chartsLoadedAtLoginAreNotCompletions()
	{
		chart(1);
		ticks(6);
		verify(service, never()).completed(any());
	}

	@Test public void aChartFinishedLaterIsReportedOnce()
	{
		ticks(6);
		chart(1);
		ticks(3);
		// Values can briefly read zero while the game reloads them.
		chart(0); ticks(1);
		chart(1); ticks(1);
		verify(service, times(1)).completed(CHART);
	}

	@Test public void aChartFinishedJustBeforeADisconnectStillCounts()
	{
		ticks(6);
		state(GameState.CONNECTION_LOST);
		chart(1);
		ticks(6);
		verify(service, times(1)).completed(CHART);
	}

	@Test public void chartsFinishedBetweenEventsOrOnAnotherAccountDoNotCount()
	{
		when(service.activeEventId()).thenReturn(null);
		ticks(6);
		state(GameState.LOGIN_SCREEN);
		when(service.activeEventId()).thenReturn("event");
		chart(1);
		ticks(6);
		state(GameState.LOGIN_SCREEN);
		when(client.getAccountHash()).thenReturn(2L);
		doReturn(1).when(client).getVarbitValue(SeaChart.SPYGLASS_SHIPYARD.varbit);
		ticks(6);
		verify(service, never()).completed(any());
	}

	@Test public void aCarriedTeleportDrinkWarnsOnce()
	{
		ticks(6);
		assertNull(tracker.hazard());
		when(inventory.contains(ItemID.SAILING_CHARTING_DRINK_CRATE_WAY_HOME)).thenReturn(true);
		ticks(5);
		assertEquals("teleports you", tracker.hazard().effect());
		verify(client, times(1)).addChatMessage(any(), any(), contains("you are carrying teleports you off the boat"), any());
		when(inventory.contains(ItemID.SAILING_CHARTING_DRINK_CRATE_WAY_HOME)).thenReturn(false);
		ticks(1);
		assertNull(tracker.hazard());
	}

	@SuppressWarnings("unchecked")
	@Test public void sailingUpToAMonsterCrateWarnsUnlessAlreadyDone()
	{
		SeaChart crate = SeaChart.DRINK_CRATE_SNAKE_GRAVY;
		when(service.chartPositions()).thenReturn(Map.of(crate, new SeaChartingEvent.Location(3010, 3000, 0)));
		WorldView top = mock(WorldView.class, RETURNS_DEEP_STUBS);
		WorldEntity boat = mock(WorldEntity.class);
		when(client.getTopLevelWorldView()).thenReturn(top);
		net.runelite.api.IndexedObjectSet<WorldEntity> boats = mock(net.runelite.api.IndexedObjectSet.class);
		doReturn(boats).when(top).worldEntities();
		doReturn(boat).when(boats).byIndex(anyInt());
		when(boat.transformToMainWorld(any())).thenReturn(new LocalPoint(64, 64, 0));
		when(top.getBaseX()).thenReturn(3000);
		when(top.getBaseY()).thenReturn(3000);
		ticks(6);
		assertNull("Ashore", tracker.hazard());
		when(view.isTopLevel()).thenReturn(false);
		ticks(1);
		assertEquals("spawns a monster", tracker.hazard().effect());
		doReturn(1).when(client).getVarbitValue(crate.varbit);
		ticks(1);
		assertNull(tracker.hazard());
	}

	private void chart(int value)
	{
		doReturn(value).when(client).getVarbitValue(CHART.varbit);
		VarbitChanged event = new VarbitChanged();
		event.setVarbitId(CHART.varbit);
		tracker.onVarbitChanged(event);
	}

	private void state(GameState state)
	{
		GameStateChanged event = new GameStateChanged();
		event.setGameState(state);
		tracker.onGameStateChanged(event);
	}

	private void ticks(int count) { for (int i = 0; i < count; i++) tracker.onGameTick(new GameTick()); }
}
