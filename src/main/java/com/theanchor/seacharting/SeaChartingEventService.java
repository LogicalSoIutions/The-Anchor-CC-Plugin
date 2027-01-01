package com.theanchor.seacharting;

import com.google.gson.Gson;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.progress.SeaChart;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import javax.inject.Inject;
import javax.inject.Named;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.client.util.Filepath;

/** Knows the current clan event and delivers finished charts to the website. Does nothing without an event. */
@Slf4j
@Singleton
public class SeaChartingEventService
{
	static final long IDLE_FETCH_MS = 300_000;
	static final long EVENT_FETCH_MS = 60_000;
	static final long EVENT_FETCH_LEAD_MS = 15 * 60_000;
	/** New characters get no event until their first progress sync, so ask more often just after login. */
	static final long LOGIN_MS = 3 * 60_000;
	static final int MAX_BATCH = 50;
	private static final long[] RETRY_MS = {5_000, 15_000, 30_000, 60_000};

	/** CLANMATE: still needed, but this player has already done it and cannot do it again. */
	public enum ChartState { NEEDED, CLANMATE, DONE }

	private final AnchorApiClient api;
	private final Gson gson;
	private final Filepath file;
	private final Executor disk;
	private final LongSupplier clock;
	private final AtomicReference<String> unsaved = new AtomicReference<>();
	private final Object fileLock = new Object();

	private SeaChartingEvent.Saved saved = new SeaChartingEvent.Saved();
	private SeaChartingEvent event;
	private SeaChartingEvent.Player player;
	private boolean loggedIn;
	private boolean loadedSinceLogin;
	private long loginAt;
	private long offset;
	private long lastFetch;
	private boolean fetching;
	private boolean sending;
	private boolean authProblem;
	private int failures;
	private long retryAt;
	private int batchLimit = MAX_BATCH;
	private volatile Map<SeaChart, SeaChartingEvent.Location> chartPositions = Collections.emptyMap();
	private long chartPositionsRetryAt;
	/** Charts reported since the event was first seen, so they show as done before the website says so. */
	private final Set<String> reportedCharts = new HashSet<>();
	/** Charts finished before the website gave an event after login, with this computer's time. */
	private final Map<SeaChart, Long> early = new EnumMap<>(SeaChart.class);

	@Inject
	SeaChartingEventService(AnchorApiClient api, Gson gson, @Named("anchorDirectory") Filepath directory, ScheduledExecutorService executor)
	{
		this(api, gson, directory.joinSegment("sea-charting-event.json"), executor, System::currentTimeMillis);
	}

	SeaChartingEventService(AnchorApiClient api, Gson gson, Filepath file, Executor disk, LongSupplier clock)
	{
		this.api = api;
		this.gson = gson;
		this.file = file;
		this.disk = disk;
		this.clock = clock;
	}

	public void load()
	{
		if (file == null || !file.isFile()) return;
		SeaChartingEvent.Saved read;
		synchronized (fileLock)
		{
			try (Reader reader = file.openReader()) { read = gson.fromJson(reader, SeaChartingEvent.Saved.class); }
			catch (IOException | RuntimeException e)
			{
				log.error("Could not read the saved sea charting reports", e);
				return;
			}
		}
		if (read == null || read.queue == null) return;
		read.queue.removeIf(q -> q == null || q.report == null || q.report.reportId == null || q.player == null);
		synchronized (this) { saved = read; }
	}

	public synchronized void login(String name, String accountHash)
	{
		boolean samePlayer = player != null && player.accountHash.equals(accountHash);
		if (loggedIn && samePlayer) return;
		if (!samePlayer) { event = null; reportedCharts.clear(); }
		early.clear();
		player = new SeaChartingEvent.Player(name, accountHash);
		loggedIn = true;
		loadedSinceLogin = false;
		loginAt = clock.getAsLong();
		lastFetch = 0;
	}

	public synchronized void logout() { loggedIn = false; }

	/** Lets queued reports flow again after the player enters a new connection code. */
	public synchronized void credentialsChanged()
	{
		authProblem = false;
		retryAt = 0;
		lastFetch = 0;
	}

	/** Called about once a second. */
	public synchronized void tick(boolean usable)
	{
		if (!usable) return;
		if (loggedIn && !fetching && fetchDue()) fetch();
		if (!sending) sendIfDue();
		if (loggedIn && event != null) fetchChartPositions();
	}

