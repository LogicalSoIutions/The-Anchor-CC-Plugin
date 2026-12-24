package com.theanchor.diary;

import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/** Maps directly observed results to an exact, current diary activity ID. */
@Slf4j
@Singleton
public class PvmDiaryContractService
{
	@Inject private AnchorApiClient api;
	private volatile AnchorModels.PvmDiaryContract contract;

	public boolean isLoaded() { return contract != null; }

	public void refresh() { refresh(() -> { }); }

	/** Runs onLoaded once a contract arrives. A failed refresh keeps the last one; the server still checks every upload. */
	public void refresh(Runnable onLoaded)
	{
		api.getPvmDiaryContract(result ->
		{
			if (result.isSuccessful() && result.value != null && result.value.catalogueVersion != null)
			{
				contract = result.value;
				onLoaded.run();
			}
			else
			{
				log.warn("Could not refresh PvM Diary contract: HTTP {}, {}", result.statusCode, result.error);
			}
		});
	}

	/** Maps a directly observed completion, including invocation-specific and completion-only entries. */
	java.util.Map<String, Object> detailsForObservedResult(DiaryCompletion completion, Integer invocation, String sourceId)
	{
		String activityId = activityId(completion, invocation);
		AnchorModels.PvmDiaryContractActivity activity = supportedActivity(activityId, completion.teamSize);
		if (activity == null || (!"time".equals(activity.kind) && !"completion".equals(activity.kind))) return null;
		Long result = "completion".equals(activity.kind) ? null : Long.valueOf(completion.durationMillis);
		if (!meetsTarget(activity, result) || !matchesInvocation(activity, invocation)) return null;
		return details(activityId, activity.kind, result, completion.teamSize, invocation, "raid_completion", sourceId);
	}

	java.util.Map<String, Object> detailsForWave(int wave, String sourceId)
	{
		if (sourceId == null || !isDoomTier(wave)) return null;
		return details("doom", "wave", Long.valueOf(wave), 1, null, "game_varp", sourceId);
	}

	/**
	 * Whether this level is itself a diary target. Every run climbs one level at a time, so each
	 * tier is submitted once as it is reached instead of again on every deeper level.
	 */
	private boolean isDoomTier(int wave)
	{
		AnchorModels.PvmDiaryContractActivity activity = supportedActivity("doom", 1);
		return activity != null && "wave".equals(activity.kind) && activity.tiers != null
			&& activity.tiers.stream().anyMatch(tier -> tier != null && tier.target != null && tier.target == wave);
	}

	/** Shared gate for capture, persisted retries, and manual submission. */
	public boolean isEligible(java.util.Map<String, Object> details)
	{
		if (details == null || !(details.get("activityId") instanceof String)) return false;
		Long size = integer(details.get("teamSize"));
		if (size == null || size <= 0 || size > Integer.MAX_VALUE) return false;
		AnchorModels.PvmDiaryContractActivity activity = supportedActivity((String) details.get("activityId"), size.intValue());
		if (activity == null || activity.kind == null || !activity.kind.equals(details.get("resultKind"))) return false;
		Long invocation = integer(details.get("invocation"));
		if (details.get("invocation") != null && invocation == null) return false;
		if (invocation != null && (invocation < 0 || invocation > Integer.MAX_VALUE)) return false;
		if (!matchesInvocation(activity, invocation == null ? null : invocation.intValue())) return false;
		Object rawResult = details.get("result");
		if ("completion".equals(activity.kind)) return details.containsKey("result") && rawResult == null && meetsTarget(activity, null);
		return meetsTarget(activity, integer(rawResult));
	}

	/** False when every tier this result reaches is already completed or waiting for review. */
	public boolean addsProgress(java.util.Map<String, Object> details, AnchorModels.PvmDiaryStatus status)
	{
		if (status == null) return true;
		Object activityId = details.get("activityId");
		AnchorModels.PvmDiaryContractActivity activity = supportedActivity((String) activityId, integer(details.get("teamSize")).intValue());
		if (activity == null || activity.tiers == null) return true;
		Long result = integer(details.get("result"));
		for (AnchorModels.PvmDiaryTier tier : activity.tiers)
		{
			if (tier == null || !meetsTier(activity, tier, result)) continue;
			boolean completed = status.activities != null && status.activities.stream()
				.filter(entry -> entry != null && activityId.equals(entry.id) && entry.tiers != null)
				.flatMap(entry -> entry.tiers.stream())
				.anyMatch(entry -> entry != null && entry.completed && java.util.Objects.equals(entry.tier, tier.tier));
			boolean waiting = status.pendingSubmissions != null && status.pendingSubmissions.stream()
				.anyMatch(entry -> entry != null && activityId.equals(entry.activityId) && meetsTier(activity, tier, entry.result));
			if (!completed && !waiting) return true;
		}
		return false;
	}

