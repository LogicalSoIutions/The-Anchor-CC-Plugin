package com.theanchor.ui;

import com.theanchor.AnchorPlugin;
import com.theanchor.service.MotdService;
import com.theanchor.service.MotdService.Motd;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.client.input.MouseAdapter;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/** Clickable message-of-the-day card. Only its controls take clicks; the rest passes through to the game. */
@Singleton
public class MotdOverlay extends Overlay
{
	static final int WIDTH = 320;
	private static final int PAD = 12;
	private static final int LINE = 16;
	private static final int BUTTON_HEIGHT = 22;
	private static final int[] MUTE_DAYS = {1, 2, 3, 5};
	private static final Color CARD = new Color(15, 17, 17, 240);
	private static final Color HOVER = new Color(37, 63, 80);
	private static final DateTimeFormatter EVENT_TIME =
		DateTimeFormatter.ofPattern("EEE, MMM d, h:mm a", Locale.ENGLISH);

	private final MotdService motds;
	private final Client client;
	private volatile List<Target> targets = List.of();
	private volatile Point hover = new Point(-1, -1);
	/** The message whose mute checkbox is ticked. */
	private volatile String expandedId;
	private Target pressed;
	private Point pressPoint;

	/** A clickable area in canvas coordinates, tied to the message it was drawn for. */
	private static final class Target
	{
		final String key;
		final String motdId;
		final Rectangle area;
		final Runnable action;

		Target(String key, String motdId, Rectangle area, Runnable action)
		{
			this.key = key;
			this.motdId = motdId;
			this.area = area;
			this.action = action;
		}

		boolean same(Target other) { return other != null && key.equals(other.key) && motdId.equals(other.motdId); }
	}

	@Inject
	public MotdOverlay(AnchorPlugin plugin, MotdService motds, Client client)
	{
		super(plugin);
		this.motds = motds;
		this.client = client;
		setPosition(OverlayPosition.TOP_CENTER);
		setLayer(OverlayLayer.ABOVE_WIDGETS);
		setPriority(PRIORITY_HIGH);
		setMovable(true);
		setResizable(true);
		setMinimumSize(WIDTH * 3 / 4);
	}

	public final MouseAdapter mouse = new MouseAdapter()
	{
		@Override public MouseEvent mouseMoved(MouseEvent event) { hover = event.getPoint(); return event; }
		@Override public MouseEvent mouseExited(MouseEvent event) { hover = new Point(-1, -1); return event; }

		@Override public MouseEvent mousePressed(MouseEvent event)
		{
			pressed = null;
			// Alt is RuneLite's overlay-moving key.
			if (event.isConsumed() || event.getButton() != MouseEvent.BUTTON1 || event.isAltDown()) return event;
			pressed = targetAt(event.getPoint());
			if (pressed != null)
			{
				pressPoint = event.getPoint();
				event.consume();
			}
			return event;
		}

		@Override public MouseEvent mouseDragged(MouseEvent event)
		{
			hover = event.getPoint();
			if (pressed != null) event.consume();
			return event;
		}

		@Override public MouseEvent mouseReleased(MouseEvent event)
		{
			if (pressed == null || event.getButton() != MouseEvent.BUTTON1) return event;
			Target start = pressed;
			pressed = null;
			event.consume();
			if (!event.isAltDown() && pressPoint.distance(event.getPoint()) <= 4
				&& start.same(targetAt(event.getPoint())))
			{
				start.action.run();
				// Un-muting should bring back the closed card, not the open mute choices.
				if (!"mute".equals(start.key)) expandedId = null;
			}
			return event;
		}

		@Override public MouseEvent mouseClicked(MouseEvent event)
		{
			if (!event.isAltDown() && event.getButton() == MouseEvent.BUTTON1 && targetAt(event.getPoint()) != null)
				event.consume();
			return event;
		}
	};

