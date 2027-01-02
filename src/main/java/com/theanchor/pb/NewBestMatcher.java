package com.theanchor.pb;

import com.theanchor.service.BossRegistry;
import com.theanchor.service.PvmChat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds times the game announced as a new personal best, and the boss each belongs to.
 *
 * <p>RuneLite's saved personal bests are not used: it holds a time it cannot place, such as a raid room,
 * and saves it under whichever boss is killed next. Here a time without its own boss's message is dropped.
 */
final class NewBestMatcher
{
	private static final String NEW_BEST = "(?<time>[0-9:]+(?:\\.[0-9]+)?)\\.?\\s*\\(new personal best\\)";
	private static final Pattern KILL_COUNT = Pattern.compile(
		"^Your (?<pre>completion count for |subdued |completed )?(?<boss>.+?) "
			+ "(?<post>(?:(?:kill|harvest|lap|completion|success) )?(?:count )?)is: ?[0-9,]+\\.?$",
		Pattern.CASE_INSENSITIVE);
	/** A kill time that does not name its boss. */
	private static final Pattern UNNAMED = Pattern.compile(
		"^(?:Team size: .+? )?(?:(?:Fight |Lap |Challenge )?Duration:?|Subdued in) ?[0-9:]+(?:\\.[0-9]+)?.*$",
		Pattern.CASE_INSENSITIVE);
	private static final Pattern RAID = Pattern.compile(
		"^(?<raid>Theatre of Blood|Tombs of Amascut)\\b.*(?<!total )completion time: ?" + NEW_BEST,
		Pattern.CASE_INSENSITIVE);
	private static final Pattern CHAMBERS = Pattern.compile(
		"^Congratulations - your raid is complete! Team size: (?<team>.+?) Duration: ?" + NEW_BEST,
		Pattern.CASE_INSENSITIVE);
	private static final Pattern NAMED = Pattern.compile(
		"^(?<activity>Corrupted challenge|Colosseum) duration:? ?" + NEW_BEST, Pattern.CASE_INSENSITIVE);
	private static final Pattern SEPULCHRE = Pattern.compile(
		"^(?:Floor (?<floor>[0-9]) time|Overall time): ?" + NEW_BEST, Pattern.CASE_INSENSITIVE);
	private static final Pattern TIME = Pattern.compile(NEW_BEST, Pattern.CASE_INSENSITIVE);

	/** Most bosses send the kill count, then the time, on one tick. */
	private static final int COUNT_THEN_TIME_TICKS = 1;
	/** Some send the time first. */
	private static final int TIME_THEN_COUNT_TICKS = 5;
	/** A raid's time names the raid, so its count can safely arrive later. */
	private static final int RAID_TICKS = 50;

	private String boss;
	private String bossText;
	private int bossTick;
	private Pending pending;

	void reset()
	{
		boss = null;
		pending = null;
	}

	/** New bests completed by this message, usually none or one. */
	List<NewBest> onMessage(String raw, int tick)
	{
		List<NewBest> found = new ArrayList<>();
		String message = PvmChat.normalizeCompletionMessage(raw);
		Matcher count = KILL_COUNT.matcher(message);
		if (count.matches() && (count.group("pre") != null || !count.group("post").isEmpty()))
		{
			onKillCount(bossName(count.group("boss")), message, tick, found);
			return found;
		}

		List<String> lines = new ArrayList<>();
		for (String line : raw.split("(?i)<br\\s*/?>"))
		{
			String text = PvmChat.normalizeCompletionMessage(line);
			if (!text.isEmpty()) lines.add(text);
		}

		Matcher chambers = CHAMBERS.matcher(message);
		if (chambers.find())
		{
			pend("chambers of xeric", chambers.group("team"), chambers, lines, tick);
			return found;
		}
		// Raid rooms report their own times, which are not boss personal bests.
		boolean room = message.startsWith("Wave '") || message.startsWith("Challenge complete:");
		for (String line : lines)
		{
			Matcher raid = RAID.matcher(line);
			Matcher named = NAMED.matcher(line);
			Matcher sepulchre = SEPULCHRE.matcher(line);
			if (raid.find()) pend(raid.group("raid").toLowerCase(Locale.ROOT), null, raid, lines, tick);
			else if (named.find())
			{
				String activity = "Colosseum".equalsIgnoreCase(named.group("activity")) ? "fortis colosseum" : "corrupted gauntlet";
				add(found, activity, null, seconds(named), lines);
			}
			else if (sepulchre.find())
			{
				String floor = sepulchre.group("floor");
				add(found, "hallowed sepulchre" + (floor == null ? "" : " floor " + floor), null, seconds(sepulchre), lines);
			}
			else if (!room && UNNAMED.matcher(line).matches()) onUnnamedTime(line, lines, tick, found);
		}
		return found;
	}

