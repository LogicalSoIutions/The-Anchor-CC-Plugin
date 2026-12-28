package com.theanchor.service;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.awt.Color;
import java.io.IOException;
import java.math.BigInteger;
import java.text.NumberFormat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.MessageNode;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.clan.ClanMember;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.clan.ClanTitle;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.chat.ChatMessageBuilder;
import net.runelite.client.chat.ChatMessageManager;
import net.runelite.client.chat.QueuedMessage;
import net.runelite.client.game.ChatIconManager;
import net.runelite.client.util.Text;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;

@Slf4j
@Singleton
public class ClanChatRelayService
{
	static final String CLAN_NAME = "The Anchor";
	static final String DISCORD_SENDER = "Discord";

	private static final String ANNOUNCEMENT_ID_PREFIX = "announcement:";
	private static final String ANNOUNCEMENT_LABEL = new ChatMessageBuilder()
		.append(Color.RED, "ANNOUNCEMENT:")
		.build();
	private static final long ANNOUNCEMENT_RETRY_SECONDS = 5L;
	private static final Set<WorldType> UNANNOUNCED_WORLDS = Collections.unmodifiableSet(EnumSet.of(
		WorldType.SEASONAL, WorldType.DEADMAN, WorldType.TOURNAMENT_WORLD, WorldType.BETA_WORLD,
		WorldType.NOSAVE_MODE));

	private static final int CHAT_BUILDER_SCRIPT = 84;
	private static final int CHAT_WIDGETS_PER_LINE = 4;
	private static final String DISCORD_NAME_MARKER = "<col=000000></col>";
	private static final long INITIAL_RECONNECT_MS = 1_000L;
	private static final long NORMAL_EOF_RECONNECT_MS = 250L;
	private static final long MAX_RECONNECT_MS = 30_000L;
	private static final long SEQUENCE_WINDOW_NANOS = TimeUnit.SECONDS.toNanos(10);
	private static final long COMMAND_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(4);
	private static final int MAX_SEEN_INBOUND_IDS = 500;
	private static final int MAX_SEQUENCE_ENTRIES = 200;
	private static final String CLAN_CHAT_HELP =
		"To talk in your clan's channel, start each line of chat with // or /c.";

	private static final Pattern COMBAT_TASK_PREFIX = Pattern.compile("^CA_ID:([0-9]+)\\|");
	private static final Pattern IMAGE_TAG = Pattern.compile("<img=([0-9]{1,8})>");
	private static final Pattern ANNOUNCEMENT_TAG = Pattern.compile(
		"<(?:((?:int|long)_[0-9]+)(?:=(-?[0-9]{1,19})|:spacer)"
			+ "|(str_quest_name_[0-9]+)(?:=([^<>]*))?)>");

