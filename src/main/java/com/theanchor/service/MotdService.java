package com.theanchor.service;

import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.config.ConfigManager;

/** Polls the staff-written message of the day and remembers how the player dismissed it. */
@Slf4j
@Singleton
public class MotdService
{
	static final long POLL_INTERVAL_MILLIS = Duration.ofMinutes(5).toMillis();
	/** Stored as "motdId|epochMillis" so a new message is never covered by an old mute. */
	static final String MUTE_KEY = "motdMute";

	private final AnchorApiClient api;
	private final AnchorConfig config;
	private final ConfigManager configManager;
	private final Clock clock;
	private final AtomicBoolean requestInFlight = new AtomicBoolean();
	private final AtomicInteger pendingCaptures = new AtomicInteger();
	private final Object stateLock = new Object();
	private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
	private int generation;
	private volatile long nextPollAt;
	private volatile Motd current;
	private volatile String closedId;

	@Inject
	public MotdService(AnchorApiClient api, AnchorConfig config, ConfigManager configManager)
	{
		this(api, config, configManager, Clock.systemDefaultZone());
	}

	public MotdService(AnchorApiClient api, AnchorConfig config, ConfigManager configManager, Clock clock)
	{
		this.api = api;
		this.config = config;
		this.configManager = configManager;
		this.clock = clock;
	}

	/** A validated message. Times are already corrected to this computer's clock. */
	public static final class Motd
	{
		public final String id;
		public final String title;
		public final String message;
		public final Instant startsAt;
		public final Instant endsAt;
		/** Null when the message is not about an event. */
		public final Instant eventStartsAt;

		Motd(String id, String title, String message, Instant startsAt, Instant endsAt, Instant eventStartsAt)
		{
			this.id = id;
			this.title = title;
			this.message = message;
			this.startsAt = startsAt;
			this.endsAt = endsAt;
			this.eventStartsAt = eventStartsAt;
		}
	}

	/** How the player hid the live message. */
	public static final class Dismissal
	{
		/** When the mute ends, or null if the message was closed until logout. */
		public final Instant until;

		Dismissal(Instant until) { this.until = until; }
	}

	/** Called after the message or its dismissal changes, on any thread. */
	public void addListener(Runnable listener) { listeners.add(listener); }
	private void changed() { listeners.forEach(Runnable::run); }

	public void onGameTick()
	{
		if (!config.motdEnabled() || clock.millis() < nextPollAt) return;
		if (!requestInFlight.compareAndSet(false, true)) return;
		nextPollAt = clock.millis() + POLL_INTERVAL_MILLIS;
		final int requestGeneration;
		synchronized (stateLock) { requestGeneration = generation; }
		try
		{
			api.getMotd(result ->
			{
				requestInFlight.set(false);
				// A failed refresh keeps the last message; it still expires at its own end time.
				if (result.isSuccessful() && result.value != null) accept(result.value, requestGeneration);
			});
		}
		catch (RuntimeException e)
		{
			requestInFlight.set(false);
			log.error("Unable to request The Anchor message of the day", e);
		}
	}

	/** Drops the message and polls again as soon as features are active. */
	public void stop()
	{
		synchronized (stateLock)
		{
			generation++;
			current = null;
			nextPollAt = 0;
		}
		changed();
	}

	/** Closing with the X only lasts until the player logs out. */
	public void onLogout()
	{
		stop();
		closedId = null;
	}

	/** The message to draw now, or null when there is none or the player dismissed it. */
	public Motd visible()
	{
		Motd motd = live();
		return motd == null || pendingCaptures.get() > 0 || dismissal(motd) != null ? null : motd;
	}

	/** How the live message was hidden, or null when it is showing or there is none. */
	public Dismissal dismissal()
	{
		Motd motd = live();
		return motd == null ? null : dismissal(motd);
	}

