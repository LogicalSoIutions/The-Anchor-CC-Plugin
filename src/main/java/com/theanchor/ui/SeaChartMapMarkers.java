package com.theanchor.ui;

import com.theanchor.AnchorConfig;
import com.theanchor.progress.SeaChart;
import com.theanchor.seacharting.DrinkHazard;
import com.theanchor.seacharting.SeaChartingEvent;
import com.theanchor.seacharting.SeaChartingEventService;
import com.theanchor.seacharting.SeaChartingEventService.ChartState;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.DBTableID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.ui.overlay.worldmap.WorldMapPoint;
import net.runelite.client.ui.overlay.worldmap.WorldMapPointManager;

/**
 * Shows the charts the clan still needs on the world map. Finished charts are left off to keep the map readable.
 * The Reimagined World Map plugin copies RuneLite's map points, so these appear there too.
 */
public class SeaChartMapMarkers
{
	private static final BufferedImage NEEDED = dot(SeaChartMarkerOverlay.NEEDED);
	private static final BufferedImage CLANMATE = dot(SeaChartMarkerOverlay.CLANMATE);

	private final Client client;
	private final SeaChartingEventService service;
	private final AnchorConfig config;
	private final WorldMapPointManager map;
	private final Map<SeaChart, ChartState> shown = new EnumMap<>(SeaChart.class);
	private final Map<SeaChart, WorldMapPoint> points = new EnumMap<>(SeaChart.class);

	@Inject
	SeaChartMapMarkers(Client client, SeaChartingEventService service, AnchorConfig config, WorldMapPointManager map)
	{
		this.client = client;
		this.service = service;
		this.config = config;
		this.map = map;
	}

	@Subscribe
	public synchronized void onGameTick(GameTick event)
	{
		if (!config.seaChartMapMarkers() || !service.isActive()) { clear(); return; }
		for (Map.Entry<SeaChart, SeaChartingEvent.Location> entry : service.chartPositions().entrySet())
		{
			SeaChart chart = entry.getKey();
			ChartState state = service.chartState(chart, client.getVarbitValue(chart.varbit) > 0);
			if (state == ChartState.DONE) state = null;
			if (state == shown.get(chart)) continue;
			WorldMapPoint old = points.remove(chart);
			if (old != null) map.remove(old);
			shown.remove(chart);
			if (state == null) continue;
			SeaChartingEvent.Location at = entry.getValue();
			WorldMapPoint point = new WorldMapPoint(new WorldPoint(at.x, at.y, at.plane), state == ChartState.NEEDED ? NEEDED : CLANMATE);
			String hint = hint(chart);
			point.setTooltip(chart.label() + (state == ChartState.NEEDED ? ": needed" : ": clanmate needed")
				+ (DrinkHazard.of(chart) == null ? "" : ", " + DrinkHazard.of(chart).effect()) + (hint == null ? "" : ". " + hint));
			shown.put(chart, state);
			points.put(chart, point);
			map.add(point);
		}
	}

	public synchronized void clear()
	{
		points.values().forEach(map::remove);
		points.clear();
		shown.clear();
	}

	private String hint(SeaChart chart)
	{
		Object[] hint = client.getDBTableField(chart.row, DBTableID.SailingChartingCore.COL_HINT, 0);
		return hint == null || hint.length == 0 ? null : String.valueOf(hint[0]);
	}

	private static BufferedImage dot(Color color)
	{
		BufferedImage image = new BufferedImage(11, 11, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = image.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		graphics.setColor(Color.BLACK);
		graphics.fillOval(0, 0, 11, 11);
		graphics.setColor(color);
		graphics.fillOval(2, 2, 7, 7);
		graphics.dispose();
		return image;
	}
}