	private Target targetAt(Point point)
	{
		// The last drawn targets can outlive the card, for example on the login screen.
		Motd motd = motds.visible();
		if (motd == null) return null;
		for (Target target : targets)
			if (target.motdId.equals(motd.id) && target.area.contains(point)) return target;
		return null;
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		Motd motd = motds.visible();
		if (motd == null)
		{
			targets = List.of();
			return null;
		}
		Dimension preferred = getPreferredSize();
		double scale = preferred == null ? 1 : Math.max(0.75, Math.min(2, preferred.width / (double) WIDTH));
		boolean expanded = motd.id.equals(expandedId);
		boolean eventDayOption = motds.canMuteUntilEventDay(motd);
		Font small = FontManager.getRunescapeSmallFont();
		Font regular = FontManager.getRunescapeFont();
		Font bold = FontManager.getRunescapeBoldFont();
		int textWidth = WIDTH - PAD * 2;
		List<String> title = motd.title.isEmpty() ? List.of()
			: wrap(graphics.getFontMetrics(bold), motd.title, textWidth);
		List<String> body = wrap(graphics.getFontMetrics(regular), motd.message, textWidth);

		int titleY = 50;
		int bodyY = titleY + title.size() * LINE + (title.isEmpty() ? 0 : 4);
		int eventY = bodyY + body.size() * LINE + 4;
		int dividerY = (motd.eventStartsAt == null ? eventY - LINE - 4 : eventY) + 6;
		int muteY = dividerY + 6;
		int buttonsY = muteY + 22;
		int height = expanded ? buttonsY + BUTTON_HEIGHT + (eventDayOption ? BUTTON_HEIGHT + 6 : 0) + PAD : muteY + 22;

		List<Target> drawn = new ArrayList<>();
		Graphics2D g = (Graphics2D) graphics.create();
		try
		{
			g.scale(scale, scale);
			g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
			// RuneScape fonts are pixel fonts: crisp at 100%, smoothed only when resized.
			g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, scale == 1
				? RenderingHints.VALUE_TEXT_ANTIALIAS_OFF : RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			g.setColor(CARD);
			g.fillRoundRect(0, 0, WIDTH - 1, height - 1, 8, 8);
			g.setColor(AnchorTheme.BORDER);
			g.drawRoundRect(0, 0, WIDTH - 1, height - 1, 8, 8);
			g.setColor(AnchorTheme.GOLD);
			g.fillRect(8, 0, WIDTH - 16, 2);

			drawAnchor(g, PAD, 9);
			g.setFont(small);
			g.drawString("THE ANCHOR  -  MESSAGE OF THE DAY", PAD + 22, 22);

			Target close = target("close", motd, WIDTH - 28, 7, 20, 20, scale, () -> motds.close(motd.id));
			drawn.add(close);
			boolean closeHover = close.area.contains(hover);
			if (closeHover)
			{
				g.setColor(HOVER);
				g.fillRoundRect(WIDTH - 28, 7, 20, 20, 4, 4);
			}
			g.setColor(closeHover ? Color.WHITE : AnchorTheme.MUTED);
			g.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
			g.drawLine(WIDTH - 22, 13, WIDTH - 14, 21);
			g.drawLine(WIDTH - 14, 13, WIDTH - 22, 21);
			g.setStroke(new BasicStroke(1));

			g.setColor(AnchorTheme.BORDER);
			g.drawLine(PAD, 32, WIDTH - PAD, 32);
			g.setFont(bold);
			g.setColor(Color.WHITE);
			drawLines(g, title, titleY);
			g.setFont(regular);
			g.setColor(AnchorTheme.TEXT);
			drawLines(g, body, bodyY);
			if (motd.eventStartsAt != null)
			{
				g.setColor(AnchorTheme.BLUE);
				g.drawString(eventLine(motd), PAD, eventY);
			}
			g.setColor(AnchorTheme.BORDER);
			g.drawLine(PAD, dividerY, WIDTH - PAD, dividerY);

			Target toggle = target("mute", motd, PAD, muteY, 170, 18, scale,
				() -> expandedId = motd.id.equals(expandedId) ? null : motd.id);
			drawn.add(toggle);
			boolean toggleHover = toggle.area.contains(hover);
			g.setColor(AnchorTheme.SURFACE);
			g.fillRect(PAD, muteY + 3, 12, 12);
			g.setColor(expanded || toggleHover ? AnchorTheme.GOLD : AnchorTheme.MUTED);
			g.drawRect(PAD, muteY + 3, 12, 12);
			if (expanded)
			{
				g.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
				g.drawLine(PAD + 3, muteY + 9, PAD + 5, muteY + 12);
				g.drawLine(PAD + 5, muteY + 12, PAD + 10, muteY + 6);
				g.setStroke(new BasicStroke(1));
			}
			g.setFont(regular);
			g.setColor(toggleHover ? Color.WHITE : AnchorTheme.TEXT);
			g.drawString("Mute this alert for...", PAD + 20, muteY + 15);

			if (expanded)
			{
				int gap = 6;
				for (int i = 0; i < MUTE_DAYS.length; i++)
				{
					int days = MUTE_DAYS[i];
					int left = i * (textWidth + gap) / MUTE_DAYS.length;
					int right = (i + 1) * (textWidth + gap) / MUTE_DAYS.length - gap;
					drawn.add(button(g, "days" + days, motd, days == 1 ? "1 day" : days + " days",
						PAD + left, buttonsY, right - left, scale, () -> motds.muteForDays(motd.id, days)));
				}
				if (eventDayOption)
					drawn.add(button(g, "eventDay", motd, "Until day of event", PAD, buttonsY + BUTTON_HEIGHT + gap,
						textWidth, scale, () -> motds.muteUntilEventDay(motd)));
			}
		}
		finally { g.dispose(); }
		// An open right-click menu is drawn over the card and must receive its own clicks.
		targets = client.isMenuOpen() ? List.of() : List.copyOf(drawn);
		return new Dimension((int) Math.ceil(WIDTH * scale), (int) Math.ceil(height * scale));
	}