	/** Positions never change during an event, so one good answer lasts until the plugin restarts. */
	private void fetchChartPositions()
	{
		if (!chartPositions.isEmpty() || clock.getAsLong() < chartPositionsRetryAt) return;
		chartPositionsRetryAt = clock.getAsLong() + IDLE_FETCH_MS;
		api.getSeaChartPositions(result ->
		{
			if (!result.isSuccessful() || result.value == null || result.value.charts == null) return;
			Map<SeaChart, SeaChartingEvent.Location> read = new EnumMap<>(SeaChart.class);
			for (SeaChartingEvent.ChartPosition at : result.value.charts)
			{
				if (at == null || at.chartId == null) continue;
				// The website may know charts from a newer game update.
				try { read.put(SeaChart.valueOf(at.chartId), new SeaChartingEvent.Location(at.x, at.y, at.plane)); }
				catch (IllegalArgumentException e) { log.debug("Unknown sea chart {}", at.chartId); }
			}
			chartPositions = Collections.unmodifiableMap(read);
		});
	}

	public Map<SeaChart, SeaChartingEvent.Location> chartPositions() { return chartPositions; }

	/** Null when the chart does not count or the website has not said what the clan has done. */
	public synchronized ChartState chartState(SeaChart chart, boolean chartedByPlayer)
	{
		if (event == null || event.clan == null || event.clan.completedChartIds == null || !counts(chart)) return null;
		if (event.clan.completedChartIds.contains(chart.name()) || reportedCharts.contains(chart.name())) return ChartState.DONE;
		return chartedByPlayer ? ChartState.CLANMATE : ChartState.NEEDED;
	}

	/** False for charts left out of the event. */
	public synchronized boolean counts(SeaChart chart)
	{
		return event == null || event.excludedChartIds == null || !event.excludedChartIds.contains(chart.name());
	}

	public synchronized SeaChartingEvent event() { return event; }
	public synchronized long now() { return clock.getAsLong() + offset; }
	public synchronized int queued() { return saved.queue.size(); }
	public synchronized boolean hasProblem() { return authProblem || failures > 0; }
	public synchronized boolean hasAuthProblem() { return authProblem; }

	public synchronized boolean isActive() { return loggedIn && event != null && runningAt(now()); }

	/** Null when no event is running. */
	public synchronized String activeEventId() { return isActive() ? event.eventId : null; }

	/** Call when the player finishes a chart. */
	public synchronized void completed(SeaChart chart)
	{
		if (!loggedIn) return;
		if (event == null && (!loadedSinceLogin || clock.getAsLong() - loginAt < LOGIN_MS)) { early.put(chart, clock.getAsLong()); return; }
		report(chart, now());
	}

	private void report(SeaChart chart, long at)
	{
		if (event == null || !runningAt(at)) return;
		SeaChartingEvent.Report report = new SeaChartingEvent.Report();
		report.reportId = UUID.randomUUID().toString();
		report.type = "chart_completed";
		report.occurredAt = Instant.ofEpochMilli(at).toString();
		report.data = Map.of("chartId", chart.name());
		SeaChartingEvent.Queued queued = new SeaChartingEvent.Queued();
		queued.eventId = event.eventId;
		queued.player = player;
		queued.report = report;
		saved.queue.add(queued);
		reportedCharts.add(chart.name());
		log.debug("Sea chart {} finished; report {} queued", chart, report.reportId);
		save();
	}

	private boolean runningAt(long at)
	{
		return !"ended".equals(event.state) && at >= time(event.startsAt) && at < time(event.endsAt);
	}

	/** Milliseconds, or Long.MAX_VALUE so an event with an unreadable time never becomes active. */
	static long time(String value)
	{
		try { return Instant.parse(value).toEpochMilli(); }
		catch (RuntimeException e) { return Long.MAX_VALUE; }
	}

	private boolean fetchDue()
	{
		long now = clock.getAsLong();
		if (lastFetch == 0) return true;
		if (event == null) return now - lastFetch >= (now - loginAt < LOGIN_MS ? EVENT_FETCH_MS : IDLE_FETCH_MS);
		long start = time(event.startsAt), end = time(event.endsAt), serverNow = now + offset, last = lastFetch + offset;
		// Ask again the moment the event starts or ends instead of waiting for the next minute.
		if ((last < start && serverNow >= start) || (last < end && serverNow >= end)) return true;
		boolean near = serverNow >= start - EVENT_FETCH_LEAD_MS && serverNow < end;
		return now - lastFetch >= (near ? EVENT_FETCH_MS : IDLE_FETCH_MS);
	}

	private void fetch()
	{
		fetching = true;
		long started = clock.getAsLong();
		lastFetch = started;
		String account = player.accountHash;
		api.getSeaChartingEvent(account, result -> fetched(account, started, result));
	}

	private synchronized void fetched(String account, long started, AnchorApiClient.ApiResult<SeaChartingEvent.Envelope> result)
	{
		fetching = false;
		if (result.statusCode == 401 || result.statusCode == 403) { authProblem = true; return; }
		boolean missing = result.statusCode == 404;
		if (!missing && (!result.isSuccessful() || result.value == null)) return;
		if (authProblem) { authProblem = false; retryAt = 0; }
		if (player == null || !player.accountHash.equals(account)) return;
		loadedSinceLogin = true;
		if (missing) { event = null; return; }
		long serverTime = time(result.value.serverTime);
		if (serverTime != Long.MAX_VALUE) offset = serverTime - (started + clock.getAsLong()) / 2;
		SeaChartingEvent previous = event;
		event = result.value.event != null && result.value.event.eventId != null ? result.value.event : null;
		if (previous != null && (event == null || !previous.eventId.equals(event.eventId))) reportedCharts.clear();
		if (event == null) return;
		early.forEach((chart, at) -> report(chart, at + offset));
		early.clear();
	}

