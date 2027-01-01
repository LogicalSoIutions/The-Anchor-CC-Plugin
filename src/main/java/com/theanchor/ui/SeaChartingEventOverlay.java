package com.theanchor.ui;

import com.theanchor.AnchorConfig;
import com.theanchor.AnchorPlugin;
import com.theanchor.seacharting.DrinkHazard;
import com.theanchor.seacharting.SeaChartingEvent;
import com.theanchor.seacharting.SeaChartingEventService;
import com.theanchor.seacharting.SeaChartingEventTracker;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import javax.inject.Inject;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

public class SeaChartingEventOverlay extends OverlayPanel
{
	private static final Duration SHOW_BEFORE = Duration.ofMinutes(5);
	private static final Duration SHOW_AFTER = Duration.ofMinutes(15);

	private final SeaChartingEventService service;
	private final AnchorConfig config;
	private final SeaChartingEventTracker tracker;

	@Inject
	public SeaChartingEventOverlay(AnchorPlugin plugin, SeaChartingEventService service, AnchorConfig config,
		SeaChartingEventTracker tracker)
	{
		super(plugin);
		this.service = service;
		this.config = config;
		this.tracker = tracker;
		setPosition(OverlayPosition.TOP_LEFT);
		setPriority(PRIORITY_MED);
		panelComponent.setPreferredSize(new Dimension(190, 0));
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		SeaChartingEvent event = service.event();
		if (!config.bingoOverlayEnabled() || event == null) return null;
		return build(event, Instant.ofEpochMilli(service.now()), service.isActive(), service.hasAuthProblem(),
			service.hasProblem(), service.queued(), tracker.hazard()) ? super.render(graphics) : null;
	}

	private boolean build(SeaChartingEvent event, Instant now, boolean active, boolean authProblem,
		boolean problem, int queued, DrinkHazard hazard)
	{
		Instant start, end;
		try { start = Instant.parse(event.startsAt); end = Instant.parse(event.endsAt); }
		catch (DateTimeParseException | NullPointerException e) { return false; }
		if (now.isBefore(start.minus(SHOW_BEFORE)) || now.isAfter(end.plus(SHOW_AFTER))) return false;
		boolean ended = "ended".equals(event.state) || !now.isBefore(end);

		Color text = textColor();
		panelComponent.getChildren().clear();
		panelComponent.getChildren().add(TitleComponent.builder()
			.text(event.name == null || event.name.isBlank() ? "Sea Charting" : event.name).build());
		if (ended) line("Event ended", "", Color.LIGHT_GRAY);
		else if (now.isBefore(start)) line("Starts in", time(Duration.between(now, start)), text);
		else line("Time left", time(Duration.between(now, end)), text);
		if (event.clan != null) line("Clan charts", event.clan.completedCount + "/" + event.clan.requiredCount, text);
		if (hazard != null) line("Careful: this drink " + hazard.effect(), "", Color.RED);
		if (authProblem) line("NOT CONNECTED: check your Anchor code", "", Color.RED);
		else if (problem) line("REPORTS NOT SENDING", queued + " waiting", Color.RED);
		else if (active || queued > 0) line("Reports", "Connected", Color.GREEN);
		return true;
	}

	private void line(String left, String right, Color color)
	{
		panelComponent.getChildren().add(LineComponent.builder().left(left)
			.leftColor(right.isEmpty() || color == Color.RED ? color : textColor()).right(right).rightColor(color).build());
	}

	private Color textColor()
	{
		return config.bingoOverlayTextColor() == null ? Color.WHITE : config.bingoOverlayTextColor();
	}

	private static String time(Duration duration)
	{
		long seconds = Math.max(0, duration.getSeconds());
		return String.format("%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
	}
}