	private void onKillCount(String name, String text, int tick, List<NewBest> found)
	{
		Pending time = pending;
		if (time != null)
		{
			int age = tick - time.tick;
			boolean fits = time.raid == null
				? age >= 0 && age <= TIME_THEN_COUNT_TICKS && !BossRegistry.isRaid(name)
				: age >= 0 && age <= RAID_TICKS && time.raid.equals(BossRegistry.raidKey(name));
			// Another boss's count means this time's own count is not coming.
			pending = null;
			if (fits)
			{
				List<String> lines = new ArrayList<>();
				lines.add(text);
				lines.addAll(time.text);
				add(found, name, time.team, time.seconds, lines);
				boss = null;
				return;
			}
		}
		boss = name;
		bossText = text;
		bossTick = tick;
	}

	private void onUnnamedTime(String line, List<String> text, int tick, List<NewBest> found)
	{
		String name = boss != null && tick - bossTick >= 0 && tick - bossTick <= COUNT_THEN_TIME_TICKS ? boss : null;
		// Every kill time uses up the count before it, whether or not it is a new best.
		boss = null;
		pending = null;
		Matcher time = TIME.matcher(line);
		if (!time.find()) return;
		if (name == null)
		{
			pend(null, null, time, text, tick);
			return;
		}
		List<String> lines = new ArrayList<>();
		lines.add(bossText);
		lines.addAll(text);
		add(found, name, null, seconds(time), lines);
	}

	private void pend(String raid, String team, Matcher time, List<String> text, int tick)
	{
		Double seconds = seconds(time);
		pending = seconds == null ? null : new Pending(raid, team, seconds, text, tick);
	}

	private static void add(List<NewBest> found, String name, String team, Double seconds, List<String> text)
	{
		if (seconds != null && seconds > 0) found.add(new NewBest(name, team, seconds, text));
	}

	private static Double seconds(Matcher matcher) { return PvmChat.parseTime(matcher.group("time")); }

	private static String bossName(String name)
	{
		String lower = name.replace(":", "").toLowerCase(Locale.ROOT);
		return lower.equals("barrows chest") ? "barrows chests" : lower;
	}

	private static final class Pending
	{
		private final String raid;
		private final String team;
		private final double seconds;
		private final List<String> text;
		private final int tick;

		private Pending(String raid, String team, double seconds, List<String> text, int tick)
		{
			this.raid = raid;
			this.team = team;
			this.seconds = seconds;
			this.text = text;
			this.tick = tick;
		}
	}

	static final class NewBest
	{
		final String boss;
		/** As the game writes it, such as "Solo" or "3 players", or null when the message leaves it out. */
		final String team;
		final double seconds;
		/** The game's own messages, for printing on the screenshot. */
		final List<String> text;

		private NewBest(String boss, String team, double seconds, List<String> text)
		{
			this.boss = boss;
			this.team = team;
			this.seconds = seconds;
			this.text = text;
		}
	}
}