	/** Undoes a mute or close. */
	public void showAgain()
	{
		closedId = null;
		configManager.unsetConfiguration(AnchorConfig.GROUP, MUTE_KEY);
		changed();
	}

	public void close(String id)
	{
		closedId = id;
		changed();
	}

	private Motd live()
	{
		Motd motd = current;
		if (motd == null || !config.motdEnabled()) return null;
		Instant now = clock.instant();
		return now.isBefore(motd.startsAt) || !now.isBefore(motd.endsAt) ? null : motd;
	}

	private Dismissal dismissal(Motd motd)
	{
		Instant mutedUntil = mutedUntil(motd.id);
		if (mutedUntil != null && clock.instant().isBefore(mutedUntil)) return new Dismissal(mutedUntil);
		return motd.id.equals(closedId) ? new Dismissal(null) : null;
	}

	public void muteForDays(String id, int days)
	{
		mute(id, clock.instant().plus(Duration.ofDays(days)));
	}

	/** Mutes until midnight, in the player's time zone, at the start of the event's day. */
	public void muteUntilEventDay(Motd motd)
	{
		if (canMuteUntilEventDay(motd))
			mute(motd.id, eventDay(motd).atStartOfDay(clock.getZone()).toInstant());
	}

	public boolean canMuteUntilEventDay(Motd motd)
	{
		return motd.eventStartsAt != null && today().isBefore(eventDay(motd));
	}

	public LocalDate eventDay(Motd motd) { return motd.eventStartsAt.atZone(clock.getZone()).toLocalDate(); }
	public LocalDate today() { return LocalDate.now(clock); }
	public Clock clock() { return clock; }

	/** Keeps the card out of evidence screenshots, which are taken from the next rendered frame. */
	public void beginCapture() { pendingCaptures.incrementAndGet(); }
	public void endCapture() { pendingCaptures.decrementAndGet(); }

	private void mute(String id, Instant until)
	{
		configManager.setConfiguration(AnchorConfig.GROUP, MUTE_KEY, id + "|" + until.toEpochMilli());
		changed();
	}

	private Instant mutedUntil(String id)
	{
		String stored = configManager.getConfiguration(AnchorConfig.GROUP, MUTE_KEY);
		int split = stored == null ? -1 : stored.lastIndexOf('|');
		if (split < 0 || !stored.substring(0, split).equals(id)) return null;
		try { return Instant.ofEpochMilli(Long.parseLong(stored.substring(split + 1))); }
		catch (NumberFormatException e) { return null; }
	}

	private void accept(AnchorModels.MotdResponse response, int requestGeneration)
	{
		Motd motd = parse(response);
		synchronized (stateLock)
		{
			if (requestGeneration == generation) current = motd;
		}
		changed();
	}

	private Motd parse(AnchorModels.MotdResponse response)
	{
		AnchorModels.Motd raw = response.motd;
		if (raw == null) return null;
		String message = clean(raw.message);
		if (raw.id == null || raw.id.isBlank() || message.isEmpty())
		{
			log.warn("Ignoring a message of the day without an id or message");
			return null;
		}
		try
		{
			// Players' clocks can be wrong, so start and end follow the server's clock.
			Duration skew = response.serverTime == null ? Duration.ZERO
				: Duration.between(Instant.parse(response.serverTime), clock.instant());
			return new Motd(raw.id, clean(raw.title), message,
				Instant.parse(raw.startsAt).plus(skew), Instant.parse(raw.endsAt).plus(skew),
				raw.eventStartsAt == null ? null : Instant.parse(raw.eventStartsAt));
		}
		catch (DateTimeException | NullPointerException e)
		{
			log.warn("Ignoring message of the day {} with invalid times", raw.id, e);
			return null;
		}
	}

	private static String clean(String text)
	{
		return Objects.toString(text, "").replace("\r\n", "\n").replace('\t', ' ')
			.replaceAll("[\\p{Cntrl}&&[^\n]]", "").trim();
	}
}
