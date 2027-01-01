package com.theanchor;

import java.awt.Color;
import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;

@ConfigGroup(AnchorConfig.GROUP)
public interface AnchorConfig extends Config
{
	String GROUP = "theanchor";

	@ConfigSection(name = "Authentication", description = "Connect The Anchor to Discord", position = 0)
	String AUTH = "authentication";

	@ConfigSection(name = "Evidence", description = "Screenshot and upload behavior", position = 1)
	String EVIDENCE = "evidence";

	@ConfigSection(name = "Appearance", description = "Customize The Anchor side panel", position = 2)
	String APPEARANCE = "appearance";

	@ConfigSection(name = "Event Alerts", description = "Clan event announcements", position = 3)
	String EVENT_ALERTS = "eventAlerts";

	@ConfigSection(name = "Event Overlay", description = "Overlay for active bingo and sea charting events", position = 4)
	String BINGO_OVERLAY = "bingoOverlay";

	@ConfigSection(name = "Clan Chat Relay", description = "Two-way clan chat bridge between OSRS and The Anchor Discord", position = 5)
	String CLAN_CHAT_RELAY = "clanChatRelay";

	@ConfigSection(name = "Clan Wrapped", description = "Local-player-only yearly stats rolled up hourly for Clan Wrapped", position = 6, closedByDefault = true)
	String CLAN_WRAPPED = "clanWrapped";

	@ConfigSection(name = "Testing", description = "Debugging and diagnostics for The Anchor", position = 7)
	String TESTING = "testing";

	@ConfigItem(keyName = "authenticationCode", name = "Authentication code",
		description = "Run /connect in The Anchor Discord and paste the permanent code here",
		section = AUTH, position = 0, secret = true)
	default String authenticationCode() { return ""; }

	@ConfigItem(keyName = "includeSidebar", name = "Include sidebar",
		description = "Include the RuneLite sidebar in evidence screenshots",
		section = EVIDENCE, position = 0)
	default boolean includeSidebar() { return true; }

	@ConfigItem(keyName = "hidePrivateMessages", name = "Hide private messages",
		description = "Temporarily hide split private chat while capturing evidence",
		section = EVIDENCE, position = 1)
	default boolean hidePrivateMessages() { return true; }

	@ConfigItem(keyName = "retentionDays", name = "Evidence retention",
		description = "Days to keep successfully uploaded evidence locally",
		section = EVIDENCE, position = 2)
	default int retentionDays() { return 30; }

	@ConfigItem(keyName = "autoSubmitEnabled", name = "Auto-submit everything",
		description = "Automatically submit all evidence types after upload",
		section = EVIDENCE, position = 3)
	default boolean autoSubmitEnabled() { return true; }

	@ConfigItem(keyName = "animatedBanner", name = "Animated banner",
		description = "Download and cache the animated banner when enabled; show the static banner while loading",
		section = APPEARANCE, position = 0)
	default boolean animatedBanner() { return false; }

	@ConfigItem(keyName = "eventAlerts", name = "Event Alerts",
		description = "Receive new event announcements in game chat",
		section = EVENT_ALERTS, position = 0)
	default boolean eventAlerts() { return true; }

	@ConfigItem(keyName = "eventAlertOverlay", name = "Event Alert Overlay",
		description = "Show new event announcements in an in-game overlay",
		section = EVENT_ALERTS, position = 1)
	default boolean eventAlertOverlay() { return true; }

	@ConfigItem(keyName = "eventAlertDuration", name = "Overlay Duration (s)",
		description = "Duration in seconds to display the overlay when a new alert arrives",
		section = EVENT_ALERTS, position = 2)
	default int eventAlertDuration() { return 15; }

	@ConfigItem(keyName = "eventAlertFlash", name = "Flash Overlay",
		description = "Flash the overlay when an event alert is active",
		section = EVENT_ALERTS, position = 3)
	default boolean eventAlertFlash() { return false; }

	@ConfigItem(keyName = "eventAlertFlashColor", name = "Flash Color",
		description = "Choose the background highlight color when flashing",
		section = EVENT_ALERTS, position = 4)
	default Color eventAlertFlashColor() { return new Color(175, 215, 255, 240); }

	@ConfigItem(keyName = "eventAlertColor", name = "Event Alert Color",
		description = "Choose the color used for event announcements",
		section = EVENT_ALERTS, position = 5)
	default Color eventAlertColor() { return new Color(0, 130, 235); }

	@ConfigItem(keyName = "eventChatOverride", name = "Event Chat Override",
		description = "Replace The Anchor clan chat tag with the sender's team name during Bingo events",
		section = EVENT_ALERTS, position = 6)
	default boolean eventChatOverride() { return true; }

	@ConfigItem(keyName = "bingoOverlayEnabled", name = "Event Overlay",
		description = "Show the overlay for active bingo and sea charting events. During a sea charting event, charts you finish are shared with the clan, with your character name and the time",
		section = BINGO_OVERLAY, position = 0)
	default boolean bingoOverlayEnabled() { return true; }

	@ConfigItem(keyName = "bingoOverlayScreenshotOnly", name = "Screenshot only",
		description = "Show the Bingo overlay only in captured evidence screenshots. Does not affect sea charting events",
		section = BINGO_OVERLAY, position = 2)
	default boolean bingoOverlayScreenshotOnly() { return false; }

