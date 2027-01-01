package com.theanchor.ui;

import com.google.gson.Gson;
import com.theanchor.AnchorConfig;
import com.theanchor.AnchorPlugin;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.MotdService;
import java.awt.Canvas;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import net.runelite.api.Client;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.ui.FontManager;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Drives the real service and overlay together; only the API and RuneLite are faked. */
public class MotdOverlayTest
{
	private static final Instant NOW = Instant.parse("2026-12-31T20:00:00Z");
	private final Map<String, String> saved = new HashMap<>();
	private final Canvas canvas = new Canvas();
	private final Client client = mock(Client.class);
	private final AnchorApiClient api = mock(AnchorApiClient.class);
	private Instant now = NOW;
	private boolean enabled = true;
	private String json;
	private int status = 200;
	private MotdService service;
	private MotdOverlay overlay;

	@Before public void setup()
	{
		ConfigManager configs = mock(ConfigManager.class);
		when(configs.getConfiguration(anyString(), anyString())).thenAnswer(i -> saved.get(i.<String>getArgument(1)));
		doAnswer(i -> saved.put(i.getArgument(1), i.getArgument(2)))
			.when(configs).setConfiguration(anyString(), anyString(), anyString());
		doAnswer(i -> saved.remove(i.<String>getArgument(1))).when(configs).unsetConfiguration(anyString(), anyString());
		doAnswer(i ->
		{
			AnchorApiClient.ResultCallback<AnchorModels.MotdResponse> callback = i.getArgument(0);
			callback.complete(status == 200
				? AnchorApiClient.ApiResult.ok(200, new Gson().fromJson(json, AnchorModels.MotdResponse.class))
				: AnchorApiClient.ApiResult.error(status, "down"));
			return null;
		}).when(api).getMotd(any());
		Clock clock = new Clock()
		{
			@Override public ZoneId getZone() { return ZoneId.of("America/Los_Angeles"); }
			@Override public Clock withZone(ZoneId zone) { return this; }
			@Override public Instant instant() { return now; }
		};
		service = new MotdService(api, new AnchorConfig() {
			@Override public boolean motdEnabled() { return enabled; }
		}, configs, clock);
		overlay = new MotdOverlay(mock(AnchorPlugin.class), service, client);
		overlay.getBounds().setLocation(100, 50);
		json = response("m1", "\"2027-01-10T03:00:00Z\"");
		service.onGameTick();
	}

	private static String response(String id, String event)
	{
		return "{\"schemaVersion\":1,\"serverTime\":\"2026-12-31T20:00:00Z\",\"motd\":{\"id\":\"" + id
			+ "\",\"title\":\"Snakes and Ladders signups are open!\",\"message\":\"Check #event-news in Discord.\","
			+ "\"startsAt\":\"2026-12-30T00:00:00Z\",\"endsAt\":\"2027-01-20T00:00:00Z\",\"eventStartsAt\":" + event + "}}";
	}

	private Dimension render()
	{
		Graphics2D g = new BufferedImage(800, 600, BufferedImage.TYPE_INT_ARGB).createGraphics();
		try { return overlay.render(g); }
		finally { g.dispose(); }
	}

	private MouseEvent event(int kind, int x, int y, int modifiers)
	{
		return new MouseEvent(canvas, kind, 0, modifiers, x, y, 1, false, MouseEvent.BUTTON1);
	}

