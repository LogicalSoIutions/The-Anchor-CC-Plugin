package com.theanchor.npcoverride;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ThreadLocalRandom;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.NPC;
import net.runelite.api.Perspective;
import net.runelite.api.Point;
import net.runelite.api.Tile;
import net.runelite.api.TileObject;
import net.runelite.api.WorldView;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.util.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class NpcOverrideOverlay extends Overlay
{
	private static final Logger log = LoggerFactory.getLogger(NpcOverrideOverlay.class);
	private final Set<String> loggedMatches = new HashSet<>();
	private final Client client;
	private final NpcOverrideService service;
	private final Map<Long, List<Callout>> npcs = new HashMap<>();
	private final Map<Long, List<Callout>> objects = new HashMap<>();
	private final List<TileObject> visibleObjects = new ArrayList<>();
	private final Map<NPC, SpeechSchedule> speechSchedules = new IdentityHashMap<>();
	private WorldView speechView;
	private int speechTick = -1;
	private String lobbySpeaker;
	private int lobbyEndsAt;
	private int lobbyNextAt = -1;
	private NpcOverrideConfig indexed;
	private WorldView scannedView;
	private int scannedTick = -1;

	@Inject public NpcOverrideOverlay(Client client, NpcOverrideService service)
	{
		this.client = client;
		this.service = service;
		setPosition(OverlayPosition.DYNAMIC);
		setLayer(OverlayLayer.UNDER_WIDGETS);
	}

	@Override public Dimension render(Graphics2D graphics)
	{
		NpcOverrideConfig config = service.snapshot();
		if (indexed != config) index(config);
		if ((npcs.isEmpty() && objects.isEmpty()) || client.getGameState() != GameState.LOGGED_IN || client.getLocalPlayer() == null)
			return null;
		WorldView view = client.getLocalPlayer().getWorldView();
		if (view == null || view.isInstance() || !view.isTopLevel()) return null;
		Graphics2D textGraphics = (Graphics2D) graphics.create();
		try
		{
			textGraphics.setFont(FontManager.getRunescapeBoldFont());
			textGraphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_OFF);
			textGraphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_OFF);
			renderCallouts(textGraphics, view);
		}
		finally
		{
			textGraphics.dispose();
		}
		return null;
	}

	private void renderCallouts(Graphics2D graphics, WorldView view)
	{
		Rectangle viewport = new Rectangle(client.getViewportXOffset(), client.getViewportYOffset(),
			client.getViewportWidth(), client.getViewportHeight());
		graphics.clip(viewport);

		int tick = client.getTickCount();
		if (speechView != view || tick < speechTick)
		{
			speechSchedules.clear();
			resetLobbySpeech();
			speechView = view;
		}
		if (speechTick != tick)
		{
			speechSchedules.values().removeIf(schedule -> tick - schedule.lastSeen > 20);
			speechTick = tick;
		}

		List<Rectangle> speechBounds = new ArrayList<>();
		FontMetrics metrics = graphics.getFontMetrics();
		for (NPC npc : view.npcs())
		{
			String speech = npc.getOverheadText();
			if (speech == null || speech.isEmpty()) continue;
			Point point = npc.getCanvasTextLocation(graphics, "", npc.getLogicalHeight() + 15);
			if (point == null) continue;
			Rectangle bounds = textBounds(metrics, Text.removeTags(speech), point.getX(), point.getY());
			bounds.grow(6, metrics.getHeight());
			speechBounds.add(bounds);
		}

		NavigableMap<String, LobbySpeech> lobby = new TreeMap<>();
		for (NPC npc : view.npcs())
		{
			List<Callout> callouts = npcs.get(locationKey(npc.getWorldLocation().getRegionID(), npc.getId()));
			if (callouts == null || npc.isDead()) continue;
			Point point = npc.getCanvasTextLocation(graphics, "", npc.getLogicalHeight() + 55);
			if (point == null || !viewport.contains(point.getX(), point.getY())) continue;
			List<Callout> independent = new ArrayList<>();
			for (Callout callout : callouts)
			{
				if (callout.raidLobby)
					lobby.putIfAbsent(callout.activityKey + "/" + callout.target.key, new LobbySpeech(npc, point, callout));
				else independent.add(callout);
			}
			if (independent.isEmpty()) continue;
			SpeechSchedule schedule = speechSchedules.computeIfAbsent(npc, unused -> new SpeechSchedule(tick));
			if (schedule.isSpeaking(tick))
				draw(graphics, point, independent, npc.getId(), npc.getName(), speechBounds);
		}
		drawLobbySpeech(graphics, lobby, tick, speechBounds);
		if (objects.isEmpty()) return;
		if (scannedView != view || scannedTick != client.getTickCount()) scanObjects(view);
		for (TileObject object : visibleObjects)
			draw(graphics, Perspective.localToCanvas(client, object.getLocalLocation(), view.getPlane(), 170),
				objects.get(locationKey(object.getWorldLocation().getRegionID(), object.getId())), object.getId(), null, speechBounds);
	}

	private void drawLobbySpeech(Graphics2D graphics, NavigableMap<String, LobbySpeech> lobby,
		int tick, List<Rectangle> speechBounds)
	{
		if (lobby.isEmpty())
		{
			resetLobbySpeech();
			return;
		}
		int pauseTicks = Math.min(10, 5 + lobby.size() / 2);
		if (lobbyNextAt < 0) lobbyNextAt = tick + pauseTicks;
		if (tick >= lobbyNextAt)
		{
			NavigableMap<String, LobbySpeech> nextSpeakers = lobbySpeaker == null
				? lobby : lobby.tailMap(lobbySpeaker, false);
			String next = quietSpeaker(nextSpeakers);
			if (next == null) next = quietSpeaker(lobby);
			if (next == null) return;

			lobbySpeaker = next;
			lobbyEndsAt = tick + speechTicks(lobby.get(next).callout.lines, lobby.size());
			lobbyNextAt = lobbyEndsAt + pauseTicks;
		}

		if (lobbySpeaker == null || tick >= lobbyEndsAt) return;
		LobbySpeech speaker = lobby.get(lobbySpeaker);
		if (speaker == null)
		{
			lobbyEndsAt = tick;
			lobbyNextAt = tick + pauseTicks;
			return;
		}
		draw(graphics, speaker.point, List.of(speaker.callout),
			speaker.npc.getId(), speaker.npc.getName(), speechBounds);
	}

	private static int speechTicks(List<String> lines, int speakers)
	{
		int words = 0;
		for (String line : lines) words += line.strip().split("\\s+").length;
		int crowdAllowance = Math.min(6, speakers - 1);
		return Math.max(10, Math.min(26, 4 + (words * 5 + 3) / 4 + crowdAllowance));
	}

	private static String quietSpeaker(Map<String, LobbySpeech> speakers)
	{
		for (Map.Entry<String, LobbySpeech> entry : speakers.entrySet())
		{
			String speech = entry.getValue().npc.getOverheadText();
			if (speech == null || speech.isEmpty()) return entry.getKey();
		}
		return null;
	}

	private void resetLobbySpeech()
	{
		lobbySpeaker = null;
		lobbyEndsAt = 0;
		lobbyNextAt = -1;
	}

	private void logMatch(Callout callout, int gameId, String entityName)
	{
		if (!log.isDebugEnabled()) return;
		NpcOverrideConfig.Target target = callout.target;
		String match = callout.activityKey + "/" + target.key + "/" + gameId;
		if (loggedMatches.add(match))
			log.debug("NPC Override rendered {} {} (ID {}) from API target {}/{} ({})",
				target.type, entityName, gameId, callout.activityKey, target.key, target.name);
	}

	private static Rectangle textBounds(FontMetrics metrics, String text, int centerX, int baseline)
	{
		int width = metrics.stringWidth(text);
		return new Rectangle(centerX - width / 2, baseline - metrics.getAscent(), width + 1, metrics.getHeight());
	}

	// A game ID can have different speakers in different regions.
	private static long locationKey(int regionId, int gameId)
	{
		return ((long) regionId << 32) | Integer.toUnsignedLong(gameId);
	}

	private void index(NpcOverrideConfig config)
	{
		indexed = config;
		loggedMatches.clear();
		npcs.clear();
		objects.clear();
		visibleObjects.clear();
		scannedView = null;
		if (config == null)
		{
			speechSchedules.clear();
			resetLobbySpeech();
			return;
		}
		for (NpcOverrideConfig.Activity activity : config.activities)
		{
			if (!activity.enabled || activity.targets == null) continue;
			if (activity.regionId <= 0 || activity.regionId > 65535) continue;
			for (NpcOverrideConfig.Target target : activity.targets)
			{
				if (!target.enabled || !"overhead".equals(target.trigger) || target.gameIds == null) continue;
				Map<Long, List<Callout>> index = "npc".equals(target.type) ? npcs : "object".equals(target.type) ? objects : null;
				if (index == null) continue;
				if (target.lines == null) continue;
				String template = target.lines.get("death");
				if (template == null || template.isBlank()) continue;
				for (Integer id : target.gameIds)
				{
					if (id == null || id <= 0) continue;
					RaidEncounter encounter = index == npcs ? RaidEncounter.forNpc(activity.key, id) : null;
					String encounterKey = target.encounterKey;
					if (encounterKey == null && encounter != null) encounterKey = encounter.key;
					List<NpcOverrideConfig.Standing> standings = encounterKey == null ? activity.standings
						: activity.encounterStandings == null ? null : activity.encounterStandings.get(encounterKey);
					if (standings == null) continue;

					List<String> lines = new ArrayList<>();
					for (NpcOverrideConfig.Standing standing : standings)
					{
						if (!"death".equals(standing.kind) || standing.rank != 1
							|| standing.names == null || standing.names.isEmpty()) continue;
						lines.add(config.render(activity, standing, template));
					}
					if (!lines.isEmpty())
					{
						boolean raidLobby = encounter == null
							&& ("tob".equals(activity.key) || "archive".equals(activity.key));
						index.computeIfAbsent(locationKey(activity.regionId, id), unused -> new ArrayList<>())
							.add(new Callout(activity.key, target, lines, raidLobby));
					}
				}
			}
		}
	}

	private void scanObjects(WorldView view)
	{
		scannedView = view;
		scannedTick = client.getTickCount();
		visibleObjects.clear();
		Tile[][] tiles = view.getScene().getTiles()[view.getPlane()];
		for (Tile[] column : tiles)
		{
			for (Tile tile : column)
			{
				if (tile == null) continue;
				remember(tile.getGroundObject());
				remember(tile.getDecorativeObject());
				remember(tile.getWallObject());
				for (TileObject object : tile.getGameObjects())
					if (object != null && !visibleObjects.contains(object)) remember(object);
			}
		}
	}

	private void remember(TileObject object)
	{
		if (object != null && objects.containsKey(locationKey(object.getWorldLocation().getRegionID(), object.getId())))
		{
			visibleObjects.add(object);
		}
	}

	private void draw(Graphics2D graphics, Point point, List<Callout> callouts,
		int gameId, String entityName, List<Rectangle> speechBounds)
	{
		if (point == null) return;
		FontMetrics metrics = graphics.getFontMetrics();
		List<String> lines = new ArrayList<>();
		for (Callout callout : callouts)
		{
			logMatch(callout, gameId, entityName == null ? callout.target.name : entityName);
			lines.addAll(callout.lines);
		}
		if (lines.isEmpty()) return;

		int width = lines.stream().mapToInt(metrics::stringWidth).max().orElse(0) + 1;
		int height = lines.size() * metrics.getHeight();
		Rectangle viewport = graphics.getClipBounds();
		int left = point.getX() - width / 2;
		if (width <= viewport.width)
			left = Math.max(viewport.x, Math.min(left, viewport.x + viewport.width - width));
		Rectangle block = new Rectangle(left, point.getY() - height + metrics.getDescent(), width, height);
		for (int i = 0; i < speechBounds.size(); i++)
		{
			Rectangle speech = speechBounds.get(i);
			if (!block.intersects(speech)) continue;
			block.y = speech.y - height - 3;
			i = -1; // A higher native line may now occupy the new position.
		}

		int y = block.y + metrics.getAscent();
		for (String line : lines)
		{
			int x = block.x + (width - metrics.stringWidth(line)) / 2;
			graphics.setColor(Color.BLACK);
			graphics.drawString(line, x + 1, y + 1);
			graphics.setColor(Color.YELLOW);
			graphics.drawString(line, x, y);
			y += metrics.getHeight();
		}
	}

	private static final class LobbySpeech
	{
		private final NPC npc;
		private final Point point;
		private final Callout callout;

		private LobbySpeech(NPC npc, Point point, Callout callout)
		{
			this.npc = npc;
			this.point = point;
			this.callout = callout;
		}
	}

	private static final class SpeechSchedule
	{
		private static final int SPEECH_TICKS = 10;
		private int startsAt;
		private int lastSeen;

		private SpeechSchedule(int tick)
		{
			startsAt = tick + ThreadLocalRandom.current().nextInt(1, 11);
		}

		private boolean isSpeaking(int tick)
		{
			lastSeen = tick;
			if (tick >= startsAt + SPEECH_TICKS)
				startsAt = tick + ThreadLocalRandom.current().nextInt(5, 16);
			return tick >= startsAt;
		}
	}

	private static final class Callout
	{
		private final String activityKey;
		private final NpcOverrideConfig.Target target;
		private final List<String> lines;
		private final boolean raidLobby;

		private Callout(String activityKey, NpcOverrideConfig.Target target, List<String> lines, boolean raidLobby)
		{
			this.activityKey = activityKey;
			this.target = target;
			this.lines = lines;
			this.raidLobby = raidLobby;
		}
	}
}
