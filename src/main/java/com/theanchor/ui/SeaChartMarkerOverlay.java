package com.theanchor.ui;

import com.theanchor.AnchorConfig;
import com.theanchor.progress.SeaChart;
import com.theanchor.seacharting.DrinkHazard;
import com.theanchor.seacharting.SeaChartingEvent;
import com.theanchor.seacharting.SeaChartingEventService;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.Map;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.OverlayUtil;

/** Marks nearby charting spots with whether the clan still needs them. */
public class SeaChartMarkerOverlay extends Overlay
{
	static final Color NEEDED = new Color(60, 220, 90);
	static final Color CLANMATE = new Color(255, 160, 40);
	private static final Color HAZARD = new Color(255, 70, 70);
	private static final Color DONE = new Color(150, 150, 150);
	private static final int RADIUS = 8;

	private final Client client;
	private final SeaChartingEventService service;
	private final AnchorConfig config;

	@Inject
	SeaChartMarkerOverlay(Client client, SeaChartingEventService service, AnchorConfig config)
	{
		this.client = client;
		this.service = service;
		this.config = config;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.ABOVE_SCENE);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (!config.seaChartMarkers() || !service.isActive()) return null;
		// Boats have their own small world view; charts are always on the main one.
		WorldView world = client.getTopLevelWorldView();
		if (world == null || world.isInstance()) return null;
		for (Map.Entry<SeaChart, SeaChartingEvent.Location> entry : service.chartPositions().entrySet())
		{
			SeaChartingEvent.Location at = entry.getValue();
			if (at.plane != world.getPlane()) continue;
			LocalPoint tile = LocalPoint.fromWorld(world, at.x, at.y);
			if (tile == null) continue;
			SeaChart chart = entry.getKey();
			boolean charted = client.getVarbitValue(chart.varbit) > 0;
			SeaChartingEventService.ChartState state = service.chartState(chart, charted);
			DrinkHazard hazard = charted ? null : DrinkHazard.of(chart);
			if (state == null && hazard == null) continue;
			Point point = Perspective.localToCanvas(client, tile, at.plane);
			if (point != null) draw(graphics, point, chart.label(), state, hazard);
		}
		return null;
	}

	/** The state is null for a dangerous drink that does not count for the event. */
	private static void draw(Graphics2D graphics, Point point, String label, SeaChartingEventService.ChartState state, DrinkHazard hazard)
	{
		boolean done = state == SeaChartingEventService.ChartState.DONE;
		Color color = done ? DONE : state == SeaChartingEventService.ChartState.NEEDED ? NEEDED : CLANMATE;
		String text = label + (state == null ? "" : done ? ": done"
			: state == SeaChartingEventService.ChartState.NEEDED ? ": needed" : ": clanmate needed");
		if (hazard != null)
		{
			color = HAZARD;
			text += (state == null ? ": " : ", ") + hazard.effect();
		}
		int x = point.getX(), y = point.getY();
		graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		graphics.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), done ? 110 : 200));
		graphics.fillOval(x - RADIUS, y - RADIUS, RADIUS * 2, RADIUS * 2);
		graphics.setColor(Color.BLACK);
		graphics.setStroke(new BasicStroke(1.5f));
		graphics.drawOval(x - RADIUS, y - RADIUS, RADIUS * 2, RADIUS * 2);
		if (done)
		{
			graphics.setColor(Color.WHITE);
			graphics.setStroke(new BasicStroke(2f));
			graphics.drawPolyline(new int[]{x - 4, x - 1, x + 4}, new int[]{y, y + 3, y - 4}, 3);
		}
		FontMetrics metrics = graphics.getFontMetrics();
		OverlayUtil.renderTextLocation(graphics, new Point(x - metrics.stringWidth(text) / 2, y - RADIUS - 4), text, color);
	}
}