	private void sendIfDue()
	{
		long now = clock.getAsLong();
		if (saved.queue.isEmpty() || authProblem || now < retryAt) return;
		SeaChartingEvent.Queued head = saved.queue.get(0);
		// Our clock can pass the start before the website agrees. Sending then would return 409 and drop the queue.
		if (event != null && event.eventId.equals(head.eventId) && "scheduled".equals(event.state)) return;

		SeaChartingEvent.ReportRequest request = new SeaChartingEvent.ReportRequest();
		request.eventId = head.eventId;
		request.player = head.player;
		for (SeaChartingEvent.Queued queued : saved.queue)
		{
			if (request.reports.size() >= batchLimit || !queued.eventId.equals(head.eventId)
				|| !queued.player.accountHash.equals(head.player.accountHash)) break;
			request.reports.add(queued.report);
		}
		sending = true;
		api.sendSeaChartingReports(request, result -> sent(request, result));
	}

	private synchronized void sent(SeaChartingEvent.ReportRequest request,
		AnchorApiClient.ApiResult<SeaChartingEvent.ReportResponse> result)
	{
		sending = false;
		if (result.isSuccessful() && result.value != null && result.value.results != null)
		{
			Set<String> handled = new HashSet<>();
			for (SeaChartingEvent.Result item : result.value.results)
			{
				if (item == null || item.reportId == null) continue;
				handled.add(item.reportId);
				if (!"rejected".equals(item.status)) continue;
				log.warn("Sea charting report {} was rejected: {}", item.reportId, item.reason);
				for (SeaChartingEvent.Report report : request.reports)
					if (item.reportId.equals(report.reportId) && report.data != null)
						reportedCharts.remove(report.data.get("chartId"));
			}
			boolean progress = remove(handled);
			if (event != null && event.eventId.equals(request.eventId) && result.value.clan != null)
			{
				if (result.value.clan.completedChartIds == null && event.clan != null)
					result.value.clan.completedChartIds = event.clan.completedChartIds;
				event.clan = result.value.clan;
			}
			if (!progress) { retryLater(); return; }
			failures = 0;
			retryAt = 0;
			batchLimit = Math.min(MAX_BATCH, batchLimit * 2);
			return;
		}
		switch (result.statusCode)
		{
			case 401: case 403:
				authProblem = true;
				return;
			case 409:
				log.warn("The sea charting event is not accepting reports; dropping its queue");
				saved.queue.removeIf(q -> q.eventId.equals(request.eventId)
					&& q.player.accountHash.equals(request.player.accountHash));
				failures = 0;
				lastFetch = 0;
				save();
				return;
			case 422:
				// Usually about the account or the whole request, so the charts must stay queued.
				if (!"invalid_reports".equals(result.error))
				{
					log.warn("The website refused the sea charting reports: {}", result.error);
					retryAt = clock.getAsLong() + RETRY_MS[RETRY_MS.length - 1];
					failures++;
					return;
				}
				// Narrow it down to the bad report instead of losing the others.
				if (request.reports.size() > 1) { batchLimit = request.reports.size() / 2; return; }
				SeaChartingEvent.Report bad = request.reports.get(0);
				log.error("The website could not read sea charting report {}: {}", bad.type, gson.toJson(bad));
				remove(Set.of(bad.reportId));
				return;
			default:
				retryLater();
		}
	}

	private boolean remove(Set<String> ids)
	{
		boolean removed = saved.queue.removeIf(q -> ids.contains(q.report.reportId));
		if (removed) save();
		return removed;
	}

	private void retryLater()
	{
		retryAt = clock.getAsLong() + RETRY_MS[Math.min(failures, RETRY_MS.length - 1)];
		failures++;
	}

	private void save()
	{
		if (file == null) return;
		unsaved.set(gson.toJson(saved));
		disk.execute(() ->
		{
			synchronized (fileLock)
			{
				String json = unsaved.getAndSet(null);
				if (json == null) return;
				try
				{
					file.getParent().createDirectories();
					Filepath temp = file.getParent().joinSegment(file.getFileName() + ".tmp");
					temp.write(json);
					temp.moveTo(file, StandardCopyOption.REPLACE_EXISTING);
				}
				catch (IOException e) { log.error("Could not save the sea charting reports", e); }
			}
		});
	}

	synchronized List<SeaChartingEvent.Queued> queue() { return new ArrayList<>(saved.queue); }
}
