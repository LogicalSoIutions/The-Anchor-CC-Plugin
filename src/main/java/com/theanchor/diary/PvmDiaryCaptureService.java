package com.theanchor.diary;

import com.theanchor.evidence.EventPipeline;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.AnchorDataService;
import com.theanchor.service.PartyTracker;
import com.theanchor.service.PvmChat;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.Subscribe;

@Slf4j
@Singleton
public class PvmDiaryCaptureService
{
	private static final Pattern COX_COMPLETION = Pattern.compile(
		"^Congratulations - your raid is complete!\\s+Team size:\\s*(?<team>[1-9][0-9]*|Solo)\\s*(?:players?)?\\s+"
			+ "Duration:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern COX_COMPLETION_COUNT = Pattern.compile(
		"^Your completed Chambers of Xeric(?<challenge> Challenge Mode)? count is: [0-9,]+\\.?$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern CG_COMPLETION = Pattern.compile(
		"^Corrupted challenge duration:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern COLOSSEUM_COMPLETION = Pattern.compile(
		"^Colosseum duration:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern TOB_COMPLETION = Pattern.compile(
		"^Wave 'The Final Challenge' \\((?<mode>Normal Mode|Hard Mode)\\) complete!.*?"
			+ "Theatre of Blood(?::?\\s+Hard Mode)?\\s+completion time:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern TOA_COMPLETION = Pattern.compile(
		"^Tombs of Amascut(?::\\s*(?<mode>Expert Mode|Normal Mode))?\\s+"
			+ "total completion time:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern DOOM_COMPLETION = Pattern.compile(
		"^(?:Level\\s+(?<level>[1-9][0-9]*)\\s+Complete!"
			+ "|Delve level:\\s*(?<delve>[1-9][0-9]*)\\s+duration:\\s*[0-9:]+(?:\\.[0-9]+)?(?:\\.|\\s|$).*)$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern TZHAAR_KILL_COUNT = Pattern.compile(
		"^Your (?<boss>TzKal-Zuk|TzTok-Jad) kill count is: [0-9,]+\\.?$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern STANDALONE_DURATION = Pattern.compile(
		"^(?:Fight )?Duration:?\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)"
			+ "(?:\\.?\\s*Personal best:\\s*[0-9:]+(?:\\.[0-9]+)?\\.?|\\.?\\s*\\(new personal best\\)\\.?|\\.?$)",
		Pattern.CASE_INSENSITIVE);

	@Inject private Client client;
	@Inject private EventPipeline pipeline;
	@Inject private PvmDiaryContractService diaryContract;
	@Inject private PartyTracker parties;
	@Inject private AnchorDataService data;

	// CoX emits "Congratulations - your raid is complete!" (FRIENDSCHATNOTIFICATION)
	// followed immediately on the same tick by "Your completed Chambers of Xeric[ Challenge Mode] count is:"
	// (GAMEMESSAGE), which authoritatively distinguishes normal vs Challenge Mode.
	private DiaryCompletion pendingCoxCompletion;
	private int pendingCoxTick;

	// Inferno and Fight Caves emit a generic "Duration:" line without a boss name,
	// so pair it within 1 tick with the TzKal-Zuk / TzTok-Jad kill count line (either order).
	private String pendingTzhaarActivity;
	private int pendingTzhaarActivityTick;
	private Long pendingTzhaarDurationMillis;
	private int pendingTzhaarDurationTick;

	public void onLogin()
	{
		pendingCoxCompletion = null;
		pendingTzhaarActivity = null;
		pendingTzhaarDurationMillis = null;
		// Uploads left from last session wait for the contract.
		diaryContract.refresh(pipeline::retryAll);
	}

	@Subscribe public void onGameTick(GameTick event)
	{
		if (pendingCoxCompletion != null && !isWithinOneTick(client.getTickCount(), pendingCoxTick))
		{
			DiaryCompletion completion = pendingCoxCompletion;
			pendingCoxCompletion = null;
			captureCompletion(completion, null, "raid");
		}
	}

	@Subscribe public void onChatMessage(ChatMessage event)
	{
		ChatMessageType type = event.getType();
		if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM
			&& type != ChatMessageType.FRIENDSCHATNOTIFICATION) return;

		String message = PvmChat.normalizeCompletionMessage(event.getMessage());

		if (matchCox(message)) return;
		if (type == ChatMessageType.FRIENDSCHATNOTIFICATION) return;
		if (matchCoxCount(message)) return;