	@ConfigItem(keyName = "bingoOverlayTextColor", name = "Text Color",
		description = "Choose the text color used by the active event overlay",
		section = BINGO_OVERLAY, position = 1)
	default Color bingoOverlayTextColor() { return Color.WHITE; }

	@ConfigItem(keyName = "seaChartMarkers", name = "Sea chart markers",
		description = "During a sea charting event, mark nearby charting spots. Green: the clan needs it. Orange: the clan needs it, but you have already done it, so a clanmate must. Grey: the clan has it. Red: the drink teleports you",
		section = BINGO_OVERLAY, position = 3)
	default boolean seaChartMarkers() { return true; }

	@ConfigItem(keyName = "seaChartMapMarkers", name = "Sea charts on world map",
		description = "During a sea charting event, show the charts the clan still needs on the world map. Green: you can do it. Orange: you have already done it, so a clanmate must. Also shows on the Reimagined World Map plugin",
		section = BINGO_OVERLAY, position = 4)
	default boolean seaChartMapMarkers() { return false; }

	@ConfigItem(keyName = "clanChatRelayToDiscord", name = "Relay clan chat to Discord",
		description = "Send The Anchor clan chat messages and broadcasts to The Anchor server for Discord relay",
		section = CLAN_CHAT_RELAY, position = 0)
	default boolean clanChatRelayToDiscord() { return true; }

	@ConfigItem(keyName = "clanChatRelayFromDiscord", name = "Show Discord chat in-game",
		description = "Display messages from The Anchor Discord clan chat bridge inside your in-game Clan Chat tab",
		section = CLAN_CHAT_RELAY, position = 1)
	default boolean clanChatRelayFromDiscord() { return true; }

	@ConfigItem(keyName = "discordChatColor", name = "Discord chat color",
		description = "Text color used for Discord messages displayed in the Clan Chat tab",
		section = CLAN_CHAT_RELAY, position = 2)
	default Color discordChatColor() { return new Color(88, 101, 242); }

	@ConfigItem(keyName = "clanAnnouncements", name = "Clan announcements",
		description = "Show clan milestone announcements, such as a member finishing Radiant Oathplate, in your clan chat",
		section = CLAN_CHAT_RELAY, position = 3)
	default boolean clanAnnouncements() { return true; }

	@ConfigItem(keyName = "wrappedEnabled", name = "Enable Clan Wrapped",
		description = "Collect and upload hourly rolled-up stats for your own character for Clan Wrapped",
		section = CLAN_WRAPPED, position = 0)
	default boolean wrappedEnabled() { return true; }

	@ConfigItem(keyName = "wrappedCombat", name = "Combat & PvM",
		description = "Track deaths, damage dealt/taken, max hits, heals, NPC kills, favorite weapons, and food/potions",
		section = CLAN_WRAPPED, position = 1)
	default boolean wrappedCombat() { return true; }

	@ConfigItem(keyName = "wrappedLoot", name = "Loot & Clues",
		description = "Track total GP looted, top drops, most profitable bosses, clue caskets, and death fees",
		section = CLAN_WRAPPED, position = 2)
	default boolean wrappedLoot() { return true; }

	@ConfigItem(keyName = "wrappedHabits", name = "Playtime & Habits",
		description = "Track active playtime, sessions, time-of-day, favorite regions/worlds, world hops, and tiles walked",
		section = CLAN_WRAPPED, position = 3)
	default boolean wrappedHabits() { return true; }

	@ConfigItem(keyName = "wrappedSkilling", name = "Skilling & Slayer",
		description = "Track slayer tasks/streaks/monsters, post-200M XP, birdhouses, herb patches, farming contracts, and music tracks",
		section = CLAN_WRAPPED, position = 4)
	default boolean wrappedSkilling() { return true; }

	@ConfigItem(keyName = "wrappedClanChat", name = "Own Clan Chat",
		description = "Track only your own clan chat message count and 'gz' count",
		section = CLAN_WRAPPED, position = 5)
	default boolean wrappedClanChat() { return true; }

	@ConfigItem(keyName = "wrappedGeVolume", name = "Grand Exchange Volume (opt-in)",
		description = "Track total GP bought/sold and biggest completed GE trades (disabled by default)",
		section = CLAN_WRAPPED, position = 6)
	default boolean wrappedGeVolume() { return false; }

	@ConfigItem(keyName = "wrappedBankValue", name = "Bank Value Trend (opt-in)",
		description = "Track start, peak, min, and latest bank value when you open your bank (disabled by default)",
		section = CLAN_WRAPPED, position = 7)
	default boolean wrappedBankValue() { return false; }

	@ConfigItem(keyName = "debugRequestJournal", name = "Debug request journal",
		description = "Write detailed API request and response JSONL to the The Anchor debug folder (testing only)",
		section = TESTING, position = 0)
	default boolean debugRequestJournal() { return false; }

	@ConfigItem(keyName = "debugRaidPartyDetection", name = "Clan / raid debug",
		description = "Log party size, clan membership, and raw raid rosters during raids, including The Fractured Archive; no loot required. See RuneLite logs/client.log",
		section = TESTING, position = 1)
	default boolean debugRaidPartyDetection() { return false; }

}
