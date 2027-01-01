package com.theanchor.ui;

import com.theanchor.AnchorConfig;
import com.theanchor.progress.SeaChart;
import com.theanchor.seacharting.SeaChartingEvent;
import com.theanchor.seacharting.SeaChartingEventService;
import com.theanchor.seacharting.SeaChartingEventService.ChartState;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.api.events.GameTick;
import net.runelite.client.ui.overlay.worldmap.WorldMapPoint;
import net.runelite.client.ui.overlay.worldmap.WorldMapPointManager;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

public class SeaChartMapMarkersTest
{
	@Test public void onlyNeededChartsAreShownAndTheyLeaveWhenDone()
	{
		SeaChartingEventService service = mock(SeaChartingEventService.class);
		AnchorConfig config = mock(AnchorConfig.class);
		int[] count = {0};
		WorldMapPointManager map = new WorldMapPointManager()
		{
			@Override public void add(WorldMapPoint point) { count[0]++; super.add(point); }
			@Override public void remove(WorldMapPoint point) { count[0]--; super.remove(point); }
		};
		SeaChart chart = SeaChart.SPYGLASS_SHIPYARD;
		when(service.isActive()).thenReturn(true);
		when(service.chartPositions()).thenReturn(Map.of(chart, new SeaChartingEvent.Location(3000, 3100, 0)));
		SeaChartMapMarkers markers = new SeaChartMapMarkers(mock(Client.class), service, config, map);
		GameTick tick = new GameTick();

		when(service.chartState(eq(chart), anyBoolean())).thenReturn(ChartState.NEEDED);
		markers.onGameTick(tick);
		assertEquals("Off in the settings", 0, count[0]);
		when(config.seaChartMapMarkers()).thenReturn(true);
		markers.onGameTick(tick);
		markers.onGameTick(tick);
		assertEquals(1, count[0]);
		when(service.chartState(any(), anyBoolean())).thenReturn(ChartState.CLANMATE);
		markers.onGameTick(tick);
		assertEquals(1, count[0]);
		when(service.chartState(any(), anyBoolean())).thenReturn(ChartState.DONE);
		markers.onGameTick(tick);
		assertEquals(0, count[0]);
		when(service.chartState(any(), anyBoolean())).thenReturn(ChartState.NEEDED);
		markers.onGameTick(tick);
		when(service.isActive()).thenReturn(false);
		markers.onGameTick(tick);
		assertEquals("Removed when the event ends", 0, count[0]);
	}
}