		if (matchSolo(CG_COMPLETION, "Corrupted Gauntlet", message)) return;
		if (matchSolo(COLOSSEUM_COMPLETION, "Fortis Colosseum", message)) return;
		if (matchTob(message)) return;
		if (matchToa(message)) return;
		if (matchDoom(message)) return;
		matchTzhaarPair(message);
	}

	private boolean matchCox(String message)
	{
		Matcher matcher = COX_COMPLETION.matcher(message);
		if (!matcher.find()) return false;
		Long millis = parseMillis(matcher.group("time"));
		if (millis == null) return true;
		String team = matcher.group("team");
		int teamSize = "Solo".equalsIgnoreCase(team) ? 1 : Integer.parseInt(team);
		if (pendingCoxCompletion != null)
		{
			DiaryCompletion previous = pendingCoxCompletion;
			pendingCoxCompletion = null;
			captureCompletion(previous, null, "raid");
		}
		pendingCoxCompletion = new DiaryCompletion("Chambers of Xeric", null, teamSize, millis);
		pendingCoxTick = client.getTickCount();
		return true;
	}

	private boolean matchCoxCount(String message)
	{
		if (pendingCoxCompletion == null) return false;
		Matcher matcher = COX_COMPLETION_COUNT.matcher(message);
		if (!matcher.matches()) return false;
		DiaryCompletion completion = pendingCoxCompletion;
		pendingCoxCompletion = null;
		String variant = matcher.group("challenge") != null ? "challenge_mode" : null;
		captureCompletion(completion.withVariant(variant), null, "raid");
		return true;
	}

	private boolean matchSolo(Pattern pattern, String activity, String message)
	{
		Matcher matcher = pattern.matcher(message);
		if (!matcher.find()) return false;
		Long millis = parseMillis(matcher.group("time"));
		if (millis != null) captureSolo(activity, millis);
		return true;
	}

	private boolean matchTob(String message)
	{
		Matcher matcher = TOB_COMPLETION.matcher(message);
		if (!matcher.find()) return false;
		Long millis = parseMillis(matcher.group("time"));
		if (millis == null) return true;
		boolean hard = "Hard Mode".equalsIgnoreCase(matcher.group("mode"));
		captureRaid(hard ? "Theatre of Blood Hard Mode" : "Theatre of Blood", hard ? "hard" : null, millis, null);
		return true;
	}

	private boolean matchToa(String message)
	{
		Matcher matcher = TOA_COMPLETION.matcher(message);
		if (!matcher.find()) return false;
		Long millis = parseMillis(matcher.group("time"));
		if (millis == null) return true;
		boolean expert = "Expert Mode".equalsIgnoreCase(matcher.group("mode"));
		Integer invocation = client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL);
		captureRaid(expert ? "Tombs of Amascut Expert Mode" : "Tombs of Amascut", expert ? "expert" : null, millis, invocation);
		return true;
	}

	private boolean matchDoom(String message)
	{
		Matcher matcher = DOOM_COMPLETION.matcher(message);
		if (!matcher.matches()) return false;
		String raw = matcher.group("level") != null ? matcher.group("level") : matcher.group("delve");
		captureCompletedDoomDelve(Integer.parseInt(raw));
		return true;
	}

	private void matchTzhaarPair(String message)
	{
		int tick = client.getTickCount();
		Matcher kc = TZHAAR_KILL_COUNT.matcher(message);
		if (kc.matches())
		{
			String activity = "TzKal-Zuk".equalsIgnoreCase(kc.group("boss")) ? "Inferno" : "TzHaar Fight Cave";
			if (pendingTzhaarDurationMillis != null && isWithinOneTick(tick, pendingTzhaarDurationTick))
			{
				long millis = pendingTzhaarDurationMillis;
				pendingTzhaarActivity = null;
				pendingTzhaarDurationMillis = null;
				captureSolo(activity, millis);
				return;
			}
			pendingTzhaarActivity = activity;
			pendingTzhaarActivityTick = tick;
			return;
		}

		Matcher duration = STANDALONE_DURATION.matcher(message);
		if (!duration.matches()) return;
		Long millis = parseMillis(duration.group("time"));
		if (millis == null) return;
		if (pendingTzhaarActivity != null && isWithinOneTick(tick, pendingTzhaarActivityTick))
		{
			String activity = pendingTzhaarActivity;
			pendingTzhaarActivity = null;
			pendingTzhaarDurationMillis = null;
			captureSolo(activity, millis);
			return;
		}
		pendingTzhaarDurationMillis = millis;
		pendingTzhaarDurationTick = tick;
	}

	private static boolean isWithinOneTick(int now, int recorded)
	{
		int age = now - recorded;
		return age >= 0 && age <= 1;
	}

	private static Long parseMillis(String time)
	{
		Double seconds = PvmChat.parseTime(time);
		return seconds == null ? null : Math.round(seconds * 1000);
	}

	private void captureSolo(String activity, long millis)
	{
		captureCompletion(new DiaryCompletion(activity, null, 1, millis), null, "activity");
	}

	private void captureRaid(String activity, String variant, long millis, Integer invocation)
	{
		AnchorModels.Party party = parties.snapshot(activity);
		Integer teamSize = party != null && "high".equals(party.confidence)
			? party.detectedPartySize : parties.confirmedRaidTeamSize(activity);
		if (teamSize == null)
		{
			log.debug("Skipped diary capture for {} ({} ms): unable to confirm raid team size", activity, millis);
			return;
		}
		captureCompletion(new DiaryCompletion(activity, variant, teamSize, millis), invocation, "raid");
	}

	private void captureCompletion(DiaryCompletion completion, Integer invocation, String sourceType)
	{
		Map<String, Object> details = diaryContract.detailsForObservedResult(completion, invocation, UUID.randomUUID().toString());
		if (details == null)
		{
			log.debug("Skipped diary capture for {} (variant={}, teamSize={}, durationMillis={}, invocation={}): ineligible or contract unavailable",
				completion.activity, completion.variant, completion.teamSize, completion.durationMillis, invocation);
			return;
		}
		// A team run can still earn a tier for a teammate, so only solo repeats are skipped.
		if (completion.teamSize == 1 && !diaryContract.addsProgress(details, data.pvmDiaryStatus()))
		{
			log.debug("Skipped diary capture for {}: no new tier", details.get("activityId"));
			return;
		}
		AnchorModels.Party party = completion.teamSize == 1
			? verifiedParty(completion.activity, 1)
			: "Chambers of Xeric".equals(completion.activity)
				? PartyTracker.withCompletionSize(parties.snapshot(completion.activity), completion.teamSize)
				: verifiedParty(completion.activity, completion.teamSize);
		if (party == null)
		{
			log.debug("Skipped diary capture for {} (activityId={}, teamSize={}): party could not be verified",
				completion.activity, details.get("activityId"), completion.teamSize);
			return;
		}
		if (!isFullClanTeam(party, completion.teamSize))
		{
			log.debug("Skipped diary capture for {}: diary teams must be all clan members", details.get("activityId"));
			return;
		}
		details.put("record", completion);
		details.put("autoSubmit", true);
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = sourceType;
		source.name = completion.activity;
		String dedupeKey = details.get("activityId") + "|" + completion.durationMillis;
		log.debug("Capturing diary completion: activityId={}, durationMillis={}, teamSize={}",
			details.get("activityId"), completion.durationMillis, completion.teamSize);
		pipeline.capture("diary", dedupeKey, source, null, details, party);
	}

	private void captureCompletedDoomDelve(int completedDoomDelve)
	{
		Map<String, Object> details = diaryContract.detailsForWave(completedDoomDelve, UUID.randomUUID().toString());
		if (details == null || !diaryContract.addsProgress(details, data.pvmDiaryStatus())) return;
		AnchorModels.Party party = verifiedParty("Doom of Mokhaiotl", 1);
		if (party == null) return;
		details.put("autoSubmit", true);
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = "activity";
		source.name = "Doom of Mokhaiotl";
		pipeline.capture("diary", "doom|wave|" + completedDoomDelve, source, null, details, party);
	}

	static boolean isFullClanTeam(AnchorModels.Party party, int teamSize)
	{
		return teamSize == 1 || party.detectedClanMemberCount == teamSize;
	}

	private AnchorModels.Party verifiedParty(String activity, int teamSize)
	{
		if (teamSize == 1)
		{
			AnchorModels.Party solo = parties.snapshot(activity, true);
			return solo != null && solo.detectedPartySize == 1 ? solo : null;
		}
		AnchorModels.Party party = parties.snapshot(activity);
		if (party == null || party.detectedPartySize != teamSize) return null;
		if (!"high".equals(party.confidence)) return null;
		return party;
	}
}