	private Target button(Graphics2D g, String key, Motd motd, String label, int x, int y, int width,
		double scale, Runnable action)
	{
		Target target = target(key, motd, x, y, width, BUTTON_HEIGHT, scale, action);
		boolean hovered = target.area.contains(hover);
		g.setColor(hovered ? HOVER : AnchorTheme.SURFACE);
		g.fillRoundRect(x, y, width, BUTTON_HEIGHT, 6, 6);
		g.setColor(hovered ? AnchorTheme.GOLD : AnchorTheme.BORDER);
		g.drawRoundRect(x, y, width, BUTTON_HEIGHT, 6, 6);
		g.setColor(hovered ? Color.WHITE : AnchorTheme.TEXT);
		g.drawString(label, x + (width - g.getFontMetrics().stringWidth(label)) / 2, y + 16);
		return target;
	}

	private Target target(String key, Motd motd, int x, int y, int width, int height, double scale, Runnable action)
	{
		Rectangle bounds = getBounds();
		return new Target(key, motd.id, new Rectangle(bounds.x + (int) Math.round(x * scale),
			bounds.y + (int) Math.round(y * scale), (int) Math.round(width * scale),
			(int) Math.round(height * scale)), action);
	}

	private String eventLine(Motd motd)
	{
		String when = EVENT_TIME.format(motd.eventStartsAt.atZone(motds.clock().getZone()));
		long days = ChronoUnit.DAYS.between(motds.today(), motds.eventDay(motd));
		String relative = days < 0 ? "" : days == 0 ? " (today)" : days == 1 ? " (tomorrow)" : " (in " + days + " days)";
		return "Event: " + when + relative;
	}

	private static void drawLines(Graphics2D g, List<String> lines, int y)
	{
		for (int i = 0; i < lines.size(); i++) g.drawString(lines.get(i), PAD, y + i * LINE);
	}

	/** 16x16 anchor in the same gold as the side panel. */
	private static void drawAnchor(Graphics2D g, int x, int y)
	{
		g.setStroke(new BasicStroke(1.8f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
		g.drawOval(x + 6, y, 4, 4);
		g.drawLine(x + 8, y + 4, x + 8, y + 15);
		g.drawLine(x + 5, y + 7, x + 11, y + 7);
		g.drawArc(x + 2, y + 4, 12, 11, 180, 180);
		g.drawLine(x + 2, y + 9, x + 1, y + 11);
		g.drawLine(x + 14, y + 9, x + 15, y + 11);
		g.setStroke(new BasicStroke(1));
	}

	/** Wraps on spaces, keeps the author's line breaks, and splits words wider than the card. */
	static List<String> wrap(FontMetrics metrics, String text, int width)
	{
		List<String> lines = new ArrayList<>();
		for (String paragraph : text.split("\n", -1))
		{
			String line = "";
			for (String word : paragraph.trim().split(" +"))
			{
				String joined = line.isEmpty() ? word : line + " " + word;
				if (metrics.stringWidth(joined) <= width) { line = joined; continue; }
				if (!line.isEmpty()) lines.add(line);
				while (word.length() > 1 && metrics.stringWidth(word) > width)
				{
					int end = word.length() - 1;
					while (end > 1 && metrics.stringWidth(word.substring(0, end)) > width) end--;
					lines.add(word.substring(0, end));
					word = word.substring(end);
				}
				line = word;
			}
			lines.add(line);
		}
		return lines;
	}
}
