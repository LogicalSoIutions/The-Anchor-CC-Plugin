/*
 * PB profile and Adventure Log parsing adapted from the PB Tracker Sync plugin.
 * See LICENSES/pb-tracker-sync-LICENSE.txt.
 */
package com.theanchor.pb;

import static com.theanchor.service.PvmChat.parseTime;

import com.theanchor.api.AnchorApiClient;
import com.theanchor.evidence.EventPipeline;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.BossRegistry;
import com.theanchor.service.PartyTracker;
import com.theanchor.service.PvmChat;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.WidgetLoaded;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.util.Text;

@Slf4j
@Singleton
public class PersonalBestService
{
	private static final Pattern RECORD = Pattern.compile("^Fastest (?<descriptor>.+): (?<value>-|[0-9:]+(?:\\.[0-9]+)?)$");
	private static final Pattern TEAM = Pattern.compile("(\\d+)\\+? player", Pattern.CASE_INSENSITIVE);
	private static final Pattern ARCHIVE_COMPLETION = Pattern.compile(
		"^(?:The )?Fractured Archive: Total completion time: (?<time>[0-9:]+(?:\\.[0-9]+)?) \\(new personal best\\)\\.?$",
		Pattern.CASE_INSENSITIVE);
	private static final int[] TOB_SLOTS = {
		VarbitID.TOB_CLIENT_P0, VarbitID.TOB_CLIENT_P1, VarbitID.TOB_CLIENT_P2, VarbitID.TOB_CLIENT_P3, VarbitID.TOB_CLIENT_P4
	};
	private static final int[] TOA_SLOTS = {
		VarbitID.TOA_CLIENT_P0, VarbitID.TOA_CLIENT_P1, VarbitID.TOA_CLIENT_P2, VarbitID.TOA_CLIENT_P3,
		VarbitID.TOA_CLIENT_P4, VarbitID.TOA_CLIENT_P5, VarbitID.TOA_CLIENT_P6, VarbitID.TOA_CLIENT_P7
	};
	private static final Pattern LOG_OWNER = Pattern.compile("The Exploits of (?<owner>.+)");
	private static final Set<String> DUPLICATE_KEYS = new HashSet<>(java.util.Arrays.asList(
		"tztok-jad", "tzkal-zuk", "sol heredit", "hueycoatl", "gauntlet", "corrupted gauntlet", "nightmare",
		"tzhaar fight cave", "inferno", "fortis colosseum", "the gauntlet", "the corrupted gauntlet",
		"the hueycoatl", "phosani's nightmare", "phosanis nightmare"
	));

	static boolean isAmbiguous(String key)
	{
		String lower = key.toLowerCase(Locale.ROOT).trim();
		if (DUPLICATE_KEYS.contains(lower)) return true;
		return BossRegistry.isRaid(lower) || lower.startsWith("nightmare");
	}
	@Inject private Client client;
	@Inject private ClientThread clientThread;
	@Inject private AnchorApiClient api;
	@Inject private EventPipeline pipeline;
	@Inject private PartyTracker parties;
	/** Times from the player's own Adventure Log or announced by the game this session. */
	private final Map<String, Double> known = new ConcurrentHashMap<>();
	private volatile String status = "Never synced";
	private volatile String lastFingerprint;
	private boolean journalLoaded;
	private boolean logMenuLoaded;
	private String logOwner;
	private final NewBestMatcher newBests = new NewBestMatcher();

	public String status() { return status; }

	public void onLogin()
	{
		logOwner = null;
		lastFingerprint = null;
		known.clear();
		clientThread.invoke(newBests::reset);
	}