	/** Clicks a point relative to the card and reports whether the card took the click. */
	private boolean click(int x, int y)
	{
		MouseEvent press = event(MouseEvent.MOUSE_PRESSED, 100 + x, 50 + y, 0);
		overlay.mouse.mousePressed(press);
		overlay.mouse.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 100 + x, 50 + y, 0));
		return press.isConsumed();
	}

	private void poll(Duration later)
	{
		now = now.plus(later);
		service.onGameTick();
	}

	/** Opens the mute choices. The row sits just above the bottom edge of the closed card. */
	private int expand()
	{
		assertTrue(click(20, render().height - 12));
		return render().height;
	}

	@Test public void closeLastsUntilLogout()
	{
		render();
		assertTrue(click(302, 17));
		assertNull(render());
		poll(Duration.ofMinutes(6));
		assertNull(render());
		service.onLogout();
		service.onGameTick();
		assertNotNull(render());
	}

	@Test public void dayMuteExpiresAndDoesNotCoverANewMessage()
	{
		int height = expand();
		assertTrue(click(20, height - 50));
		assertNull(render());
		now = NOW.plus(Duration.ofHours(23));
		assertNull(render());
		now = NOW.plus(Duration.ofHours(25));
		assertNotNull(render());

		now = NOW;
		assertNull(render());
		json = response("m2", "null");
		poll(Duration.ofMinutes(6));
		assertNotNull(render());
	}

	@Test public void settingsCardUndoesAMuteOrClose() throws Exception
	{
		MotdSettingsCard card = new MotdSettingsCard(service);
		int closedHeight = render().height;
		assertFalse("nothing to undo", card.undo.isVisible());
		assertEquals("Nothing is muted", card.state.getText());

		assertTrue(click(20, expand() - 50));
		flushSwing();
		assertEquals("Muted until Fri, Jan 1, 12:00 PM", card.state.getText());
		card.undo.doClick();
		flushSwing();
		assertFalse(card.undo.isVisible());
		assertEquals("returns with the mute choices closed", closedHeight, render().height);

		assertTrue(click(302, 17));
		flushSwing();
		assertEquals("Closed until you log out", card.state.getText());
		card.undo.doClick();
		assertNotNull(render());

		assertTrue(click(302, 17));
		service.onLogout();
		flushSwing();
		assertFalse("logged out", card.undo.isVisible());
	}

	private static void flushSwing() throws Exception { javax.swing.SwingUtilities.invokeAndWait(() -> { }); }

	@Test public void eventDayMuteEndsAtLocalMidnight()
	{
		// 03:00 UTC on the 10th is the evening of the 9th in Los Angeles.
		int height = expand();
		assertTrue(click(160, height - 20));
		now = Instant.parse("2027-01-09T07:59:00Z");
		assertNull(render());
		now = Instant.parse("2027-01-09T08:01:00Z");
		assertNotNull(render());
		assertFalse(service.canMuteUntilEventDay(service.visible()));
	}

	@Test public void eventDayIsNotOfferedWithoutAnEvent()
	{
		int withEvent = expand();
		json = response("m2", "null");
		poll(Duration.ofMinutes(6));
		assertTrue(expand() < withEvent);
		assertFalse(service.canMuteUntilEventDay(service.visible()));
	}

	@Test public void onlyControlsTakeClicks()
	{
		render();
		assertFalse("card body", click(160, 60));
		MouseEvent alt = event(MouseEvent.MOUSE_PRESSED, 402, 67, InputEvent.ALT_DOWN_MASK);
		overlay.mouse.mousePressed(alt);
		assertFalse("alt moves the overlay", alt.isConsumed());
		when(client.isMenuOpen()).thenReturn(true);
		render();
		assertFalse("open menu", click(302, 17));
		when(client.isMenuOpen()).thenReturn(false);
		render();
		service.onLogout();
		assertFalse("login screen", click(302, 17));
	}

	@Test public void draggingOffAControlDoesNothing()
	{
		render();
		overlay.mouse.mousePressed(event(MouseEvent.MOUSE_PRESSED, 402, 67, 0));
		overlay.mouse.mouseReleased(event(MouseEvent.MOUSE_RELEASED, 200, 67, 0));
		assertNotNull(render());
	}

	@Test public void resizingScalesTheClickAreas()
	{
		overlay.setPreferredSize(new Dimension(640, 100));
		assertEquals(640, render().width);
		assertTrue(click(604, 34));
		assertNull(render());
	}

	@Test public void failedPollKeepsTheMessageUntilItEnds()
	{
		status = 503;
		poll(Duration.ofMinutes(6));
		assertNotNull(render());
		now = Instant.parse("2027-01-20T00:00:00Z");
		assertNull(render());
	}

	@Test public void hiddenWhenRemovedDisabledInvalidOrCapturing()
	{
		service.beginCapture();
		assertNull(render());
		service.endCapture();
		assertNotNull(render());
		enabled = false;
		assertNull(render());
		enabled = true;
		json = response("", "null");
		poll(Duration.ofMinutes(6));
		assertNull(render());
		json = response("m3", "\"soon\"");
		poll(Duration.ofMinutes(6));
		assertNull(render());
		json = "{\"schemaVersion\":1,\"motd\":null}";
		poll(Duration.ofMinutes(6));
		assertNull(render());
	}

	@Test public void pollsEveryFiveMinutesAndNotWhenDisabled()
	{
		poll(Duration.ofMinutes(1));
		verify(api, times(1)).getMotd(any());
		poll(Duration.ofMinutes(4));
		verify(api, times(2)).getMotd(any());
		enabled = false;
		poll(Duration.ofMinutes(10));
		verify(api, times(2)).getMotd(any());
	}

	@Test public void wrappingKeepsLineBreaksAndSplitsLongWords()
	{
		Graphics2D g = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).createGraphics();
		FontMetrics metrics = g.getFontMetrics(FontManager.getRunescapeFont());
		String word = "W".repeat(100);
		java.util.List<String> lines = MotdOverlay.wrap(metrics, "one\n\ntwo " + word, 296);
		assertEquals("one", lines.get(0));
		assertEquals("", lines.get(1));
		assertEquals("two", lines.get(2));
		assertEquals(word, String.join("", lines.subList(3, lines.size())));
		for (String line : lines) assertTrue(metrics.stringWidth(line) <= 296);
		g.dispose();
	}
}
