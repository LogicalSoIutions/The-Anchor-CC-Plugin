package com.theanchor.wrapped;

import com.google.gson.Gson;
import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.IndexedObjectSet;
import net.runelite.api.Player;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.GameTick;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.Filepath;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

public class WrappedRegionTest
{
	private static final int BOAT_VIEW = 7;

	private final Client client = mock(Client.class);
	private final Player local = mock(Player.class);
	private final WorldView top = mock(WorldView.class);
	private final AnchorApiClient api = mock(AnchorApiClient.class);
	private WrappedTrackerService service;

	@Before
	public void setUp()
	{
		Filepath directory = mock(Filepath.class);
		when(directory.joinSegment(any())).thenReturn(directory);
		when(client.getGameState()).thenReturn(GameState.LOGGED_IN);
		when(client.getLocalPlayer()).thenReturn(local);
		when(client.getTopLevelWorldView()).thenReturn(top);
		when(client.getWorldView(WorldView.TOPLEVEL)).thenReturn(top);
		when(local.getWorldView()).thenReturn(top);
		when(top.getId()).thenReturn(WorldView.TOPLEVEL);
		when(top.isTopLevel()).thenReturn(true);
		when(top.getSizeX()).thenReturn(104);
		when(top.getSizeY()).thenReturn(104);
		service = new WrappedTrackerService(client, new AnchorConfig() {}, api, mock(ItemManager.class),
			new Gson(), mock(ScheduledExecutorService.class), directory);
		service.onActivated("Player", 1L);
	}

	@Test
	public void normalRegionIsUnchanged()
	{
		scene(3200, 3200);
		at(3222, 3218, 0);
		assertRecorded(Map.of("12850", 1L));
	}

	@Test
	public void instanceUsesTheTemplateRegion()
	{
		scene(6400, 6400);
		// Chunk (2, 3) on plane 1 copies the chunk at 3264, 5152 (region 13136), rotated once.
		instance(1, 2, 3, 1 << 24 | (3264 / 8) << 14 | (5152 / 8) << 3 | 1 << 1);
		at(6400 + 20, 6400 + 27, 1);
		assertRecorded(Map.of("13136", 1L));
	}

	@Test
	public void instanceWithoutATemplateOnlyLeavesOutTheRegion()
	{
		scene(6400, 6400);
		instance(0, 2, 3, -1);
		at(6400 + 20, 6400 + 27, 0);
		assertRecorded(Map.of());
	}

	@Test
	public void instanceLocationOutsideTheSceneOnlyLeavesOutTheRegion()
	{
		scene(6400, 6400);
		instance(0, 2, 3, -1);
		at(6400 + 200, 6400 + 27, 0);
		assertRecorded(Map.of());
	}

	@Test
	public void missingWorldViewOnlyLeavesOutTheRegion()
	{
		when(local.getWorldView()).thenReturn(null);
		at(6420, 6427, 0);
		assertRecorded(Map.of());
	}

	@Test
	public void missingLocationOnlyLeavesOutTheRegion()
	{
		assertRecorded(Map.of());
	}

	@Test
	public void boatUsesItsPlaceOnTheMap()
	{
		scene(3200, 3200);
		boat(new LocalPoint(22 * 128, 18 * 128, WorldView.TOPLEVEL));
		assertRecorded(Map.of("12850", 1L));
	}

	@Test
	public void boatWithoutAMapLocationOnlyLeavesOutTheRegion()
	{
		scene(3200, 3200);
		boat(null);
		assertRecorded(Map.of());
	}

	@Test
	public void tilesWalkedStaysOnSceneCoordinates()
	{
		scene(6400, 6400);
		int[][][] chunks = instance(0, 2, 3, (3264 / 8) << 14 | (5152 / 8) << 3);
		chunks[0][3][3] = (1600 / 8) << 14 | (3200 / 8) << 3;
		at(6400 + 23, 6400 + 27, 0);
		service.onGameTick(new GameTick());
		at(6400 + 24, 6400 + 27, 0);
		service.onGameTick(new GameTick());
		WrappedModels.WrappedBatchRequest batch = flush();
		assertEquals(1L, batch.habits.tilesWalked);
		assertEquals(Map.of("13136", 1L, "6450", 1L), batch.habits.regionTicks);
	}

	/** One tick and one death must always count, whatever happens to the region. */
	private void assertRecorded(Map<String, Long> regions)
	{
		service.onGameTick(new GameTick());
		service.onActorDeath(new ActorDeath(local));
		WrappedModels.WrappedBatchRequest batch = flush();
		assertEquals(1L, batch.habits.activeTicks);
		assertEquals(1L, batch.combat.deaths);
		assertEquals(Map.of("Unknown", 1L), batch.combat.deathsBySource);
		assertEquals(regions, batch.habits.regionTicks);
		assertEquals(regions, batch.combat.deathsByRegion);
	}

	private WrappedModels.WrappedBatchRequest flush()
	{
		service.flushPending("test", false);
		ArgumentCaptor<Object> sent = ArgumentCaptor.forClass(Object.class);
		verify(api).syncWrapped(sent.capture(), any());
		return (WrappedModels.WrappedBatchRequest) sent.getValue();
	}

	private void scene(int baseX, int baseY)
	{
		when(top.getBaseX()).thenReturn(baseX);
		when(top.getBaseY()).thenReturn(baseY);
	}

	private int[][][] instance(int plane, int chunkX, int chunkY, int template)
	{
		int[][][] chunks = new int[4][13][13];
		chunks[plane][chunkX][chunkY] = template;
		when(top.isInstance()).thenReturn(true);
		when(top.getInstanceTemplateChunks()).thenReturn(chunks);
		return chunks;
	}

	private void at(int x, int y, int plane)
	{
		when(local.getWorldLocation()).thenReturn(new WorldPoint(x, y, plane));
	}

	private void boat(LocalPoint onMap)
	{
		WorldView view = mock(WorldView.class);
		WorldEntity entity = mock(WorldEntity.class);
		@SuppressWarnings("unchecked")
		IndexedObjectSet<WorldEntity> entities = mock(IndexedObjectSet.class);
		LocalPoint onBoat = new LocalPoint(4 * 128, 4 * 128, BOAT_VIEW);
		when(view.getId()).thenReturn(BOAT_VIEW);
		when(view.isInstance()).thenReturn(true);
		when(local.getWorldView()).thenReturn(view);
		when(local.getLocalLocation()).thenReturn(onBoat);
		doReturn(entities).when(top).worldEntities();
		when(entities.byIndex(anyInt())).thenAnswer(call -> (int) call.getArgument(0) == BOAT_VIEW ? entity : null);
		when(entity.transformToMainWorld(onBoat)).thenReturn(onMap);
		at(6404, 6404, 0);
	}
}
