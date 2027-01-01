/*
 * Portions adapted from the Llama Club and PB Tracker Sync plugins.
 * See LICENSES/llama-LICENSE.txt and LICENSES/pb-tracker-sync-LICENSE.txt.
 */
package com.theanchor;

import com.google.inject.Provides;
import com.theanchor.diary.PvmDiaryCaptureService;
import com.theanchor.diary.PvmDiaryContractService;
import com.theanchor.evidence.EventPipeline;
import com.theanchor.evidence.EvidenceStore;
import com.theanchor.collection.CollectionLogSyncService;
import com.theanchor.events.CollectionItemResolver;
import com.theanchor.events.CollectionLogEventListener;
import com.theanchor.events.CombatTierEventListener;
import com.theanchor.events.LootEventListener;
import com.theanchor.events.WeaponCreationEventListener;
import com.theanchor.events.PetEventListener;
import com.theanchor.events.RewardObservations;
import com.theanchor.pb.PersonalBestService;
import com.theanchor.progress.PlayerProgressService;
import com.theanchor.seacharting.SeaChartingEventService;
import com.theanchor.seacharting.SeaChartingEventTracker;
import com.theanchor.ui.SeaChartMapMarkers;
import com.theanchor.ui.SeaChartMarkerOverlay;
import com.theanchor.ui.SeaChartingEventOverlay;
import com.theanchor.service.AnchorDataService;
import com.theanchor.service.BingoService;
import com.theanchor.service.ClanChatRelayService;
import com.theanchor.service.EventAlertService;
import com.theanchor.service.ImageCache;
import com.theanchor.service.PartyTracker;
import com.theanchor.ui.AnchorPanel;
import com.theanchor.ui.BingoEventOverlay;
import com.theanchor.ui.CollectionLogSyncOverlay;
import com.theanchor.ui.CollectionLogAutoSync;
import com.theanchor.ui.CollectionLogRefreshButton;
import com.theanchor.ui.ClanWorldSorter;
import com.theanchor.ui.ClanMemberNotes;
import com.theanchor.ui.ClanChatTeamTags;
import com.theanchor.ui.EventAlertOverlay;
import com.theanchor.wrapped.WrappedTrackerService;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.ScriptPostFired;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.util.Filepath;

@Slf4j
@PluginDescriptor(
	name = "The Anchor",
	internalName = "the-anchor-cc",
	legacyDataDirectory = "the-anchor",
	description = "The Anchor clan dashboard, evidence capture, loot submissions, and PB sync",
	tags = {"clan", "loot", "pvm", "personal best", "collection log", "pet"}
)
public class AnchorPlugin extends Plugin
{
	static final long PROFILE_AND_COMPETITIONS_REFRESH_MINUTES = 15;
	static final long PLAYER_PROGRESS_REFRESH_MINUTES = 30;
	static final long RECOVERY_MINUTES = 1;

	@Inject private Client client;
	@Inject private ClientToolbar toolbar;
	@Inject private EventBus eventBus;
	@Inject private ScheduledExecutorService executor;
	@Inject private ClientThread clientThread;
	@Inject private OverlayManager overlayManager;
	@Inject private AnchorConfig config;
	@Inject private ConfigManager configManager;
	@Inject private AnchorPanel panel;
	@Inject private AnchorDataService data;
	@Inject private BingoService bingo;
	@Inject private RewardObservations rewardObservations;
	@Inject private EvidenceStore evidence;
	@Inject private EventPipeline pipeline;
	@Inject private ImageCache imageCache;
	@Inject private PersonalBestService pbs;
	@Inject private PvmDiaryCaptureService diaryCapture;
	@Inject private PvmDiaryContractService diaryContract;
	@Inject private PlayerProgressService progress;
	@Inject private SeaChartingEventService seaChartingEvent;
	@Inject private SeaChartingEventTracker seaChartingTracker;
	@Inject private SeaChartingEventOverlay seaChartingOverlay;
	@Inject private SeaChartMarkerOverlay seaChartMarkers;
	@Inject private SeaChartMapMarkers seaChartMapMarkers;
	@Inject private CollectionLogSyncService collectionLogSync;
	@Inject private CollectionLogSyncOverlay collectionLogSyncOverlay;
	@Inject private CollectionLogAutoSync collectionLogAutoSync;
	@Inject private CollectionLogRefreshButton collectionLogRefreshButton;
	@Inject private ClanWorldSorter clanWorldSorter;
	@Inject private ClanMemberNotes clanMemberNotes;
	@Inject private ClanChatTeamTags clanChatTeamTags;
	@Inject private ClanChatRelayService clanChatRelay;
	@Inject private EventAlertService eventAlerts;
	@Inject private EventAlertOverlay eventAlertOverlay;
	@Inject private BingoEventOverlay bingoEventOverlay;
	@Inject private PartyTracker parties;
	@Inject private LootEventListener loot;
	@Inject private WeaponCreationEventListener weaponCreation;
	@Inject private CollectionLogEventListener collectionLog;
	@Inject private PetEventListener pets;
	@Inject private CollectionItemResolver collectionItems;
	@Inject private CombatTierEventListener combatTiers;
	@Inject private WrappedTrackerService wrappedTracker;
	private NavigationButton navigation;
	private ScheduledFuture<?> refreshTask;
	private ScheduledFuture<?> progressTask;
	private ScheduledFuture<?> recoveryTask;
	private ScheduledFuture<?> seaChartingTask;
	private List<Object> registered;
	private volatile boolean featuresActive;
	private String firstConnectionSyncedAccount;
	private String activePlayerName;
	private final Runnable connectionListener = () -> clientThread.invokeLater(this::updateFeatureActivation);

