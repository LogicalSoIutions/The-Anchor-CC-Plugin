package com.theanchor.service;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.runelite.client.util.Text;

/** Shared chat normalization and duration parsing utilities. */
public final class PvmChat
{
	// Past level 8 the game writes the real level in brackets: "Delve level: 8+ (16) duration: 1:24.60".
	private static final Pattern DOOM_DELVE = Pattern.compile(
		"^Delve level:\\s*(?:8\\+\\s*\\((?<deep>[1-9][0-9]{0,8})\\)|(?<level>[1-9][0-9]{0,8}))\\s+duration:",
		Pattern.CASE_INSENSITIVE);

	private PvmChat() {}

	/** The Doom of Mokhaiotl level a normalized message reports as completed, or null. */
	public static Integer completedDoomDelve(String message)
	{
		Matcher matcher = DOOM_DELVE.matcher(message);
		if (!matcher.find()) return null;
		return Integer.valueOf(matcher.group("deep") != null ? matcher.group("deep") : matcher.group("level"));
	}

	public static String normalizeCompletionMessage(String message)
	{
		// Game messages can use symbolic colour tags as well as <col=...>.
		// These must be removed before matching a duration immediately after ':'.
		String rawMessage = message.replaceAll("(?i)<br\\s*/?>", " ");
		return Text.removeTags(rawMessage).replaceAll("@[A-Za-z][A-Za-z0-9_]*@", "")
			.replace('\u00A0', ' ').replaceAll("\\s+", " ").trim();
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
