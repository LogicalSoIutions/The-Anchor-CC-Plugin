/*
 * Portions adapted from the Llama Club and Terpinheimer collection-log notifiers.
 * See LICENSES/llama-LICENSE.txt and LICENSES/terpinheimer-LICENSE.txt.
 */
package com.theanchor.events;

import com.theanchor.evidence.EventDeduplicator;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.PartyTracker;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.ScriptID;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.api.gameval.VarClientID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.util.Text;

@Singleton
public class CollectionLogEventListener
{
	private static final Pattern PATTERN = Pattern.compile("New item added to your collection log: (.+)", Pattern.CASE_INSENSITIVE);
	@Inject private RewardObservations rewards;
	@Inject private Client client;
	@Inject private CollectionItemResolver itemResolver;
	@Inject private PartyTracker parties;
	private final AtomicBoolean popupStarted = new AtomicBoolean();
	/** Chat and popup notifications for one unlock can be separated by several seconds. */
	private final EventDeduplicator notificationDeduplicator = new EventDeduplicator(30_000L);

	@Subscribe public void onChatMessage(ChatMessage event)
	{
		if (event.getType() != ChatMessageType.GAMEMESSAGE && event.getType() != ChatMessageType.SPAM) return;
		Matcher matcher = PATTERN.matcher(Text.removeTags(event.getMessage())); if (!matcher.find()) return;
		capture(normalizeItemName(matcher.group(1)), "chat");
	}

	@Subscribe public void onScriptPostFired(ScriptPostFired event)
	{
		if (event.getScriptId() == ScriptID.NOTIFICATION_START) { popupStarted.set(true); return; }
		if (event.getScriptId() != ScriptID.NOTIFICATION_DELAY || !popupStarted.getAndSet(false)) return;
		String title = client.getVarcStrValue(VarClientID.NOTIFICATION_TITLE);
		String body = client.getVarcStrValue(VarClientID.NOTIFICATION_MAIN);
		if (!"Collection log".equalsIgnoreCase(title) || body == null) return;
		String item = normalizeItemName(body).replaceFirst("(?i)^New item:\\s*", "").trim();
		if (item.isEmpty()) return;
		capture(item, "popup");
	}

	private void capture(String itemName, String detectionSource)
	{
		if (client.getLocalPlayer() == null || !acceptNotification(itemName, System.currentTimeMillis())) return;
		List<AnchorModels.Item> items = Collections.singletonList(itemResolver.resolve(itemName));
		HashMap<String, Object> details = new HashMap<>();
		details.put("itemName", itemName);
		details.put("detectionSource", detectionSource);
		details.put("autoSubmit", true);
		AnchorModels.Source source = parties.resolveCollectionLogSource(collectionLogSource());
		rewards.observeCollectionLog(source, items, details);
	}

	boolean acceptNotification(String itemName, long now)
	{
		if (itemName == null || itemName.isEmpty()) return false;
		return notificationDeduplicator.accept(client.getAccountHash() + "|" + itemName.toLowerCase(java.util.Locale.ROOT), now);
	}

	static String normalizeItemName(String value)
	{
		return value == null ? "" : Text.removeTags(value).trim();
	}

	static AnchorModels.Source collectionLogSource()
	{
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = "collection_log";
		source.name = "Collection Log";
		return source;
	}
}