	@Provides AnchorConfig provideConfig(ConfigManager manager) { return manager.getConfig(AnchorConfig.class); }

	@Provides
	@Singleton
	@Named("anchorDirectory")
	Filepath provideDataDirectory() throws IOException
	{
		return getPluginDirectory();
	}

	@Override protected void startUp()
	{
		eventBus.register(clanWorldSorter);
		eventBus.register(clanMemberNotes);
		seaChartingEvent.load();
		seaChartingTracker.startUp();
		eventBus.register(seaChartingTracker);
		overlayManager.add(seaChartingOverlay);
		overlayManager.add(seaChartMarkers);
		eventBus.register(seaChartMapMarkers);
		overlayManager.add(clanMemberNotes);
		clientThread.invokeLater(clanWorldSorter::refresh);
		navigation = NavigationButton.builder().tooltip("The Anchor").icon(loadIcon()).priority(5).panel(panel).build(); toolbar.addNavigation(navigation);
		overlayManager.add(collectionLogSyncOverlay);
		overlayManager.add(eventAlertOverlay);
		overlayManager.add(bingoEventOverlay);
		registered = Arrays.asList(parties, loot, weaponCreation, collectionLog, collectionLogSync, pets, combatTiers, pbs, diaryCapture, rewardObservations, wrappedTracker);
		wrappedTracker.startUp();
		data.addListener(connectionListener);
		data.validate();
		executor.execute(() -> evidence.pruneUploaded(config.retentionDays()));
		if (client.getGameState() == GameState.LOGGED_IN) onLoggedIn();
		refreshTask = executor.scheduleAtFixedRate(this::runScheduledRefresh,
			PROFILE_AND_COMPETITIONS_REFRESH_MINUTES,
			PROFILE_AND_COMPETITIONS_REFRESH_MINUTES,
			TimeUnit.MINUTES);
		progressTask = executor.scheduleAtFixedRate(this::runScheduledProgressSync,
			PLAYER_PROGRESS_REFRESH_MINUTES,
			PLAYER_PROGRESS_REFRESH_MINUTES,
			TimeUnit.MINUTES);
		seaChartingTask = executor.scheduleWithFixedDelay(this::runSeaChartingEvent, 1, 1, TimeUnit.SECONDS);
		recoveryTask = executor.scheduleAtFixedRate(this::runRecovery, RECOVERY_MINUTES, RECOVERY_MINUTES, TimeUnit.MINUTES);
	}

	@Override protected void shutDown()
	{
		eventBus.unregister(clanWorldSorter);
		eventBus.unregister(clanMemberNotes);
		eventBus.unregister(seaChartingTracker);
		seaChartingTracker.shutDown();
		overlayManager.remove(seaChartingOverlay);
		overlayManager.remove(seaChartMarkers);
		eventBus.unregister(seaChartMapMarkers);
		seaChartMapMarkers.clear();
		if (seaChartingTask != null) { seaChartingTask.cancel(false); seaChartingTask = null; }
		overlayManager.remove(clanMemberNotes);
		clientThread.invokeLater(clanWorldSorter::shutDown);
		if (refreshTask != null) { refreshTask.cancel(false); refreshTask = null; }
		if (progressTask != null) { progressTask.cancel(false); progressTask = null; }
		if (recoveryTask != null) { recoveryTask.cancel(false); recoveryTask = null; }
		deactivateFeatures();
		wrappedTracker.shutDown();
		registered = null;
		data.removeListener(connectionListener);
		if (navigation != null) { toolbar.removeNavigation(navigation); navigation = null; }
		overlayManager.remove(collectionLogSyncOverlay);
		overlayManager.remove(eventAlertOverlay);
		overlayManager.remove(bingoEventOverlay);
		eventAlerts.resetStateForWorldHopOrLogin();
		clanChatRelay.resetState();
		bingo.clear();
		activePlayerName = null;
		firstConnectionSyncedAccount = null;
		data.loggedOut();
	}

