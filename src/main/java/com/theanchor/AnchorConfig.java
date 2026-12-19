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

	@ConfigSection(name = "Bingo Overlay", description = "Active bingo event overlay", position = 4)
	String BINGO_OVERLAY = "bingoOverlay";

	@ConfigSection(name = "Testing", description = "Debugging and diagnostics for The Anchor", position = 5)
	String TESTING = "testing";

	@ConfigSection(name = "NPC Override", description = "Death reporting for NPC Override", position = 6)
	String NPC_OVERRIDE = "npcOverride";

	@ConfigItem(keyName = "deathTracking", name = "Death Tracking",
		description = "Report your deaths to Anchor. Turning this off pauses queued reports and keeps NPC callouts available.",
		section = NPC_OVERRIDE, position = 0)
	default boolean deathTracking() { return true; }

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
		description = "Animate the side-panel banner; disable to show the static Anchor banner",
		section = APPEARANCE, position = 0)
	default boolean animatedBanner() { return true; }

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

	@ConfigItem(keyName = "bingoOverlayEnabled", name = "Bingo Overlay",
		description = "Show the active bingo event overlay",
		section = BINGO_OVERLAY, position = 0)
	default boolean bingoOverlayEnabled() { return true; }

	@ConfigItem(keyName = "bingoOverlayScreenshotOnly", name = "Screenshot only",
		description = "Show the enabled Bingo overlay only in captured evidence screenshots",
		section = BINGO_OVERLAY, position = 2)
	default boolean bingoOverlayScreenshotOnly() { return false; }

	@ConfigItem(keyName = "bingoOverlayTextColor", name = "Text Color",
		description = "Choose the text color used by the active event overlay",
		section = BINGO_OVERLAY, position = 1)
	default Color bingoOverlayTextColor() { return Color.WHITE; }

	@ConfigItem(keyName = "debugRequestJournal", name = "Debug request journal",
		description = "Write detailed API request and response JSONL to the The Anchor debug folder (testing only)",
		section = TESTING, position = 0)
	default boolean debugRequestJournal() { return false; }

	@ConfigItem(keyName = "debugRaidPartyDetection", name = "Clan / raid debug",
		description = "Log party size, clan membership, and raw raid rosters during raids, including The Fractured Archive; no loot required. See RuneLite logs/client.log",
		section = TESTING, position = 1)
	default boolean debugRaidPartyDetection() { return false; }

}
