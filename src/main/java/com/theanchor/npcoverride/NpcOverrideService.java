package com.theanchor.npcoverride;

import com.google.gson.Gson;
import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Stream;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.Player;
import net.runelite.api.events.ActorDeath;
import net.runelite.api.events.GameTick;
import net.runelite.client.RuneLite;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.eventbus.Subscribe;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Singleton
public class NpcOverrideService
{
	private static final Logger log = LoggerFactory.getLogger(NpcOverrideService.class);
	// Existing installations may still have pending events in this directory.
	private final Path outbox = RuneLite.RUNELITE_DIR.toPath().resolve("the-anchor/death-memes");
	@Inject private Client client;
	@Inject private ClientThread clientThread;
	@Inject private AnchorApiClient api;
	@Inject private AnchorConfig config;
	@Inject private Gson gson;
	@Inject private ScheduledExecutorService executor;
	@Inject private NpcOverrideEncounters encounters;

	private NpcOverrideConfig snapshot;
	private String connection = "";
	private long account;
	private long generation;
	private long refreshSequence;
	private long nextRefresh;
	private long nextDelivery;
	private boolean refreshing;
	private boolean delivering;
	private boolean deathLatched;
	private int lastDeathTick = Integer.MIN_VALUE;

	public void clear()
	{
		generation++;
		snapshot = null;
		connection = "";
		account = 0;
		nextRefresh = 0;
		nextDelivery = 0;
		refreshing = false;
		delivering = false;
		encounters.clear();
	}

	private String configuredConnection()
	{
		String code = config.authenticationCode();
		return code == null ? "" : code.trim();
	}

	NpcOverrideConfig snapshot()
	{
		return account == client.getAccountHash() && connection.equals(configuredConnection()) ? snapshot : null;
	}

	@Subscribe public void onGameTick(GameTick event)
	{
		Player player = client.getLocalPlayer();
		if (client.getGameState() != GameState.LOGGED_IN || player == null || player.getName() == null) return;
		String code = configuredConnection();
		long hash = client.getAccountHash();
		if (!connection.equals(code) || account != hash)
		{
			clear();
			connection = code;
			account = hash;
		}
		if (code.isEmpty() || hash == 0) return;

		boolean tracking = config.deathTracking();
		if (tracking) encounters.observe(player);
		else encounters.clear();
		if (!player.isDead() && client.getTickCount() != lastDeathTick) deathLatched = false;
		long now = System.currentTimeMillis();
		if (!refreshing && now >= nextRefresh) refresh(code);
		if (tracking && snapshot != null && !delivering && now >= nextDelivery) deliver(code, hash);
	}

	private void refresh(String code)
	{
		refreshing = true;
		nextRefresh = System.currentTimeMillis() + 60_000;
		long requestGeneration = generation;
		long requestSequence = ++refreshSequence;
		api.getNpcOverride(code, result -> clientThread.invokeLater(() ->
		{
			if (generation != requestGeneration || refreshSequence != requestSequence) return;
			refreshing = false;
			if (result.statusCode == 401 || result.statusCode == 403) invalidateAuthorization();
			else if (result.isSuccessful() && result.value != null && result.value.version == 1)
				snapshot = result.value;
		}));
	}

	private void invalidateAuthorization()
	{
		refreshSequence++;
		refreshing = false;
		snapshot = null;
		nextRefresh = System.currentTimeMillis() + 60_000;
	}

	@Subscribe public void onActorDeath(ActorDeath event)
	{
		Player player = client.getLocalPlayer();
		if (player == null || event.getActor() != player || deathLatched || lastDeathTick == client.getTickCount()) return;
		deathLatched = true;
		lastDeathTick = client.getTickCount();
		if (!config.deathTracking()) return;
		NpcOverrideConfig current = snapshot();
		if (current == null || player.getName() == null || account == 0) return;
		String key = encounters.activity(player);
		if (key == null || current.activities.stream().noneMatch(activity -> activity.enabled && key.equals(activity.key))) return;

		String id = UUID.randomUUID().toString();
		Map<String, Object> report = new HashMap<>(Map.of(
			"kind", "death", "activityKey", key, "deathId", id, "occurredAt", Instant.now().toString(),
			"player", Map.of("name", player.getName(), "accountHash", Long.toString(account))));
		String encounter = encounters.encounter(key, player);
		if (encounter != null) report.put("encounterKey", encounter);
		String payload = gson.toJson(report);
		Path folder = queue(connection, account);
		executor.execute(() -> persist(folder, id, payload));
	}

	private Path queue(String code, long hash)
	{
		try
		{
			byte[] digest = MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8));
			return outbox.resolve(Base64.getUrlEncoder().withoutPadding().encodeToString(digest)).resolve(Long.toString(hash));
		}
		catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
	}

	private void persist(Path folder, String id, String payload)
	{
		try
		{
			Files.createDirectories(folder);
			Path temp = folder.resolve(id + ".tmp");
			Files.writeString(temp, payload, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, StandardOpenOption.SYNC);
			Files.move(temp, folder.resolve(id + ".json"), StandardCopyOption.ATOMIC_MOVE);
		}
		catch (IOException e) { log.warn("Could not save NPC Override event {}", id, e); }
	}

	private void deliver(String code, long hash)
	{
		delivering = true;
		nextDelivery = System.currentTimeMillis() + 5_000;
		long requestGeneration = generation;
		executor.execute(() ->
		{
			Path folder = queue(code, hash);
			try
			{
				if (Files.isDirectory(folder))
				{
					try (Stream<Path> files = Files.list(folder))
					{
						Path report = files.filter(path -> path.toString().endsWith(".json")).sorted().findFirst().orElse(null);
						if (report != null)
						{
							String payload = Files.readString(report);
							clientThread.invokeLater(() ->
							{
								if (generation == requestGeneration && config.deathTracking() && snapshot() != null)
									submit(code, report, payload, requestGeneration);
								else finishDelivery(requestGeneration, 0);
							});
							return;
						}
					}
				}
			}
			catch (IOException e) { log.warn("Could not read NPC Override outbox", e); }
			clientThread.invokeLater(() -> finishDelivery(requestGeneration, 0));
		});
	}

	private void submit(String code, Path report, String payload, long requestGeneration)
	{
		api.submitNpcOverrideDeath(code, payload, result -> executor.execute(() ->
		{
			int status = result.statusCode;
			Object counted = result.value == null ? null : result.value.get("counted");
			try
			{
				if ((status == 201 && Boolean.TRUE.equals(counted)) || (status == 200 && Boolean.FALSE.equals(counted)))
					Files.deleteIfExists(report);
				else if (status == 409 || (status >= 400 && status < 500 && status != 401 && status != 403 && status != 429))
				{
					Files.move(report, report.resolveSibling(report.getFileName() + ".rejected"), StandardCopyOption.REPLACE_EXISTING);
					log.warn("NPC Override event {} rejected with HTTP {}", report.getFileName(), status);
				}
			}
			catch (IOException e) { log.warn("Could not update NPC Override outbox", e); }
			clientThread.invokeLater(() -> finishDelivery(requestGeneration, status));
		}));
	}

	private void finishDelivery(long requestGeneration, int status)
	{
		if (generation != requestGeneration) return;
		delivering = false;
		if (status == 401 || status == 403) invalidateAuthorization();
	}
}