	@Subscribe public void onGameStateChanged(GameStateChanged event)
	{
		if (event.getGameState() == GameState.LOGIN_SCREEN
			|| event.getGameState() == GameState.HOPPING
			|| event.getGameState() == GameState.CONNECTION_LOST)
		{
			eventAlerts.resetStateForWorldHopOrLogin();
			clanChatRelay.resetState();
			clanChatTeamTags.reset();
		}
		if (event.getGameState() == GameState.LOGGED_IN) tryOnLoggedIn();
		else if (event.getGameState() == GameState.LOGIN_SCREEN)
		{
			deactivateFeatures();
			activePlayerName = null;
			firstConnectionSyncedAccount = null;
			bingo.clear();
			data.loggedOut();
		}
	}

	@Subscribe public void onGameTick(GameTick event)
	{
		parties.debugRaidTick(featuresActive);
		tryOnLoggedIn();
		if (featuresActive)
		{
			eventAlerts.onGameTick();
			clanChatRelay.onGameTick();
			clanChatTeamTags.onGameTick();
		}
	}

	@Subscribe public void onChatMessage(ChatMessage event)
	{
		if (featuresActive)
		{
			clanChatRelay.onChatMessage(event);
			clanChatTeamTags.onChatMessage(event.getMessageNode());
		}
	}

	@Subscribe public void onScriptPostFired(ScriptPostFired event)
	{
		clanChatRelay.onScriptPostFired(event);
	}

	@Subscribe public void onConfigChanged(ConfigChanged event)
	{
		if (!AnchorConfig.GROUP.equals(event.getGroup())) return;
		switch (event.getKey())
		{
			case "authenticationCode": firstConnectionSyncedAccount = null; clanChatRelay.resetState(); data.validate(); seaChartingEvent.credentialsChanged(); updateFeatureActivation(); break;
			case "animatedBanner": panel.refreshBanner(); break;
			case "eventAlerts": eventAlerts.resetStateForWorldHopOrLogin(); break;
			case "clanChatRelayFromDiscord": clanChatRelay.resetState(); break;
			case "eventChatOverride": clientThread.invoke(clanChatTeamTags::reset); break;
			case "refreshProfile": if (Boolean.parseBoolean(event.getNewValue())) { refreshCurrentPlayer(); resetAction(event.getKey()); } break;
			case "retryOutbox": if (Boolean.parseBoolean(event.getNewValue())) { if (featuresActive) pipeline.retryAll(); resetAction(event.getKey()); } break;
			case "clearImageCache": if (Boolean.parseBoolean(event.getNewValue())) { imageCache.clear(); refreshCurrentPlayer(); resetAction(event.getKey()); } break;
			default: break;
		}
	}

	/** Keeps legacy action config items usable without leaving a checked state behind. */
	private void resetAction(String key) { configManager.setConfiguration(AnchorConfig.GROUP, key, false); }

	private void onLoggedIn() { tryOnLoggedIn(); }
	private void tryOnLoggedIn()
	{
		if (client.getGameState() != GameState.LOGGED_IN) return;
		String name = currentName();
		if (name == null || name.isBlank()) return;
		if (name.equals(activePlayerName)) { updateFeatureActivation(); return; }
		activePlayerName = name;
		firstConnectionSyncedAccount = null;
		data.refresh(name);
		updateFeatureActivation();
	}

