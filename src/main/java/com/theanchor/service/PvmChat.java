package com.theanchor.service;

import net.runelite.client.util.Text;

/** Shared chat normalization and duration parsing utilities. */
public final class PvmChat
{
	private PvmChat() {}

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
