/*
 * Portions adapted from the Llama Club pet notification code.
 * See LICENSES/llama-LICENSE.txt.
 */
package com.theanchor.events;

import com.theanchor.model.AnchorModels;
import com.theanchor.service.BossRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.ItemComposition;
import net.runelite.api.NPC;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.ItemID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.game.ItemManager;
import net.runelite.client.util.Text;

@Singleton
public class PetEventListener
{
	private static final Pattern PATTERN = Pattern.compile("^You (?:have a funny feeling like you(?:'|’)re being followed(?: by (.+?))?|have a funny feeling like you would have been followed|feel something weird sneaking into your backpack)(?:\\s*:\\s*(.+?))?[.!…]*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern NAMED_PET_PATTERN = Pattern.compile(
		"^[^\\w\\s]*(?<user>[\\w\\s]+?)\\s+(?:has a funny feeling like\\s+(?:.+?\\s+)?(?:would have been followed|being followed)"
			+ "|feels something weird sneaking into\\s+(?:.+?\\s+)?backpack):\\s*(?<pet>.+?)(?:\\s+at\\s+.+?)?(?:\\s+from\\s+.+?)?[.!…]*$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern UNTRADEABLE_DROP_PATTERN = Pattern.compile("^Untradeable drop:\\s*(.+?)(?:\\s+(?:\\(\\d+\\)|\\[\\d+\\]))?[.!…]*$", Pattern.CASE_INSENSITIVE);
	private static final Pattern COLLECTION_LOG_PATTERN = Pattern.compile("New item added to your collection log:\\s*(.+)", Pattern.CASE_INSENSITIVE);
	private static final Pattern KILL_COUNT_PATTERN = Pattern.compile("^Your (.+?) (?:kill|chest|completion) count is: [\\d,]+[.!]?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern DOOM_DELVE_DURATION_PATTERN = Pattern.compile(
		"^Delve level:\\s*[1-9][0-9]*\\s+duration:\\s*[0-9]+(?::[0-9]{2})+(?:\\.[0-9]+)?(?=\\s|[.!]|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern CLAN_SOURCE_PATTERN = Pattern.compile("\\s+from\\s+(.+?)[.!…]*$", Pattern.CASE_INSENSITIVE);
	private static final long BOSS_NAME_MILLIS = 5_000L;
	private static final long UNNAMED_MILLIS = 10_000L;
	private static final long ROLL_MILLIS = 30_000L;
	@Inject private RewardObservations rewards;
	@Inject private Client client;
	@Inject private ItemManager itemManager;
	@Inject private CollectionItemResolver itemResolver;
	private PetRoll roll;
	private AnchorModels.Source recentBossSource;
	private long recentBossAt;

	/**
	 * One pet produces several chat messages in any order, some without its name and some
	 * seconds late. They all join one roll, which is submitted once.
	 */
	private static final class PetRoll
	{
		private final String message;
		private final long startedAt;
		private String petName;
		private boolean submitted;

		private PetRoll(String message, long startedAt)
		{
			this.message = message;
			this.startedAt = startedAt;
		}
	}

	private void observePet(String message, String petName)
	{
		long now = System.currentTimeMillis();
		boolean named = petName != null && !petName.isBlank();
		if (roll == null || now - roll.startedAt >= ROLL_MILLIS
			|| (named && roll.petName != null && !petKey(petName).equals(petKey(roll.petName))))
			roll = new PetRoll(message, now);
		if (named && roll.petName == null) roll.petName = petName;
		if (roll.petName != null) submit(roll.petName);
	}

	@Subscribe public void onGameTick(GameTick event)
	{
		// Duplicate pets may never be named in chat; fall back to the boss, then to no name.
		if (roll == null || roll.submitted) return;
		long waited = System.currentTimeMillis() - roll.startedAt;
		if (waited <= BOSS_NAME_MILLIS) return;
		AnchorModels.Source source = currentBossSource();
		String petName = PetItems.forBoss(source == null ? null : source.name);
		if (petName != null) submit(petName);
		else if (waited > UNNAMED_MILLIS) submit("Unknown pet");
	}

	private void submit(String petName)
	{
		if (roll.submitted || client.getLocalPlayer() == null) return;
		roll.submitted = true;
		boolean duplicate = isDuplicatePetMessage(roll.message);
		HashMap<String, Object> details = new HashMap<>();
		details.put("message", roll.message);
		details.put("petName", petName);
		details.put("duplicate", duplicate);
		details.put("obtained", !duplicate);
		rewards.observePet(currentBossSource(), petItems(petName), details);
	}

	/** Messages spell the same pet differently, such as "Vet'ion jr." and "Vet'ion jr". */
	private static String petKey(String petName)
	{
		return petName.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]", "");
	}

	@Subscribe public void onChatMessage(ChatMessage event)
	{
		boolean gameMessage = event.getType() == ChatMessageType.GAMEMESSAGE || event.getType() == ChatMessageType.SPAM;
		boolean clanMessage = isClanNotification(event.getType());
		if (!gameMessage && !clanMessage) return;
		String message = cleanChatMessage(event.getMessage());
		Matcher killMatcher = KILL_COUNT_PATTERN.matcher(message);
		if (gameMessage && killMatcher.matches())
		{
			rememberBoss(killMatcher.group(1));
			return;
		}
		if (gameMessage && DOOM_DELVE_DURATION_PATTERN.matcher(message).find())
		{
			rememberBoss("Doom of Mokhaiotl");
			return;
		}
		Matcher namedMatcher = NAMED_PET_PATTERN.matcher(message);
		if (clanMessage)
		{
			if (!namedMatcher.find() || !isLocalPlayer(namedMatcher.group("user"))) return;
			String petName = normalizePetName(namedMatcher.group("pet"));
			Matcher sourceMatcher = CLAN_SOURCE_PATTERN.matcher(message);
			if (sourceMatcher.find()) rememberBoss(sourceMatcher.group(1));
			observePet(message, petName);
			return;
		}
		Matcher untradeableMatcher = UNTRADEABLE_DROP_PATTERN.matcher(message);
		if (untradeableMatcher.find())
		{
			String itemName = normalizePetName(untradeableMatcher.group(1));
			if (PetItems.isPet(itemName)) observePet(message, itemName);
			return;
		}
		Matcher collectionMatcher = COLLECTION_LOG_PATTERN.matcher(message);
		if (collectionMatcher.find())
		{
			String itemName = collectionMatcher.group(1).trim();
			if (PetItems.isPet(itemName)) observePet(message, itemName);
			return;
		}

		Matcher matcher = PATTERN.matcher(message);
		boolean standardNotification = matcher.find();
		String petName = standardNotification
			? normalizePetName(firstNonBlank(matcher.group(1), matcher.group(2)))
			: namedPet(message);
		if (standardNotification || petName != null) observePet(message, petName);
	}

	static String extractPetName(String message)
	{
		if (message == null) return null;
		message = cleanChatMessage(message);
		Matcher matcher = PATTERN.matcher(message);
		if (matcher.find())
		{
			String petName = firstNonBlank(matcher.group(1), matcher.group(2));
			if (petName != null) return normalizePetName(petName);
		}
		matcher = NAMED_PET_PATTERN.matcher(message);
		if (matcher.find()) return normalizePetName(matcher.group("pet"));
		matcher = UNTRADEABLE_DROP_PATTERN.matcher(message);
		if (matcher.find())
		{
			String itemName = normalizePetName(matcher.group(1));
			if (PetItems.isPet(itemName)) return itemName;
		}
		matcher = COLLECTION_LOG_PATTERN.matcher(message);
		if (matcher.find())
		{
			String itemName = matcher.group(1).trim();
			if (PetItems.isPet(itemName)) return itemName;
		}
		return null;
	}

	private String namedPet(String message)
	{
		Matcher matcher = NAMED_PET_PATTERN.matcher(message);
		return matcher.find() ? normalizePetName(matcher.group("pet")) : null;
	}

	static boolean isDuplicatePetMessage(String message)
	{
		return message != null && message.toLowerCase(java.util.Locale.ROOT).contains("would have been followed");
	}

	private static String firstNonBlank(String first, String second)
	{
		if (first != null && !first.isBlank()) return first.trim();
		return second == null || second.isBlank() ? null : second.trim();
	}

	private static String normalizePetName(String value)
	{
		if (value == null || value.isBlank()) return value;
		return value.trim()
			.replaceFirst("(?i)\\s+at\\s+.+$", "")
			.replaceFirst("(?i)\\s+from\\s+.+$", "")
			.replaceAll("[.!…]+$", "")
			.trim();
	}

	private boolean isLocalPlayer(String username)
	{
		if (username == null || client.getLocalPlayer() == null || client.getLocalPlayer().getName() == null) return false;
		return username.trim().equalsIgnoreCase(cleanChatMessage(client.getLocalPlayer().getName()));
	}

	private static String cleanChatMessage(String message)
	{
		// Clan broadcasts may contain a replacement character in place of an RSN space.
		return Text.removeTags(message).replace('\u00a0', ' ').replace('\ufffd', ' ').trim();
	}

	static boolean isClanNotification(ChatMessageType type)
	{
		return type == ChatMessageType.FRIENDSCHATNOTIFICATION
			|| type == ChatMessageType.CLAN_MESSAGE
			|| type == ChatMessageType.CLAN_GUEST_MESSAGE
			|| type == ChatMessageType.CLAN_GIM_MESSAGE;
	}

	private AnchorModels.Source currentBossSource()
	{
		if (recentBossSource != null && System.currentTimeMillis() - recentBossAt <= 10_000L)
			return recentBossSource;
		if (client.getLocalPlayer() == null) return null;
		Actor actor = client.getLocalPlayer().getInteracting();
		if (!(actor instanceof NPC)) return null;
		NPC npc = (NPC) actor;
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = "npc"; source.id = npc.getId(); source.name = npc.getName();
		return source;
	}

	private void rememberBoss(String name)
	{
		recentBossSource = new AnchorModels.Source();
		recentBossSource.type = BossRegistry.isRaid(name) ? "event" : "npc";
		recentBossSource.name = name;
		recentBossAt = System.currentTimeMillis();
	}

	private List<AnchorModels.Item> petItems(String petName)
	{
		List<AnchorModels.Item> result = new ArrayList<>();
		if (petName == null || petName.isBlank() || "Unknown pet".equals(petName)) return result;
		if (itemManager != null)
		{
			try
			{
				if ("Heron".equalsIgnoreCase(petName))
				{
					ItemComposition composition = itemManager.getItemComposition(ItemID.SKILLPETFISH);
					if (composition != null)
					{
						result.add(petItem(ItemID.SKILLPETFISH, composition));
						return result;
					}
				}
			}
			catch (RuntimeException ignored) { }
		}
		// Unresolved pets keep a name-only item so RewardObservations can still
		// correlate the pet signal with its matching collection-log unlock.
		// Message cleanup strips the final period that belongs to "Vet'ion jr.".
		result.add(itemResolver.resolve(PetItems.isPet(petName + ".") ? petName + "." : petName));
		return result;
	}

	private static AnchorModels.Item petItem(int itemId, ItemComposition composition)
	{
		AnchorModels.Item item = new AnchorModels.Item();
		item.itemId = itemId;
		item.name = composition.getName();
		item.quantity = 1;
		item.tradeable = composition.isTradeable();
		item.stackable = composition.isStackable();
		return item;
	}
}
