package com.theanchor.npcoverride;

import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class NpcOverrideConfig
{
	private static final Pattern PLACEHOLDER = Pattern.compile("\\{(player|count|activity|window|encounters)\\}");

	public int version;
	int windowDays;
	List<Activity> activities = List.of();

	static final class Activity
	{
		String key;
		String name;
		boolean enabled;
		int regionId;
		List<Target> targets;
		List<Standing> standings;
		Map<String, List<Standing>> encounterStandings;
	}

	static final class Target
	{
		String key;
		String name;
		String type;
		List<Integer> gameIds;
		String trigger;
		String encounterKey;
		boolean enabled;
		Map<String, String> lines;
	}

	static final class Standing
	{
		String kind;
		List<String> names;
		int count;
		int rank;
		List<EncounterCount> encounters;
	}

	static final class EncounterCount
	{
		String name;
		int count;
	}

	String render(Activity activity, Standing standing, String template)
	{
		String names = String.join(", ", standing.names);
		String encounters = standing.encounters == null || standing.encounters.isEmpty()
			? "no rooms recorded"
			: standing.encounters.stream().limit(4)
				.map(room -> room.name + " ×" + room.count)
				.collect(Collectors.joining(", "));
		if (standing.encounters != null && standing.encounters.size() > 4)
			encounters += " and " + (standing.encounters.size() - 4) + " more";
		Map<String, String> values = Map.of(
			"player", names,
			"count", Integer.toString(standing.count),
			"activity", activity.name,
			"encounters", encounters,
			"window", "the last " + windowDays + (windowDays == 1 ? " day" : " days"));
		Matcher matcher = PLACEHOLDER.matcher(template);
		StringBuffer line = new StringBuffer();
		while (matcher.find()) matcher.appendReplacement(line, Matcher.quoteReplacement(values.get(matcher.group(1))));
		return matcher.appendTail(line).toString();
	}
}
