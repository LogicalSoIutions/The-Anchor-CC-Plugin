package com.theanchor.ui;

import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels.BingoChatTeams;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ChatLineBuffer;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.MessageNode;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.util.Text;

@Singleton
public class ClanChatTeamTags
{
	private static final long REFRESH_NANOS = TimeUnit.MINUTES.toNanos(1);
	private static final String CLAN_NAME = "The Anchor";
	private final Map<MessageNode, OriginalTag> changed = new IdentityHashMap<>();
	@Inject private Client client;
	@Inject private ClientThread clientThread;
	@Inject private AnchorApiClient api;
	@Inject private AnchorConfig config;
	private BingoChatTeams roster;
	private long lastRefresh;
	private boolean refreshStarted;
	private int requestId;

	public void onGameTick()
	{
		if (!config.eventChatOverride()) return;
		if (roster != null && System.currentTimeMillis() > roster.endsAt) applyRoster(null);
		long now = System.nanoTime();
		if (refreshStarted && now - lastRefresh < REFRESH_NANOS) return;
		refreshStarted = true;
		lastRefresh = now;
		int request = ++requestId;
		api.getBingo(result -> clientThread.invokeLater(() ->
		{
			if (request != requestId || !config.eventChatOverride()) return;
			applyRoster(result.isSuccessful() && result.value != null ? result.value.chatTeams : null);
		}));
	}

	public void onChatMessage(MessageNode node)
	{
		if (config.eventChatOverride() && applyTag(node)) client.refreshChat();
	}

	public void reset()
	{
		++requestId;
		refreshStarted = false;
		applyRoster(null);
	}

	private void applyRoster(BingoChatTeams next)
	{
		if (next != null && (next.namesByRsn == null || next.namesByRsn.isEmpty()
			|| System.currentTimeMillis() > next.endsAt)) next = null;
		if (roster == next || (roster != null && next != null && roster.startsAt == next.startsAt
			&& roster.endsAt == next.endsAt && roster.namesByRsn.equals(next.namesByRsn))) return;

		boolean refresh = false;
		for (Map.Entry<MessageNode, OriginalTag> entry : changed.entrySet())
		{
			MessageNode node = entry.getKey();
			OriginalTag tag = entry.getValue();
			// RuneLite reuses nodes when the chat buffer fills up.
			if (node.getId() != tag.messageId || !Objects.equals(node.getSender(), tag.replacement)) continue;
			node.setSender(tag.sender);
			refresh = true;
		}
		changed.clear();
		roster = next;
		if (roster != null)
		{
			refresh |= applyToBuffer(ChatMessageType.CLAN_CHAT);
			refresh |= applyToBuffer(ChatMessageType.CLAN_GUEST_CHAT);
		}
		if (refresh) client.refreshChat();
	}

	private boolean applyToBuffer(ChatMessageType type)
	{
		ChatLineBuffer buffer = client.getChatLineMap().get(type.getType());
		if (buffer == null) return false;
		boolean refresh = false;
		for (MessageNode node : buffer.getLines())
		{
			if (node != null) refresh |= applyTag(node);
		}
		return refresh;
	}

	private boolean applyTag(MessageNode node)
	{
		if (roster == null || System.currentTimeMillis() > roster.endsAt
			|| node.getTimestamp() < TimeUnit.MILLISECONDS.toSeconds(roster.startsAt)) return false;
		ChatMessageType type = node.getType();
		if (type != ChatMessageType.CLAN_CHAT && type != ChatMessageType.CLAN_GUEST_CHAT) return false;
		String sender = node.getSender();
		String name = node.getName();
		if (sender == null || name == null || !CLAN_NAME.equalsIgnoreCase(Text.removeTags(sender))) return false;
		String rsn = Text.removeTags(name).toLowerCase(Locale.ROOT).replaceAll("[ _\u00a0]+", " ").trim();
		String team = roster.namesByRsn.get(rsn);
		if (team == null || team.isBlank()) return false;
		String replacement = Text.escapeJagex(team.replaceAll("\\p{Cntrl}+", " ").trim());
		if (replacement.isEmpty() || replacement.equals(sender)) return false;
		changed.put(node, new OriginalTag(node.getId(), sender, replacement));
		node.setSender(replacement);
		return true;
	}

	private static final class OriginalTag
	{
		private final int messageId;
		private final String sender;
		private final String replacement;

		private OriginalTag(int messageId, String sender, String replacement)
		{
			this.messageId = messageId;
			this.sender = sender;
			this.replacement = replacement;
		}
	}
}