	@Subscribe public void onChatMessage(ChatMessage event)
	{
		ChatMessageType type = event.getType();
		// Chambers of Xeric announces its time as a friends chat notification.
		if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM
			&& type != ChatMessageType.FRIENDSCHATNOTIFICATION) return;
		if (syncArchiveBest(PvmChat.normalizeCompletionMessage(event.getMessage()))) return;
		for (NewBestMatcher.NewBest best : newBests.onMessage(event.getMessage(), client.getTickCount()))
		{
			String key = best.boss;
			if (BossRegistry.isRaid(key))
			{
				String team = best.team != null ? best.team : raidTeam(key);
				if (team == null)
				{
					log.warn("New PB for {} observed without a team size; skipping", key);
					continue;
				}
				key += " " + team;
			}
			submitNewBest(pbRecordFromKey(key, best.seconds), best.seconds, best.text);
		}
	}

	/** Theatre of Blood and Tombs of Amascut leave the team size out of their messages. */
	private String raidTeam(String raid)
	{
		int[] slots = "tombs of amascut".equals(BossRegistry.raidKey(raid)) ? TOA_SLOTS : TOB_SLOTS;
		int size = 0;
		for (int slot : slots) if (client.getVarbitValue(slot) > 0) size++;
		if (size == 0) return null;
		return size == 1 ? "solo" : size + " players";
	}

	private boolean syncArchiveBest(String message)
	{
		Matcher matcher = ARCHIVE_COMPLETION.matcher(message);
		if (!matcher.matches()) return false;
		Double seconds = parseTime(matcher.group("time"));
		if (seconds == null) return true;
		Integer teamSize = parties.confirmedRaidTeamSize("The Fractured Archive");
		if (teamSize == null || teamSize < 1 || teamSize > 8)
		{
			log.warn("Fractured Archive PB observed without a named raid roster; skipping unscaled PB");
			return true;
		}
		submitNewBest(pbRecordFromKey("the fractured archive " + teamSize + " players", seconds), seconds, List.of(message));
		return true;
	}

	/** Sends a time the game just announced, both as a PB record and as a submission with a screenshot. */
	private void submitNewBest(AnchorModels.PbRecord record, double seconds, List<String> gameText)
	{
		Double previous = known.put(recordKey(record), seconds);
		sync(java.util.Collections.singletonList(record), false, gameText,
			previous != null && previous > seconds ? previous : null, false);
	}

	@Subscribe public void onWidgetLoaded(WidgetLoaded event)
	{
		switch (event.getGroupId())
		{
			case InterfaceID.MENU:
			case InterfaceID.MENU_NEW:
				logMenuLoaded = true;
				break;
			case InterfaceID.JOURNALSCROLL:
				journalLoaded = true;
				break;
		}
	}

	@Subscribe public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOADING || event.getGameState() == GameState.HOPPING) logOwner = null;
	}

	@Subscribe public void onGameTick(GameTick event)
	{
		if (logMenuLoaded)
		{
			logMenuLoaded = false;
			String owner = readLogOwner(InterfaceID.MenuNew.TITLE);
			if (owner == null) owner = readLogOwner(InterfaceID.Menu.LJ_LAYER2);
			if (owner != null) logOwner = owner;
		}
		if (!journalLoaded) return; journalLoaded = false;
		// The Counters page does not say whose log it is, so rely on the menu it was opened from.
		if (client.getLocalPlayer() == null || !isSamePlayer(logOwner, client.getLocalPlayer().getName())) return;
		Widget parent = client.getWidget(InterfaceID.Journalscroll.TEXTLAYER);
		Widget[] children = collectChildren(parent);
		if (children.length == 0) return;
		List<AnchorModels.PbRecord> records = parseAdventureLog(children);
		if (!records.isEmpty())
		{
			for (AnchorModels.PbRecord record : records)
			{
				String key = recordKey(record);
				if (record.durationMillis != null)
				{
					Double seconds = record.durationMillis / 1000.0;
					known.put(key, seconds);
				}
			}
			String fingerprint = fingerprint(records);
			if (fingerprint.equals(lastFingerprint))
			{
				return;
			}
			lastFingerprint = fingerprint;
			sync(records, true, null, null, true);
		}
	}

	/** The owner named by an Adventure Log menu title, which sits on the widget or one of its children. */
	private String readLogOwner(int componentId)
	{
		Widget container = client.getWidget(componentId);
		if (container == null) return null;
		String owner = logOwner(container.getText());
		if (owner != null || container.getChildren() == null) return owner;
		for (Widget child : container.getChildren())
		{
			owner = child == null ? null : logOwner(child.getText());
			if (owner != null) return owner;
		}
		return null;
	}

	static String logOwner(String title)
	{
		if (title == null) return null;
		Matcher matcher = LOG_OWNER.matcher(Text.removeTags(title));
		return matcher.find() ? matcher.group("owner") : null;
	}

	static boolean isSamePlayer(String owner, String player)
	{
		return owner != null && player != null && Text.toJagexName(owner).equalsIgnoreCase(Text.toJagexName(player));
	}

	static Widget[] collectChildren(Widget parent)
	{
		if (parent == null) return new Widget[0];
		List<Widget> list = new ArrayList<>();
		addNonNullChildren(list, parent.getStaticChildren());
		addNonNullChildren(list, parent.getDynamicChildren());
		addNonNullChildren(list, parent.getNestedChildren());
		addNonNullChildren(list, parent.getChildren());
		return list.toArray(new Widget[0]);
	}

	private static void addNonNullChildren(List<Widget> list, Widget[] children)
	{
		if (children != null)
		{
			for (Widget child : children)
			{
				if (child != null) list.add(child);
			}
		}
	}

	private void sync(List<AnchorModels.PbRecord> records, boolean bulk, List<String> gameText, Double previous, boolean fromAdventureLog)
	{
		if ((!bulk && records.isEmpty()) || client.getLocalPlayer() == null) return;
		if (fromAdventureLog)
		{
			message("Syncing your adventure log with The Anchor...");
		}
		AnchorModels.PbBulkRequest request = new AnchorModels.PbBulkRequest(); request.syncId = UUID.randomUUID().toString(); request.capturedAt = Instant.now().toString();
		request.player = new AnchorModels.PlayerIdentity(); request.player.name = client.getLocalPlayer().getName(); request.player.accountHash = String.valueOf(client.getAccountHash()); request.records.addAll(records);
		status = "Syncing " + records.size() + " PB" + (records.size() == 1 ? "" : "s") + "…";
		api.syncPbs(request, bulk, result ->
		{
			if (fromAdventureLog && !result.isSuccessful()) lastFingerprint = null;
			status = result.isSuccessful() ? "PBs synced " + Instant.now() : result.error;
			if (!result.isSuccessful()) log.error(
				"Anchor PB sync failed: player={}, syncId={}, error={}", request.player.name, request.syncId, result.error);

			if (fromAdventureLog)
			{
				clientThread.invokeLater(() ->
				{
					if (result.isSuccessful())
					{
						message("Your adventure log has been synced with The Anchor.");
					}
					else
					{
						message("The Anchor could not sync your adventure log. Open it again to retry.");
					}
				});
			}
		});
		if (gameText != null)
		{
			AnchorModels.PbRecord record = records.get(0);
			Map<String, Object> details = new HashMap<>();
			details.put("record", record);
			details.put("autoSubmit", true);
			if (previous != null) details.put("previousDurationMillis", Math.round(previous * 1000));
			pipeline.capturePersonalBest(recordKey(record) + '|' + record.durationMillis, details, gameText);
		}
	}

	private void message(String text)
	{
		client.addChatMessage(ChatMessageType.CONSOLE, "The Anchor", text, "The Anchor");
	}

	static String recordKey(AnchorModels.PbRecord record)
	{
		// Kill messages are matched in lowercase while the Adventure Log shows names capitalized.
		return record.activity.toLowerCase(Locale.ROOT) + '|' + record.variant + '|' + record.teamSize + '|' + record.recordType + '|' + record.value;
	}

	static AnchorModels.PbRecord fromKey(String key, double seconds)
	{
		AnchorModels.PbRecord record = new AnchorModels.PbRecord(); record.activity = canonical(key); record.durationMillis = Math.round(seconds * 1000);
		Matcher team = TEAM.matcher(key);
		if (team.find()) record.teamSize = Integer.parseInt(team.group(1));
		else if (key.toLowerCase(Locale.ROOT).contains("solo")) record.teamSize = 1;
		String lower = key.toLowerCase(Locale.ROOT);
		if (lower.contains("awakened")) record.variant = "awakened";
		else if (lower.contains("challenge")) record.variant = "challenge_mode";
		else if (lower.contains("expert")) record.variant = "expert";
		else if (lower.contains("entry")) record.variant = "entry";
		else if (lower.contains("hard")) record.variant = "hard";
		return record;
	}

	/**
	 * The game's kill messages name a few activities differently from the
	 * Adventure Log, so normalize those before syncing the personal-best
	 * catalogue.
	 */
	static AnchorModels.PbRecord pbRecordFromKey(String key, double seconds)
	{
		AnchorModels.PbRecord record = fromKey(key, seconds);
		String lower = key == null ? "" : key.toLowerCase(Locale.ROOT);
		if (lower.equals("sol heredit")) record.activity = "Fortis Colosseum";
		else if (lower.equals("tztok-jad")) record.activity = "TzHaar Fight Cave";
		else if (lower.equals("tzkal-zuk")) record.activity = "Inferno";
		else if (lower.equals("corrupted gauntlet")) record.activity = "Corrupted Gauntlet";
		else if (lower.equals("gauntlet")) record.activity = "Gauntlet";
		else if (lower.equals("hueycoatl")) record.activity = "Hueycoatl";
		if (lower.equals("sol heredit") || lower.equals("fortis colosseum")
			|| lower.equals("tztok-jad") || lower.equals("tzhaar fight cave")
			|| lower.equals("tzkal-zuk") || lower.equals("inferno")
			|| lower.equals("corrupted gauntlet") || lower.equals("the corrupted gauntlet"))
			record.teamSize = 1;

		if (lower.startsWith("chambers of xeric")) record.activity = "Chambers of Xeric";
		else if (lower.startsWith("theatre of blood")) record.activity = "Theatre of Blood";
		else if (lower.startsWith("tombs of amascut")) record.activity = "Tombs of Amascut";
		else if ("the fractured archive".equals(BossRegistry.raidKey(lower))) record.activity = "The Fractured Archive";
		if (lower.contains("challenge mode")) record.variant = "challenge_mode";
		else if (lower.contains("hard mode")) record.variant = "hard";
		else if (lower.contains("entry mode")) record.variant = "entry";
		if (record.teamSize == null && lower.matches(".*\\bsolo$")) record.teamSize = 1;
		return record;
	}

	private static final Set<String> SECTION_CATEGORIES = new HashSet<>(java.util.Arrays.asList("minigames", "bosses", "skilling bosses", "raids", "other"));

	static List<AnchorModels.PbRecord> parseAdventureLog(Widget[] children)
	{
		List<AnchorModels.PbRecord> result = new ArrayList<>(); String heading = null;
		List<String> lines = new ArrayList<>();
		if (children != null)
		{
			for (Widget child : children)
			{
				if (child == null || child.getText() == null) continue;
				String text = Text.removeTags(child.getText()).replace('\u00A0', ' ').trim();
				if (!text.isEmpty()) lines.add(text);
			}
		}
		for (int i = 0; i < lines.size(); i++)
		{
			String current = lines.get(i);
			if (i + 1 < lines.size())
			{
				String next = lines.get(i + 1);
				if (next.matches("-|[0-9:]+(?:\\.[0-9]+)?") && (current.endsWith(":") || current.startsWith("Fastest") || current.contains(":")))
				{
					lines.set(i, current + " " + next);
					lines.remove(i + 1);
				}
			}
		}
		for (String line : lines)
		{
			if (line == null || line.isEmpty()) { continue; }
			String lower = line.toLowerCase(Locale.ROOT);
			if (SECTION_CATEGORIES.contains(lower))
			{
				heading = null;
				continue;
			}
			if (line.endsWith(":"))
			{
				heading = line.substring(0, line.length() - 1).trim();
				continue;
			}
			Matcher matcher = RECORD.matcher(line);
			if (matcher.matches())
			{
				if (heading == null || "-".equals(matcher.group("value"))) continue;
				Double seconds = parseTime(matcher.group("value"));
				if (seconds == null) continue;
				AnchorModels.PbRecord record = new AnchorModels.PbRecord();
				record.activity = canonical(heading);
				record.durationMillis = Math.round(seconds * 1000);
				String descriptor = matcher.group("descriptor");
				record.recordType = descriptor.toLowerCase(Locale.ROOT).contains("room") ? "room"
					: descriptor.toLowerCase(Locale.ROOT).contains("wave") ? "wave" : "overall";
				Matcher team = TEAM.matcher(descriptor);
				if (team.find()) record.teamSize = Integer.parseInt(team.group(1));
				else if (descriptor.toLowerCase(Locale.ROOT).contains("solo") && hasTeamSizeRecords(heading)) record.teamSize = 1;

				String combined = (heading + " " + descriptor).toLowerCase(Locale.ROOT);
				if (combined.contains("awakened")) record.variant = "awakened";
				else if (combined.contains("challenge")) record.variant = "challenge_mode";
				else if (combined.contains("expert")) record.variant = "expert";
				else if (combined.contains("entry")) record.variant = "entry";
				else if (combined.contains("hard")) record.variant = "hard";

				result.add(record);
			}
			else if (line.contains(":") || lower.contains("kill score of"))
			{
				parseStatLine(heading, line, result);
			}
			else
			{
				heading = line.trim();
			}
		}
		return result;
	}

	/**
	 * The Adventure Log can describe ordinary single-player boss times as "solo"
	 * too. Times from kill messages have no team size, so assigning {@code 1} here
	 * would give the same PB two identities.
	 */
	private static boolean hasTeamSizeRecords(String activity)
	{
		if (activity == null) return false;
		String lower = activity.toLowerCase(Locale.ROOT);
		return BossRegistry.isRaid(lower) || lower.contains("nightmare");
	}


	static void parseStatLine(String heading, String line, List<AnchorModels.PbRecord> result)
	{
		if (line == null || line.trim().isEmpty()) return;
		String[] parts = line.split(",\\s*(?=[A-Za-z0-9\\s-]+:|with a kill)");
		for (String part : parts)
		{
			part = part.trim();
			if (part.isEmpty()) continue;
			if (part.contains(":"))
			{
				String[] kv = part.split(":", 2);
				String key = kv[0].trim();
				String val = kv[1].trim();

				AnchorModels.PbRecord record = new AnchorModels.PbRecord();
				record.activity = canonical(heading != null ? heading : key);
				record.value = val;

				String keyLower = key.toLowerCase(Locale.ROOT);
				if (keyLower.equals("wins")) { record.recordType = "wins"; record.count = parseLongSafe(val); }
				else if (keyLower.equals("losses")) { record.recordType = "losses"; record.count = parseLongSafe(val); }
				else if (keyLower.equals("rank")) { record.recordType = "rank"; record.count = parseLongSafe(val); }
				else if (keyLower.equals("kills")) { record.recordType = "kills"; record.count = parseLongSafe(val); }
				else if (keyLower.contains("gamble")) { record.recordType = "gambles"; record.count = parseLongSafe(val); }
				else if (keyLower.contains("spirits rested")) { record.recordType = "count"; record.count = parseLongSafe(val); }
				else if (java.util.Arrays.asList("beginner", "easy", "medium", "hard", "elite", "master").contains(keyLower))
				{
					record.activity = canonical(heading != null ? heading : "Treasure Trails");
					record.variant = keyLower;
					record.recordType = "clues";
					record.count = parseLongSafe(val);
				}
				else
				{
					record.recordType = keyLower.replaceAll("[^a-z0-9_]+", "_");
					record.count = parseLongSafe(val);
				}
				result.add(record);
			}
			else if (part.toLowerCase(Locale.ROOT).contains("kill score of"))
			{
				Matcher m = Pattern.compile("kill score of\\s+([0-9,]+)", Pattern.CASE_INSENSITIVE).matcher(part);
				if (m.find())
				{
					AnchorModels.PbRecord record = new AnchorModels.PbRecord();
					record.activity = canonical(heading != null ? heading : "Order of the White Knights");
					record.recordType = "score";
					record.value = m.group(1);
					record.count = parseLongSafe(m.group(1));
					result.add(record);
				}
			}
		}
	}

	private static Long parseLongSafe(String text)
	{
		if (text == null) return null;
		try { return Long.parseLong(text.replaceAll("[^0-9]", "")); }
		catch (NumberFormatException e) { return null; }
	}

	private static String canonical(String key)
	{
		if (key.equalsIgnoreCase("fractured archive") || key.equalsIgnoreCase("the fractured archive"))
			return "The Fractured Archive";
		String lower = key.toLowerCase(Locale.ROOT); if (lower.equals("the leviathan") || lower.equals("levi")) return "Leviathan"; if (lower.equals("duke")) return "Duke Sucellus"; if (lower.equals("the whisperer") || lower.equals("whisp")) return "Whisperer"; if (lower.equals("vard")) return "Vardorvis"; return key;
	}

	private static String fingerprint(List<AnchorModels.PbRecord> records)
	{
		TreeMap<String, Long> sorted = new TreeMap<>();
		for (AnchorModels.PbRecord r : records)
		{
			long val = r.durationMillis != null ? r.durationMillis : (r.count != null ? r.count : 0L);
			sorted.put(r.activity + '|' + r.variant + '|' + r.teamSize + '|' + r.recordType + '|' + r.value, val);
		}
		return sorted.toString();
	}
}
