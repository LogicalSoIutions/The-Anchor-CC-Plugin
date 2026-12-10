package com.theanchor.service;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.runelite.client.util.Text;

/** Parses game chat used by both completion capture and personal-best sync. */
public final class PvmChat
{
	private static final Pattern SPECIAL_ACTIVITY_KILL_COUNT = Pattern.compile(
		"^Your (?<boss>TzTok-Jad|TzKal-Zuk|Sol Heredit|(?:The )?Corrupted Gauntlet|Gauntlet) "
			+ "(?:kill |completion )?count is: [0-9,]+\\.?$", Pattern.CASE_INSENSITIVE);
	private static final Pattern SPECIAL_ACTIVITY_COMPLETION = Pattern.compile(
		"^(?:Congratulations!?\\s*)?(?:You have )?(?:completed|defeated|killed) (?:the )?"
			+ "(?<boss>Fortis Colosseum|Colosseum|Inferno|TzKal-Zuk|TzHaar Fight Cave|Fight Caves|"
			+ "The Corrupted Gauntlet|Corrupted Gauntlet|Gauntlet|Sol Heredit|TzTok-Jad)\\.?$", Pattern.CASE_INSENSITIVE);
	public static final Pattern ARCHIVE_COMPLETION = Pattern.compile(
		"^(?:The )?Fractured Archive: Total completion time: (?<time>[0-9:]+(?:\\.[0-9]+)?)"
			+ "(?: \\(new personal best\\)|\\. Personal best: (?<best>[0-9:]+(?:\\.[0-9]+)?))\\.?$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern OBSERVED_ACTIVITY_DURATION = Pattern.compile(
		"(?:Fight |Challenge |Corrupted challenge |Colosseum )?duration:?\\s*(?<time>[0-9:]+(?:\\.[0-9]+)?)"
			+ "(?:\\.\\s*Personal best:\\s*[0-9:]+(?:\\.[0-9]+)?\\.?|\\.?\\s*\\(new personal best\\)\\.?|\\.?$)",
		Pattern.CASE_INSENSITIVE);

	private PvmChat() {}

	public static boolean isStandaloneDuration(String message)
	{
		return message.regionMatches(true, 0, "Duration:", 0, "Duration:".length())
			&& OBSERVED_ACTIVITY_DURATION.matcher(message).matches();
	}

	public static String specialActivityFromKillCount(String message)
	{
		if (message == null) return null;
		Matcher matcher = SPECIAL_ACTIVITY_KILL_COUNT.matcher(message.trim());
		if (!matcher.matches()) return null;
		String boss = matcher.group("boss");
		if (boss.equalsIgnoreCase("TzTok-Jad")) return "TzHaar Fight Cave";
		if (boss.equalsIgnoreCase("TzKal-Zuk")) return "Inferno";
		if (boss.equalsIgnoreCase("Sol Heredit")) return "Fortis Colosseum";
		return boss.toLowerCase(Locale.ROOT).contains("corrupted") ? "Corrupted Gauntlet" : "Gauntlet";
	}

	public static String normalizeCompletionMessage(String message)
	{
		// Game messages can use symbolic colour tags as well as <col=...>.
		// These must be removed before matching a duration immediately after ':'.
		String rawMessage = message.replaceAll("(?i)<br\\s*/?>", " ");
		return Text.removeTags(rawMessage).replaceAll("@[A-Za-z][A-Za-z0-9_]*@", "")
			.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
	}

	public static String specialActivityFromCompletion(String message)
	{
		if (message == null) return null;
		Matcher matcher = SPECIAL_ACTIVITY_COMPLETION.matcher(message.trim());
		if (!matcher.matches()) return null;
		String boss = matcher.group("boss");
		if (boss.equalsIgnoreCase("TzTok-Jad") || boss.equalsIgnoreCase("Fight Caves")
			|| boss.equalsIgnoreCase("TzHaar Fight Cave")) return "TzHaar Fight Cave";
		if (boss.equalsIgnoreCase("TzKal-Zuk") || boss.equalsIgnoreCase("Inferno")) return "Inferno";
		if (boss.equalsIgnoreCase("Sol Heredit") || boss.equalsIgnoreCase("Colosseum")
			|| boss.equalsIgnoreCase("Fortis Colosseum")) return "Fortis Colosseum";
		return boss.toLowerCase(Locale.ROOT).contains("corrupted") ? "Corrupted Gauntlet" : "Gauntlet";
	}

	public static Double observedActivityDuration(String message)
	{
		if (message == null) return null;
		// Intermediate Colosseum wave times are not completed activity results.
		if (message.matches("(?i)^Wave [0-9]+ completed!.*")) return null;
		Matcher matcher = OBSERVED_ACTIVITY_DURATION.matcher(message.trim());
		return matcher.find() ? parseTime(matcher.group("time")) : null;
	}

	public static Double parseTime(String value)
	{
		try
		{
			String[] parts = value.split(":");
			if (parts.length == 2) return Integer.parseInt(parts[0]) * 60 + Double.parseDouble(parts[1]);
			if (parts.length == 3)
				return Integer.parseInt(parts[0]) * 3600 + Integer.parseInt(parts[1]) * 60 + Double.parseDouble(parts[2]);
			return Double.parseDouble(value);
		}
		catch (NumberFormatException e)
		{
			return null;
		}
	}
}