	private static final Set<String> KNOWN_CHAT_COMMANDS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
		"!kc", "!killcount", "!lvl", "!level", "!log", "!clog", "!pb", "!price",
		"!qp", "!cmb", "!cb", "!task", "!pets", "!clues", "!ca", "!total",
		"!ehp", "!ehb", "!rank", "!wom", "!bh", "!lms", "!duels", "!gc", "!sw", "!lp"
	)));

	private final Client client;
	private final ClientThread clientThread;
	private final ChatIconManager chatIconManager;
	private final ChatMessageManager chatMessageManager;
	private final Gson gson;
	private final AnchorApiClient api;
	private final AnchorConfig config;
	private final ScheduledExecutorService executor;

	private final Object stateLock = new Object();
	private final Map<String, SequenceEntry> recentOutbound = new LinkedHashMap<>();
	private final Set<String> seenInboundIds = new LinkedHashSet<>();

	private int generation;
	private String lastEventId;
	private boolean authRejected;
	private Call activeCall;
	private ScheduledFuture<?> pendingReconnect;

	@Inject
	public ClanChatRelayService(Client client, ClientThread clientThread, ChatIconManager chatIconManager,
		ChatMessageManager chatMessageManager, Gson gson, AnchorApiClient api, AnchorConfig config,
		ScheduledExecutorService executor)
	{
		this.client = client;
		this.clientThread = clientThread;
		this.chatIconManager = chatIconManager;
		this.chatMessageManager = chatMessageManager;
		this.gson = gson;
		this.api = api;
		this.config = config;
		this.executor = executor;
	}

	/**
	 * Call before {@code ClanChatTeamTags.onChatMessage} so the original clan sender tag is intact.
	 */
	public void onChatMessage(ChatMessage event)
	{
		if (event == null || !config.clanChatRelayToDiscord()) return;

		ChatMessageType type = event.getType();
		if (type != ChatMessageType.CLAN_CHAT && type != ChatMessageType.CLAN_MESSAGE) return;

		ClanSettings clanSettings = client.getClanSettings();
		if (!isAnchorClan(clanSettings)) return;

		boolean announcement = type == ChatMessageType.CLAN_MESSAGE;
		if (!announcement)
		{
			// Reject injected Discord messages (sender == "Discord") and any non-Anchor channel.
			String sender = normalizeName(event.getSender());
			if (!CLAN_NAME.equalsIgnoreCase(sender)) return;
		}

		String rawMessage = event.getMessage() == null ? "" : event.getMessage();
		// Announcements came from the server, so relaying them would post them back to Discord.
		if (announcement && rawMessage.startsWith(ANNOUNCEMENT_LABEL)) return;
		Integer combatAchievementId = announcement ? extractCombatAchievementId(rawMessage) : null;
		String formattedMessage = formatMessage(rawMessage, announcement);
		if (formattedMessage.isEmpty()) return;

		String rawName = event.getName() == null ? "" : event.getName();
		String author = announcement ? CLAN_NAME : normalizeName(rawName);
		if (author.isEmpty()) return;

		ClanTitle title = announcement ? null : findClanTitle(clanSettings, author);
		int clanRankIconNumber = title == null ? -1 : chatIconManager.getIconNumber(title);
		String badgeSource = announcement
			? COMBAT_TASK_PREFIX.matcher(rawMessage.trim()).replaceFirst("")
			: rawName;
		List<Integer> accountBadges = extractAccountBadges(badgeSource, clanRankIconNumber);

		AnchorModels.ClanChatRelayRequest payload = new AnchorModels.ClanChatRelayRequest();
		payload.clanName = CLAN_NAME;
		payload.messageType = announcement ? "clan_message" : "clan_chat";
		payload.author = author;
		payload.clanRank = title == null ? null : title.getName();
		payload.clanRankId = title == null ? null : title.getId();
		payload.accountBadges = accountBadges;
		payload.rawMessage = rawMessage;
		payload.message = formattedMessage;
		payload.combatAchievementId = combatAchievementId;
		payload.sequence = nextSequence(payload.messageType, author, formattedMessage);
		payload.capturedAt = Instant.now().toString();
		payload.world = client.getWorld();
		payload.reporter = currentReporter();

		MessageNode node = event.getMessageNode();
		if (!announcement && node != null && isKnownChatCommand(formattedMessage))
		{
			final int nodeId = node.getId();
			final long deadline = System.nanoTime() + COMMAND_TIMEOUT_NANOS;
			final int requestGeneration;
			synchronized (stateLock) { requestGeneration = generation; }
			clientThread.invokeLater(() ->
			{
				if (!isCurrentGeneration(requestGeneration)) return true;
				String resolved = extractCommandResult(node, nodeId, formattedMessage);
				if (resolved == null && node.getId() == nodeId && System.nanoTime() - deadline < 0)
				{
					return false;
				}
				payload.commandResult = resolved;
				if (resolved != null && (formattedMessage.regionMatches(true, 0, "!log ", 0, 5)
					|| formattedMessage.regionMatches(true, 0, "!clog ", 0, 6)))
				{
					CollectionLogChatImage.Result grid = CollectionLogChatImage.capture(
						node.getRuneLiteFormatMessage(), client.getModIcons());
					if (grid != null)
					{
						payload.commandResult = grid.getSummary();
						payload.commandImage = grid.getPng();
					}
				}
				sendOutbound(payload);
				return true;
			});
			return;
		}

		sendOutbound(payload);
	}

	/**
	 * Ensures exactly one SSE stream is open while the player is in The Anchor's clan channel
	 * with Discord chat or announcements enabled, and closes it immediately if eligibility ends.
	 */
	public void onGameTick()
	{
		boolean eligible = (config.clanChatRelayFromDiscord() || config.clanAnnouncements())
			&& isAnchorClan(client.getClanSettings());
		if (!eligible)
		{
			stopStream();
			return;
		}
		ensureStreamStarted();
	}

	/**
	 * Closes the active SSE stream, discards its resume cursor, and clears outbound sequence state.
	 * Called on logout, world hop, toggle-off, auth change, or plugin shutdown.
	 */
	public void resetState()
	{
		Call callToCancel;
		ScheduledFuture<?> reconnectToCancel;
		synchronized (stateLock)
		{
			generation++;
			lastEventId = null;
			authRejected = false;
			recentOutbound.clear();
			callToCancel = activeCall;
			activeCall = null;
			reconnectToCancel = pendingReconnect;
			pendingReconnect = null;
		}
		if (callToCancel != null) callToCancel.cancel();
		if (reconnectToCancel != null) reconnectToCancel.cancel(false);
	}

	private void stopStream()
	{
		Call callToCancel;
		ScheduledFuture<?> reconnectToCancel;
		synchronized (stateLock)
		{
			if (activeCall == null && pendingReconnect == null && lastEventId == null && !authRejected)
			{
				return;
			}
			generation++;
			lastEventId = null;
			authRejected = false;
			callToCancel = activeCall;
			activeCall = null;
			reconnectToCancel = pendingReconnect;
			pendingReconnect = null;
		}
		if (callToCancel != null) callToCancel.cancel();
		if (reconnectToCancel != null) reconnectToCancel.cancel(false);
	}

	private void ensureStreamStarted()
	{
		final int streamGeneration;
		synchronized (stateLock)
		{
			if (authRejected || activeCall != null || pendingReconnect != null) return;
			streamGeneration = generation;
		}
		openStream(streamGeneration, INITIAL_RECONNECT_MS);
	}

	private void openStream(int streamGeneration, long backoffMs)
	{
		Call call;
		synchronized (stateLock)
		{
			if (streamGeneration != generation || authRejected || activeCall != null) return;
			pendingReconnect = null;
			call = api.openClanChatStream(lastEventId);
			activeCall = call;
		}

		call.enqueue(new Callback()
		{
			@Override
			public void onFailure(Call failedCall, IOException e)
			{
				clearActiveCall(failedCall);
				if (!isCurrentGeneration(streamGeneration) || failedCall.isCanceled()) return;
				log.debug("Discord clan chat stream disconnected: {}", e.getMessage());
				scheduleReconnect(streamGeneration, backoffMs, Math.min(MAX_RECONNECT_MS, backoffMs * 2));
			}

			@Override
			public void onResponse(Call responseCall, Response response)
			{
				long delayMs = backoffMs;
				long nextBackoffMs = backoffMs;
				try (Response res = response)
				{
					int code = res.code();
					if (code == 401 || code == 403)
					{
						log.warn("Discord clan chat stream rejected with HTTP {}; pausing until auth changes", code);
						synchronized (stateLock)
						{
							if (streamGeneration == generation) authRejected = true;
						}
						return;
					}
					ResponseBody body = res.body();
					if (!res.isSuccessful() || body == null)
					{
						log.debug("Discord clan chat stream failed with HTTP {}", code);
						nextBackoffMs = Math.min(MAX_RECONNECT_MS, backoffMs * 2);
					}
					else
					{
						long retryHint = readSseStream(streamGeneration, body.source());
						delayMs = retryHint > 0 ? retryHint : NORMAL_EOF_RECONNECT_MS;
						nextBackoffMs = INITIAL_RECONNECT_MS;
					}
				}
				catch (IOException e)
				{
					if (!isCurrentGeneration(streamGeneration) || responseCall.isCanceled()) return;
					log.debug("Discord clan chat stream disconnected: {}", e.getMessage());
					delayMs = backoffMs;
					nextBackoffMs = Math.min(MAX_RECONNECT_MS, backoffMs * 2);
				}
				finally
				{
					clearActiveCall(responseCall);
				}

				scheduleReconnect(streamGeneration, delayMs, nextBackoffMs);
			}
		});
	}

	private void clearActiveCall(Call call)
	{
		synchronized (stateLock)
		{
			if (activeCall == call) activeCall = null;
		}
	}

	private void scheduleReconnect(int streamGeneration, long delayMs, long nextBackoffMs)
	{
		synchronized (stateLock)
		{
			if (streamGeneration != generation || authRejected || activeCall != null || pendingReconnect != null) return;
			pendingReconnect = executor.schedule(
				() -> openStream(streamGeneration, nextBackoffMs),
				delayMs,
				TimeUnit.MILLISECONDS);
		}
	}

	/**
	 * Reads SSE frames until EOF or cancellation. Returns an optional server {@code retry:} hint in ms,
	 * or {@code -1} when none was sent.
	 */
	private long readSseStream(int streamGeneration, BufferedSource source) throws IOException
	{
		String eventType = null;
		String eventId = null;
		StringBuilder data = new StringBuilder();
		long retryHintMs = -1L;

		while (isCurrentGeneration(streamGeneration))
		{
			String line = source.readUtf8Line();
			if (line == null)
			{
				return retryHintMs;
			}

			if (line.isEmpty())
			{
				if (eventType != null || eventId != null || data.length() > 0)
				{
					dispatchSseEvent(streamGeneration, eventType, eventId, data.toString());
				}
				eventType = null;
				eventId = null;
				data.setLength(0);
				continue;
			}

			// Ignore SSE heartbeat / comment lines.
			if (line.charAt(0) == ':') continue;

			int colon = line.indexOf(':');
			String field;
			String value;
			if (colon < 0)
			{
				field = line;
				value = "";
			}
			else
			{
				field = line.substring(0, colon);
				int start = colon + 1;
				if (start < line.length() && line.charAt(start) == ' ') start++;
				value = line.substring(start);
			}

			switch (field)
			{
				case "event":
					eventType = value;
					break;
				case "id":
					if (value.indexOf('\0') < 0) eventId = value;
					break;
				case "data":
					if (data.length() > 0) data.append('\n');
					data.append(value);
					break;
				case "retry":
					long parsed = parseRetryMillis(value);
					if (parsed > 0) retryHintMs = parsed;
					break;
				default:
					break;
			}
		}
		return retryHintMs;
	}

	private void dispatchSseEvent(int streamGeneration, @Nullable String eventType, @Nullable String eventId, String data)
	{
		synchronized (stateLock)
		{
			if (streamGeneration != generation) return;
			if (eventId != null && !eventId.isEmpty())
			{
				lastEventId = eventId;
			}
		}

		if ("ready".equals(eventType)) return;

		String trimmedData = data == null ? "" : data.trim();
		if (trimmedData.isEmpty() || "null".equals(trimmedData)) return;

		AnchorModels.DiscordClanChatMessage msg;
		try
		{
			msg = gson.fromJson(trimmedData, AnchorModels.DiscordClanChatMessage.class);
		}
		catch (JsonParseException e)
		{
			log.debug("Ignoring malformed Discord clan chat SSE payload: {}", e.getMessage());
			return;
		}
		if (msg == null) return;

		synchronized (stateLock)
		{
			if (streamGeneration != generation) return;
			String id = msg.id == null ? null : msg.id.trim();
			if (id != null && !id.isEmpty() && !rememberInboundId(id)) return;
		}

		clientThread.invokeLater(() ->
		{
			if (!isCurrentGeneration(streamGeneration)) return;
			if (msg.id != null && msg.id.startsWith(ANNOUNCEMENT_ID_PREFIX))
			{
				if (config.clanAnnouncements()) injectAnnouncement(msg);
			}
			else if (config.clanChatRelayFromDiscord())
			{
				injectDiscordMessage(msg);
			}
		});
	}

	/** Reports the local player's finished sigil. Must be called on the client thread. */
	public void announceRadiantOathplate()
	{
		Player local = client.getLocalPlayer();
		if (local == null || local.getName() == null
			|| !Collections.disjoint(client.getWorldType(), UNANNOUNCED_WORLDS)) return;

		AnchorModels.AnnouncementRequest request = new AnchorModels.AnnouncementRequest();
		request.type = "radiant_oathplate";
		request.capturedAt = Instant.now().toString();
		request.world = client.getWorld();
		request.player = currentReporter();
		sendAnnouncement(request, true);
	}

	private void sendAnnouncement(AnchorModels.AnnouncementRequest request, boolean retry)
	{
		api.announceMilestone(request, result ->
		{
			if (result.isSuccessful()) return;
			if (retry && result.isRetryable())
			{
				executor.schedule(() -> sendAnnouncement(request, false), ANNOUNCEMENT_RETRY_SECONDS, TimeUnit.SECONDS);
				return;
			}
			log.warn("Could not send the {} announcement (HTTP {}): {}", request.type, result.statusCode, result.error);
		});
	}

	private void injectAnnouncement(AnchorModels.DiscordClanChatMessage msg)
	{
		String content = sanitizeChatText(msg.content);
		if (content.isEmpty()) return;

		chatMessageManager.queue(QueuedMessage.builder()
			.type(ChatMessageType.CLAN_MESSAGE)
			.sender(CLAN_NAME)
			.runeLiteFormattedMessage(ANNOUNCEMENT_LABEL + " " + Text.escapeJagex(content))
			.build());
	}

	private void injectDiscordMessage(AnchorModels.DiscordClanChatMessage msg)
	{
		String content = sanitizeChatText(msg.content);
		if (content.isEmpty()) return;

		String author = sanitizeChatText(msg.author);
		if (author.isEmpty()) author = DISCORD_SENDER;

		Color color = config.discordChatColor();
		if (color == null) color = new Color(88, 101, 242);

		String formatted = new ChatMessageBuilder()
			.append(color, Text.escapeJagex(content))
			.build();

		chatMessageManager.queue(QueuedMessage.builder()
			.type(ChatMessageType.CLAN_CHAT)
			.sender(DISCORD_SENDER)
			.name(Text.escapeJagex(author) + DISCORD_NAME_MARKER)
			.runeLiteFormattedMessage(formatted)
			.build());
	}

	public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() != CHAT_BUILDER_SCRIPT) return;
		Widget chat = client.getWidget(InterfaceID.Chatbox.SCROLLAREA);
		if (chat == null) return;

		// ChatBuilder uses four widgets per line: name, body, channel, and rank.
		Widget[] lines = chat.getChildren();
		if (lines == null) return;
		for (int index = 0; index + CHAT_WIDGETS_PER_LINE <= lines.length; index += CHAT_WIDGETS_PER_LINE)
		{
			Widget name = lines[index];
			Widget channel = lines[index + 2];
			Widget rankIcon = lines[index + 3];
			if (name != null && channel != null && rankIcon != null
				&& name.getText().contains(DISCORD_NAME_MARKER)
				&& ("[" + DISCORD_SENDER + "]").equals(Text.removeTags(channel.getText())))
			{
				rankIcon.setSpriteId(-1);
			}
		}
	}

	private void sendOutbound(AnchorModels.ClanChatRelayRequest payload)
	{
		api.relayClanChat(payload, result ->
		{
			if (!result.isSuccessful() && result.statusCode != 409)
			{
				log.debug("Clan chat relay POST failed (HTTP {}): {}", result.statusCode, result.error);
			}
		});
	}

	private boolean isCurrentGeneration(int expected)
	{
		synchronized (stateLock)
		{
			return generation == expected;
		}
	}

	private boolean rememberInboundId(String id)
	{
		if (!seenInboundIds.add(id)) return false;
		while (seenInboundIds.size() > MAX_SEEN_INBOUND_IDS)
		{
			Iterator<String> it = seenInboundIds.iterator();
			if (it.hasNext())
			{
				it.next();
				it.remove();
			}
		}
		return true;
	}

	private int nextSequence(String messageType, String author, String message)
	{
		long now = System.nanoTime();
		String key = messageType + '\u0000' + author.toLowerCase(Locale.ROOT) + '\u0000' + message;
		synchronized (stateLock)
		{
			Iterator<Map.Entry<String, SequenceEntry>> it = recentOutbound.entrySet().iterator();
			while (it.hasNext())
			{
				if (now - it.next().getValue().lastSeenNanos > SEQUENCE_WINDOW_NANOS)
				{
					it.remove();
				}
			}
			SequenceEntry existing = recentOutbound.get(key);
			if (existing != null)
			{
				existing.count++;
				existing.lastSeenNanos = now;
				return existing.count;
			}
			while (recentOutbound.size() >= MAX_SEQUENCE_ENTRIES)
			{
				Iterator<String> oldest = recentOutbound.keySet().iterator();
				if (oldest.hasNext())
				{
					oldest.next();
					oldest.remove();
				}
			}
			recentOutbound.put(key, new SequenceEntry(1, now));
			return 1;
		}
	}

	private AnchorModels.PlayerIdentity currentReporter()
	{
		AnchorModels.PlayerIdentity identity = new AnchorModels.PlayerIdentity();
		Player local = client.getLocalPlayer();
		identity.name = local == null ? "" : normalizeName(local.getName());
		identity.accountHash = Long.toString(client.getAccountHash());
		return identity;
	}

	private static boolean isAnchorClan(@Nullable ClanSettings settings)
	{
		return settings != null && CLAN_NAME.equalsIgnoreCase(normalizeName(settings.getName()));
	}

	@Nullable
	private static ClanTitle findClanTitle(ClanSettings settings, String player)
	{
		if (settings == null || player == null || player.isEmpty()) return null;
		ClanMember member = settings.findMember(player);
		return member == null ? null : settings.titleForRank(member.getRank());
	}

	static List<Integer> extractAccountBadges(String rawText, int clanRankIconNumber)
	{
		List<Integer> badges = new ArrayList<>();
		if (rawText == null || rawText.isEmpty()) return badges;
		Matcher tags = IMAGE_TAG.matcher(rawText);
		int previousEnd = 0;
		while (tags.find()
			&& Text.unescapeJagex(rawText.substring(previousEnd, tags.start())).replace('\u00a0', ' ').trim().isEmpty())
		{
			int id = Integer.parseInt(tags.group(1));
			if (id != clanRankIconNumber && !badges.contains(id))
			{
				badges.add(id);
			}
			previousEnd = tags.end();
		}
		return badges;
	}

	@Nullable
	static Integer extractCombatAchievementId(String rawMessage)
	{
		if (rawMessage == null) return null;
		Matcher matcher = COMBAT_TASK_PREFIX.matcher(rawMessage.trim());
		if (!matcher.find()) return null;
		try
		{
			return Integer.parseInt(matcher.group(1));
		}
		catch (NumberFormatException ignored)
		{
			return null;
		}
	}

	static String formatMessage(String rawMessage, boolean announcement)
	{
		if (rawMessage == null) return "";
		if (!announcement)
		{
			return Text.unescapeJagex(rawMessage).replace('\u00a0', ' ').trim();
		}

		// Expand inline OSRS clan broadcast placeholders (<int_0=123>, <str_quest_name_0=...>, etc.).
		Map<String, String> values = new HashMap<>();
		NumberFormat grouped = NumberFormat.getIntegerInstance(Locale.US);
		Matcher matcher = ANNOUNCEMENT_TAG.matcher(rawMessage);
		StringBuffer sb = new StringBuffer();
		while (matcher.find())
		{
			String numberKey = matcher.group(1);
			String key = numberKey != null ? numberKey : matcher.group(3);
			String digits = matcher.group(2);
			String value = digits != null ? grouped.format(new BigInteger(digits)) : matcher.group(4);
			String replacement;
			if (value != null)
			{
				values.put(key, value);
				replacement = "";
			}
			else
			{
				replacement = values.getOrDefault(key, "");
			}
			matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
		}
		matcher.appendTail(sb);

		String message = Text.removeTags(Text.unescapeJagex(sb.toString())).replace('\u00a0', ' ').trim();
		if (CLAN_CHAT_HELP.equals(message)) return "";
		return COMBAT_TASK_PREFIX.matcher(message).replaceFirst("").trim();
	}

	static boolean isKnownChatCommand(String message)
	{
		if (message == null || message.length() < 2 || message.charAt(0) != '!') return false;
		int space = message.indexOf(' ');
		String command = (space < 0 ? message : message.substring(0, space)).toLowerCase(Locale.ROOT);
		return KNOWN_CHAT_COMMANDS.contains(command);
	}

	@Nullable
	static String extractCommandResult(MessageNode node, int originalId, String originalMessage)
	{
		if (node.getId() != originalId) return null;
		String rendered = node.getRuneLiteFormatMessage();
		if (rendered == null) return null;
		String result = Text.removeTags(Text.unescapeJagex(rendered)).replace('\u00a0', ' ').trim();
		return result.isEmpty() || result.equals(originalMessage) ? null : result;
	}

	private static long parseRetryMillis(String value)
	{
		if (value == null || value.isEmpty()) return -1L;
		try
		{
			long parsed = Long.parseLong(value.trim());
			if (parsed <= 0) return -1L;
			return Math.max(INITIAL_RECONNECT_MS, Math.min(MAX_RECONNECT_MS, parsed));
		}
		catch (NumberFormatException ignored)
		{
			return -1L;
		}
	}

	private static String normalizeName(@Nullable String raw)
	{
		if (raw == null) return "";
		return Text.removeTags(raw).replace('\u00a0', ' ').trim();
	}

	private static String sanitizeChatText(@Nullable String raw)
	{
		if (raw == null) return "";
		return raw.replaceAll("[\\r\\n\\t]+", " ")
			.replaceAll("\\p{Cntrl}+", "")
			.replaceAll(" {2,}", " ")
			.trim();
	}

	private static final class SequenceEntry
	{
		private int count;
		private long lastSeenNanos;

		private SequenceEntry(int count, long lastSeenNanos)
		{
			this.count = count;
			this.lastSeenNanos = lastSeenNanos;
		}
	}
}