	private static Long integer(Object value)
	{
		if (!(value instanceof Number)) return null;
		try { return new java.math.BigDecimal(value.toString()).longValueExact(); }
		catch (NumberFormatException | ArithmeticException e) { return null; }
	}

	private static boolean matchesInvocation(AnchorModels.PvmDiaryContractActivity activity, Integer invocation)
	{
		Integer required = activity.invocation;
		if (required == null && "toa-300".equals(activity.id)) required = 300;
		if (required == null && "toa-500".equals(activity.id)) required = 500;
		return required == null || required.equals(invocation);
	}

	private static boolean meetsTarget(AnchorModels.PvmDiaryContractActivity activity, Long result)
	{
		if (activity.tiers == null) return false;
		for (AnchorModels.PvmDiaryTier tier : activity.tiers)
		{
			if (tier != null && meetsTier(activity, tier, result)) return true;
		}
		return false;
	}

	private static boolean meetsTier(AnchorModels.PvmDiaryContractActivity activity, AnchorModels.PvmDiaryTier tier, Long result)
	{
		if ("completion".equals(activity.kind)) return result == null && tier.target == null;
		if (result == null || result <= 0 || tier.target == null || tier.target <= 0) return false;
		if ("time".equals(activity.kind)) return result <= tier.target;
		return "wave".equals(activity.kind) && result >= tier.target;
	}

	private static java.util.Map<String, Object> details(String activityId, String resultKind, Long result,
		Integer teamSize, String source, String sourceId)
	{
		return details(activityId, resultKind, result, teamSize, null, source, sourceId);
	}

	private static java.util.Map<String, Object> details(String activityId, String resultKind, Long result,
		Integer teamSize, Integer invocation, String source, String sourceId)
	{
		java.util.Map<String, Object> details = new java.util.LinkedHashMap<>();
		details.put("activityId", activityId);
		details.put("resultKind", resultKind);
		details.put("result", result);
		details.put("teamSize", teamSize);
		details.put("invocation", invocation);
		details.put("source", source);
		details.put("sourceId", sourceId);
		return details;
	}

	private static String activityId(DiaryCompletion completion, Integer invocation)
	{
		switch (completion.activity)
		{
			case "Fortis Colosseum": return "colosseum";
			case "Inferno": return "inferno";
			case "TzHaar Fight Cave": return "fight-caves";
			case "Corrupted Gauntlet": return "cg";
			case "Chambers of Xeric":
				return coxId("challenge_mode".equals(completion.variant) ? "cm" : "cox", completion.teamSize);
			case "Theatre of Blood":
				return tobId("tob", completion.teamSize);
			case "Theatre of Blood Hard Mode":
				return tobId("hmt", completion.teamSize);
			case "Tombs of Amascut":
			case "Tombs of Amascut Expert Mode":
				if (completion.teamSize != 1) return null;
				if (Integer.valueOf(300).equals(invocation)) return "toa-300";
				return Integer.valueOf(500).equals(invocation) ? "toa-500" : null;
			default: return null;
		}
	}

	private static String coxId(String prefix, int teamSize)
	{
		if (teamSize == 1) return prefix + "-solo";
		if (teamSize == 3) return prefix + "-trio";
		return teamSize == 5 ? prefix + "-five" : null;
	}

	private static String tobId(String prefix, int teamSize)
	{
		if (teamSize == 1) return "tob".equals(prefix) ? "tob-solo" : null;
		if (teamSize == 2) return prefix + "-duo";
		if (teamSize == 3) return prefix + "-trio";
		if (teamSize == 4) return prefix + "-four";
		return teamSize == 5 ? prefix + "-five" : null;
	}
	private AnchorModels.PvmDiaryContractActivity supportedActivity(String id, int teamSize)
	{
		AnchorModels.PvmDiaryContract current = contract;
		if (id == null || current == null || current.activities == null) return null;
		for (AnchorModels.PvmDiaryContractActivity activity : current.activities)
			if (activity != null && id.equals(activity.id) && teamSize == activity.teamSize) return activity;
		return null;
	}
}
