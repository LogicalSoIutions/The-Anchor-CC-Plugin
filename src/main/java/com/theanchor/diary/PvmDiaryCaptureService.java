package com.theanchor.diary;

import com.theanchor.evidence.EventPipeline;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.PartyTracker;
import com.theanchor.service.PvmChat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameTick;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.Subscribe;

@Singleton
public class PvmDiaryCaptureService
{
	private static final Pattern COLOSSEUM_COMPLETION = Pattern.compile(
		"^Wave 12 completed! Wave duration:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern COX_COMPLETION = Pattern.compile(
		"Team size:\\s*(?<team>[1-9][0-9]*|Solo)\\s*(?:players?)?\\s+Duration:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)"
			+ "(?:\\s+Personal best:\\s*[0-9:]+(?:\\.[0-9]+)?|\\s*\\(new personal best\\))"
			+ "(?:\\s+Olm duration:.*)?$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern COX_COMPLETION_COUNT = Pattern.compile(
		"^Your completed Chambers of Xeric(?<challenge> Challenge Mode)? count is: [0-9,]+\\.?$",
		Pattern.CASE_INSENSITIVE);
	private static final String COX_COMPLETION_NOTIFICATION = "Congratulations - your raid is complete!";
	private static final Pattern TOTAL_RAID_COMPLETION_DURATION = Pattern.compile(
		"\\btotal\\s+completion time:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern TOB_COMPLETION_DURATION = Pattern.compile(
		"(?:^|\\bTheatre of Blood(?::?\\s+Hard Mode)?\\s+)completion time:\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)(?:\\.|\\s|$)",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern TOB_FINAL_WAVE = Pattern.compile(
		"^Wave 'The Final Challenge' \\((?<mode>[^)]+)\\) complete!?", Pattern.CASE_INSENSITIVE);
	private static final Pattern TOA_TOTAL_TIME = Pattern.compile(
		"^Tombs of Amascut(?::\\s*(?<mode>Expert Mode|Normal Mode|Entry Mode))? total completion time:",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern GAUNTLET_DURATION = Pattern.compile(
		"^(?:Corrupted )?challenge duration:", Pattern.CASE_INSENSITIVE);
	private static final Pattern DOOM_COMPLETION_TITLE = Pattern.compile("^Level\\s+(?<level>[1-9][0-9]*)\\s+Complete!$",
		Pattern.CASE_INSENSITIVE);
	private static final long SPECIAL_ACTIVITY_TIMEOUT_MILLIS = 15_000L;
	private static final long RAID_COMPLETION_TIMEOUT_MILLIS = 15_000L;
	private static final long COX_COMPLETION_CONFIRMATION_TIMEOUT_MILLIS = 5_000L;

	@Inject private Client client;
	@Inject private EventPipeline pipeline;
	@Inject private PvmDiaryContractService diaryContract;
	@Inject private PartyTracker parties;

	private String pendingSpecialActivity;
	private long pendingSpecialActivityAt;
	private Double pendingInfernoDuration;
	private int pendingInfernoDurationTick;
	private Double pendingGauntletDuration;
	private int pendingGauntletDurationTick;
	private String pendingRaidActivity;
	/** ToA uses total time; both ToB modes use completion time. */
	private Long pendingRaidTotalDurationMillis;
	private Long pendingTobDurationMillis;
	private Integer pendingRaidTeamSize;
	private Integer pendingRaidInvocation;
	private long pendingRaidAt;
	/** CoX's mode is confirmed by the completion-count chat line, which follows the time line. */
	private DiaryCompletion pendingCoxCompletion;
	private long pendingCoxCompletionAt;

	public void onLogin()
	{
		pendingSpecialActivity = null;
		pendingInfernoDuration = null;
		pendingGauntletDuration = null;
		clearPendingRaid();
		pendingCoxCompletion = null;
		pendingCoxCompletionAt = 0;
		diaryContract.refresh();
	}

	@Subscribe public void onChatMessage(ChatMessage event)
	{
		ChatMessageType type = event.getType();
		if (type != ChatMessageType.GAMEMESSAGE && type != ChatMessageType.SPAM
			&& type != ChatMessageType.FRIENDSCHATNOTIFICATION) return;
		String message = PvmChat.normalizeCompletionMessage(event.getMessage());
		if (type == ChatMessageType.FRIENDSCHATNOTIFICATION)
		{
			if (message.startsWith(COX_COMPLETION_NOTIFICATION)) rememberCoxCompletion(message);
			return;
		}
		Double precedingInfernoDuration = pendingInfernoDuration;
		pendingInfernoDuration = null;
		Double colosseumSeconds = colosseumCompletionDuration(message);
		if (colosseumSeconds != null)
		{
			// Wave 12 prints the overall run time, and is itself completion
			// evidence. Do not depend on the order of Sol's KC or PB updates.
			captureObservedSoloActivity("Fortis Colosseum", colosseumSeconds);
			pendingSpecialActivity = null;
			return;
		}
		if (PvmChat.ARCHIVE_COMPLETION.matcher(message).matches()) return;
		Matcher doomCompletion = DOOM_COMPLETION_TITLE.matcher(message);
		if (doomCompletion.matches())
		{
			captureCompletedDoomDelve(Integer.parseInt(doomCompletion.group("level")));
			return;
		}
		if (rememberCoxCompletion(message)) return;
		if (pendingCoxCompletion != null)
		{
			Matcher coxCount = COX_COMPLETION_COUNT.matcher(message);
			if (coxCount.matches())
			{
				if (coxCount.group("challenge") != null) pendingCoxCompletion = pendingCoxCompletion.withVariant("challenge_mode");
				capturePendingCoxCompletion();
				return;
			}
			if (System.currentTimeMillis() - pendingCoxCompletionAt > COX_COMPLETION_CONFIRMATION_TIMEOUT_MILLIS)
			{
				capturePendingCoxCompletion();
			}
		}

		if (captureNamedRaidCompletion(message)) return;
		if (pendingRaidAt != 0 && System.currentTimeMillis() - pendingRaidAt > RAID_COMPLETION_TIMEOUT_MILLIS)
		{
			clearPendingRaid();
		}
		String raidActivity = raidActivityFromCompletionMessage(message);
		if (raidActivity != null)
		{
			pendingRaidActivity = raidActivity;
			pendingRaidTeamSize = confirmedRaidTeamSize(raidActivity);
			pendingRaidInvocation = raidActivity.startsWith("Tombs of Amascut")
				? client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL) : null;
			pendingRaidAt = System.currentTimeMillis();
		}
		Long totalRaidDuration = totalCompletionTimeMillis(message);
		if (totalRaidDuration != null)
		{
			pendingRaidTotalDurationMillis = totalRaidDuration;
			pendingRaidAt = System.currentTimeMillis();
		}
		Long tobDuration = tobCompletionTimeMillis(message);
		if (tobDuration != null)
		{
			pendingTobDurationMillis = tobDuration;
			pendingRaidAt = System.currentTimeMillis();
		}
		if (tryCapturePendingRaid()) return;
		String activity = PvmChat.specialActivityFromKillCount(message);
		if (activity == null) activity = PvmChat.specialActivityFromCompletion(message);
		if (activity != null)
		{
			if ("Corrupted Gauntlet".equals(activity) || "Gauntlet".equals(activity))
			{
				Double duration = pendingGauntletDuration;
				pendingGauntletDuration = null;
				int ageInTicks = client.getTickCount() - pendingGauntletDurationTick;
				if ("Corrupted Gauntlet".equals(activity) && duration != null && ageInTicks >= 0 && ageInTicks <= 1)
				{
					pendingSpecialActivity = null;
					captureObservedSoloActivity(activity, duration);
					return;
				}
			}
			if (precedingInfernoDuration != null && "Inferno".equals(activity))
			{
				int ageInTicks = client.getTickCount() - pendingInfernoDurationTick;
				if (ageInTicks >= 0 && ageInTicks <= 1)
				{
					pendingSpecialActivity = null;
					captureObservedSoloActivity(activity, precedingInfernoDuration);
					return;
				}
			}
			pendingSpecialActivity = activity;
			pendingSpecialActivityAt = System.currentTimeMillis();
			return;
		}

		Double observedSeconds = PvmChat.observedActivityDuration(message);
		String pending = pendingSpecialActivity;
		long age = System.currentTimeMillis() - pendingSpecialActivityAt;
		if (observedSeconds != null && GAUNTLET_DURATION.matcher(message).find())
		{
			if ("Corrupted Gauntlet".equals(pending) && age >= 0 && age <= SPECIAL_ACTIVITY_TIMEOUT_MILLIS)
			{
				pendingSpecialActivity = null;
				captureObservedSoloActivity(pending, observedSeconds);
			}
			else
			{
				// Preparation and Hunllef split times can appear before the completion count.
				pendingGauntletDuration = observedSeconds;
				pendingGauntletDurationTick = client.getTickCount();
			}
			return;
		}
		if (observedSeconds != null && pending != null && !"Corrupted Gauntlet".equals(pending)
			&& age >= 0 && age <= SPECIAL_ACTIVITY_TIMEOUT_MILLIS)
			captureObservedSoloActivity(pending, observedSeconds);
		else if (observedSeconds != null && PvmChat.isStandaloneDuration(message))
		{
			// Inferno can print the duration immediately before the kill count.
			// Only the next game chat line can identify this otherwise generic timer.
			pendingInfernoDuration = observedSeconds;
			pendingInfernoDurationTick = client.getTickCount();
		}

		if (observedSeconds != null) pendingSpecialActivity = null;
	}

	private static Double colosseumCompletionDuration(String message)
	{
		if (message == null) return null;
		Matcher matcher = COLOSSEUM_COMPLETION.matcher(message.trim());
		return matcher.find() ? PvmChat.parseTime(matcher.group("time")) : null;
	}

	private void captureObservedSoloActivity(String activity, double seconds)
	{
		captureCompletion(new DiaryCompletion(activity, null, 1, Math.round(seconds * 1000)), null, "activity");
	}

	private static DiaryCompletion coxCompletionRecord(String message)
	{
		if (message == null) return null;
		Matcher matcher = COX_COMPLETION.matcher(message.trim());
		if (!matcher.find()) return null;
		Double seconds = PvmChat.parseTime(matcher.group("time"));
		if (seconds == null) return null;
		int teamSize = "Solo".equalsIgnoreCase(matcher.group("team")) ? 1 : Integer.parseInt(matcher.group("team"));
		return new DiaryCompletion("Chambers of Xeric", null, teamSize, Math.round(seconds * 1000));
	}

	private static Long totalCompletionTimeMillis(String message)
	{
		if (message == null) return null;
		Matcher matcher = TOTAL_RAID_COMPLETION_DURATION.matcher(message);
		if (!matcher.find()) return null;
		Double seconds = PvmChat.parseTime(matcher.group("time"));
		return seconds == null ? null : Math.round(seconds * 1000);
	}

	private static Long tobCompletionTimeMillis(String message)
	{
		if (message == null) return null;
		Matcher matcher = TOB_COMPLETION_DURATION.matcher(message);
		if (!matcher.find()) return null;
		Double seconds = PvmChat.parseTime(matcher.group("time"));
		return seconds == null ? null : Math.round(seconds * 1000);
	}

	private boolean captureNamedRaidCompletion(String message)
	{
		Matcher tob = TOB_FINAL_WAVE.matcher(message);
		if (tob.find())
		{
			Long duration = tobCompletionTimeMillis(message);
			if (duration == null) return false;
			clearPendingRaid();
			String mode = tob.group("mode");
			if ("Normal Mode".equalsIgnoreCase(mode)) captureNamedRaid("Theatre of Blood", null, duration);
			else if ("Hard Mode".equalsIgnoreCase(mode)) captureNamedRaid("Theatre of Blood Hard Mode", "hard", duration);
			return true;
		}

		// ToB's total includes time between rooms. The Diary uses its completion time.
		if (message.regionMatches(true, 0, "Theatre of Blood total completion time:", 0,
			"Theatre of Blood total completion time:".length())) return true;
		Matcher toa = TOA_TOTAL_TIME.matcher(message);
		if (!toa.find()) return false;
		clearPendingRaid();
		Long duration = totalCompletionTimeMillis(message);
		String mode = toa.group("mode");
		if (duration != null && !"Entry Mode".equalsIgnoreCase(mode))
		{
			boolean expert = "Expert Mode".equalsIgnoreCase(mode);
			captureNamedRaid(expert ? "Tombs of Amascut Expert Mode" : "Tombs of Amascut",
				expert ? "expert" : null, duration);
		}
		return true;
	}

	private void captureNamedRaid(String activity, String variant, long duration)
	{
		Integer teamSize = confirmedRaidTeamSize(activity);
		if (teamSize == null) return;
		Integer invocation = activity.startsWith("Tombs of Amascut")
			? client.getVarbitValue(VarbitID.TOA_CLIENT_RAID_LEVEL) : null;
		captureCompletion(new DiaryCompletion(activity, variant, teamSize, duration), invocation, "raid");
	}

	private Integer confirmedRaidTeamSize(String activity)
	{
		AnchorModels.Party party = parties.snapshot(activity);
		return party != null && "high".equals(party.confidence)
			? party.detectedPartySize : parties.confirmedRaidTeamSize(activity);
	}

	private static String raidActivityFromCompletionMessage(String message)
	{
		if (message == null) return null;
		Matcher tob = TOB_FINAL_WAVE.matcher(message);
		if (tob.find())
		{
			String mode = tob.group("mode");
			if ("Normal Mode".equalsIgnoreCase(mode)) return "Theatre of Blood";
			if ("Hard Mode".equalsIgnoreCase(mode)) return "Theatre of Blood Hard Mode";
			return null;
		}
		String lower = message.toLowerCase(Locale.ROOT);
		boolean completionSignal = lower.contains("count is:") || lower.contains("raid is complete")
			|| lower.contains("raid complete") || lower.contains("completed the raid")
			|| lower.contains("raid completion") || lower.contains("total completion time");
		if (!completionSignal) return null;
		if (lower.contains("theatre of blood"))
			return lower.contains("hard mode") ? "Theatre of Blood Hard Mode" : "Theatre of Blood";
		if (lower.contains("tombs of amascut"))
			return lower.contains("expert mode") ? "Tombs of Amascut Expert Mode" : "Tombs of Amascut";
		return null;
	}

	private boolean tryCapturePendingRaid()
	{
		long age = System.currentTimeMillis() - pendingRaidAt;
		if (pendingRaidActivity == null || pendingRaidTeamSize == null
			|| age < 0 || age > RAID_COMPLETION_TIMEOUT_MILLIS) return false;
		Long duration = pendingRaidActivity.startsWith("Theatre of Blood")
			? pendingTobDurationMillis : pendingRaidTotalDurationMillis;
		if (duration == null) return false;
		String variant = pendingRaidActivity.contains("Hard Mode") ? "hard"
			: pendingRaidActivity.contains("Expert Mode") ? "expert" : null;
		DiaryCompletion completion = new DiaryCompletion(pendingRaidActivity, variant, pendingRaidTeamSize, duration);
		Integer invocation = pendingRaidInvocation;
		clearPendingRaid();
		captureCompletion(completion, invocation, "raid");
		return true;
	}

	private void clearPendingRaid()
	{
		pendingRaidActivity = null;
		pendingRaidTotalDurationMillis = null;
		pendingTobDurationMillis = null;
		pendingRaidTeamSize = null;
		pendingRaidInvocation = null;
		pendingRaidAt = 0;
	}

	private void captureCompletion(DiaryCompletion completion, Integer invocation, String sourceType)
	{
		Map<String, Object> details = diaryContract.detailsForObservedResult(completion, invocation, UUID.randomUUID().toString());
		if (details == null) return;
		AnchorModels.Party party = "Chambers of Xeric".equals(completion.activity)
			? PartyTracker.withCompletionSize(parties.snapshot(completion.activity), completion.teamSize)
			: verifiedParty(completion.activity, completion.teamSize);
		if (party == null) return;
		details.put("record", completion);
		details.put("autoSubmit", completion.teamSize == 1);
		AnchorModels.Source source = new AnchorModels.Source();
		source.type = sourceType;
		source.name = completion.activity;
		String dedupeKey = details.get("activityId") + "|" + completion.durationMillis;
		pipeline.capture("diary", dedupeKey, source, null, details, party);
	}

	private void captureCompletedDoomDelve(int completedDoomDelve)
	{
		Map<String, Object> details = diaryContract.detailsForWave(completedDoomDelve, UUID.randomUUID().toString());
		if (details == null) return;
		AnchorModels.Party party = verifiedParty("Doom of Mokhaiotl", 1);
		if (party == null) return;
		details.put("autoSubmit", true);
		AnchorModels.Source source = new AnchorModels.Source(); source.type = "activity"; source.name = "Doom of Mokhaiotl";
		pipeline.capture("diary", "doom|wave|" + completedDoomDelve, source, null, details, party);
	}

	@Subscribe public void onGameTick(GameTick event)
	{
		if (pendingCoxCompletion != null
			&& System.currentTimeMillis() - pendingCoxCompletionAt >= COX_COMPLETION_CONFIRMATION_TIMEOUT_MILLIS)
			capturePendingCoxCompletion();
	}

	private void capturePendingCoxCompletion()
	{
		if (pendingCoxCompletion == null) return;
		DiaryCompletion completion = pendingCoxCompletion;
		pendingCoxCompletion = null;
		pendingCoxCompletionAt = 0;
		captureCompletion(completion, null, "raid");
	}

	private boolean rememberCoxCompletion(String message)
	{
		DiaryCompletion completion = coxCompletionRecord(message);
		if (completion == null) return false;
		capturePendingCoxCompletion();
		pendingCoxCompletion = completion;
		pendingCoxCompletionAt = System.currentTimeMillis();
		return true;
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