	private void updateFeatureActivation()
	{
		// Region loading can temporarily remove the local player. Preserve feature
		// subscriptions and raid state through that transition; login/hop still reset normally.
		if (client.getGameState() == GameState.LOADING) return;
		String name = currentName();
		if (client.getGameState() == GameState.LOGGED_IN && (name == null || name.isBlank())) return;
		boolean shouldBeActive = client.getGameState() == GameState.LOGGED_IN
			&& name != null && !name.isBlank()
			&& data.connection() == AnchorDataService.Connection.CONNECTED
			&& data.isCurrentPlayerClanMember();
		if (!shouldBeActive)
		{
			deactivateFeatures();
			return;
		}
		if (!featuresActive)
		{
			featuresActive = true;
			weaponCreation.reset();
			for (Object listener : registered) eventBus.register(listener);
			collectionLogAutoSync.startUp();
			collectionLogRefreshButton.startUp();
			clientThread.invokeLater(collectionItems::prepare);
			bingo.refresh();
			pbs.onLogin();
			diaryCapture.onLogin();
			wrappedTracker.onActivated(name, client.getAccountHash());
			pipeline.retryAll();
			pipeline.refreshStatuses(name);
			if ("false".equals(configManager.getConfiguration("runelite", "loottrackerplugin")))
				clientThread.invokeLater(() -> client.addChatMessage(ChatMessageType.CONSOLE, "The Anchor",
					"Turn on RuneLite's Loot Tracker plugin so The Anchor can submit your loot.", "The Anchor"));
		}
		syncFirstConnectionData();
	}

	private void deactivateFeatures()
	{
		if (!featuresActive) return;
		featuresActive = false;
		wrappedTracker.onDeactivated(client.getGameState() == GameState.LOGIN_SCREEN);
		clientThread.invoke(() -> {
			clanChatTeamTags.reset();
			rewardObservations.reset();
		});
		weaponCreation.reset();
		if (registered != null) for (Object listener : registered) eventBus.unregister(listener);
		collectionLogRefreshButton.shutDown();
		collectionLogAutoSync.shutDown();
		firstConnectionSyncedAccount = null;
		eventAlerts.resetStateForWorldHopOrLogin();
		clanChatRelay.resetState();
		bingo.clear();
	}

	private void syncFirstConnectionData()
	{
		if (!featuresActive || !data.isCurrentPlayerClanMember()
			|| data.connection() != AnchorDataService.Connection.CONNECTED
			|| client.getGameState() != GameState.LOGGED_IN || client.getLocalPlayer() == null) return;
		String account = Long.toString(client.getAccountHash());
		if ("0".equals(account)) return;
		if (account.equals(firstConnectionSyncedAccount)) return;
		firstConnectionSyncedAccount = account;
		clientThread.invokeLater(progress::syncAll);
		collectionLogSync.retryPending();
		executor.execute(() -> pbs.syncAll(true));
	}
	private void refreshCurrentPlayer()
	{
		String name = currentName();
		if (name == null || name.isBlank()) return;
		data.refresh(name);
		if (featuresActive) { bingo.refresh(); diaryContract.refresh(); pipeline.refreshStatuses(name); }
	}
	private void runScheduledRefresh()
	{
		try
		{
			refreshCurrentPlayer();
			data.refreshLeaderboards();
		}
		catch (RuntimeException e) { log.error("Unable to refresh Anchor data", e); }
	}
	/** Sends nothing unless an earlier request failed, so a website restart cannot leave the plugin off. */
	private void runRecovery()
	{
		try
		{
			if (data.connection() == AnchorDataService.Connection.UNAVAILABLE) data.validate();
			if (data.isProfileUnavailable()) refreshCurrentPlayer();
			if (featuresActive && !diaryContract.isLoaded()) diaryContract.refresh(pipeline::retryAll);
		}
		catch (RuntimeException e) { log.error("Unable to reconnect to The Anchor", e); }
	}
	private void runSeaChartingEvent()
	{
		try
		{
			AnchorDataService.Connection connection = data.connection();
			seaChartingEvent.tick(connection != AnchorDataService.Connection.NOT_CONFIGURED
				&& connection != AnchorDataService.Connection.INVALID);
		}
		// An uncaught exception would silently cancel this task for the rest of the session.
		catch (RuntimeException e) { log.error("Unable to update the sea charting event", e); }
	}
	private void runScheduledProgressSync()
	{
		if (!featuresActive) return;
		try { clientThread.invokeLater(progress::syncAll); }
		catch (RuntimeException e) { log.error("Unable to schedule Anchor player progress sync", e); }
	}
	private String currentName() { return client.getLocalPlayer() == null ? null : client.getLocalPlayer().getName(); }

	private BufferedImage loadIcon()
	{
		BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
		Graphics2D g = image.createGraphics();
		g.setColor(new Color(28, 38, 52));
		g.fillOval(0, 0, 16, 16);
		g.setColor(new Color(207, 164, 76));
		g.drawLine(8, 2, 8, 13);
		g.drawArc(3, 7, 10, 7, 180, 180);
		g.dispose();
		return image;
	}
}
