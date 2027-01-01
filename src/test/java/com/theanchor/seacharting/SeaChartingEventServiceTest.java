package com.theanchor.seacharting;

import com.google.gson.Gson;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.api.AnchorApiClient.ApiResult;
import com.theanchor.progress.SeaChart;
import com.theanchor.seacharting.SeaChartingEventService.ChartState;
import java.io.StringReader;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import net.runelite.client.util.Filepath;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

public class SeaChartingEventServiceTest
{
	private static final long START = Instant.parse("2027-02-06T19:00:00Z").toEpochMilli();
	private static final long END = START + 3 * 3_600_000;
	private static final SeaChart A = SeaChart.SPYGLASS_SHIPYARD, B = SeaChart.GENERIC_CRUNCH_POSTER, C = SeaChart.SPYGLASS_WIZARDS_TOWER;

	private final Gson gson = new Gson();
	private final AnchorApiClient api = mock(AnchorApiClient.class);
	private final List<SeaChartingEvent.ReportRequest> sent = new ArrayList<>();
	private final ArrayDeque<Integer> statuses = new ArrayDeque<>();
	private String badChart;
	private String rejectedChart;
	private String serverState;
	private boolean eventExists = true;
	private int fetches;
	private long now = START - 3_600_000;
	/** How far this computer's clock is behind the website's. */
	private long behind;
	private SeaChartingEventService service;

	@Before public void setUp()
	{
		doAnswer(call ->
		{
			fetches++;
			SeaChartingEvent.Envelope envelope = new SeaChartingEvent.Envelope();
			envelope.serverTime = Instant.ofEpochMilli(now + behind).toString();
			if (eventExists) envelope.event = event();
			AnchorApiClient.ResultCallback<SeaChartingEvent.Envelope> callback = call.getArgument(1);
			callback.complete(ApiResult.ok(200, envelope));
			return null;
		}).when(api).getSeaChartingEvent(any(), any());
		doAnswer(call ->
		{
			SeaChartingEvent.ReportRequest request = call.getArgument(0);
			sent.add(request);
			AnchorApiClient.ResultCallback<SeaChartingEvent.ReportResponse> callback = call.getArgument(1);
			boolean bad = badChart != null && request.reports.stream().anyMatch(r -> badChart.equals(r.data.get("chartId")));
			int status = bad ? 422 : statuses.isEmpty() ? 200 : statuses.remove();
			if (status != 200)
			{
				callback.complete(ApiResult.error(status, bad ? "invalid_reports" : "account_identity_review_required"));
				return null;
			}
			SeaChartingEvent.ReportResponse response = new SeaChartingEvent.ReportResponse();
			response.results = new ArrayList<>();
			for (SeaChartingEvent.Report report : request.reports)
			{
				SeaChartingEvent.Result result = new SeaChartingEvent.Result();
				result.reportId = report.reportId;
				result.status = report.data.get("chartId").equals(rejectedChart) ? "rejected" : "accepted";
				response.results.add(result);
			}
			callback.complete(ApiResult.ok(200, response));
			return null;
		}).when(api).sendSeaChartingReports(any(), any());
		service = new SeaChartingEventService(api, gson, null, Runnable::run, () -> now);
		service.login("Player", "1");
	}

	@Test public void markersFollowTheClan()
	{
		doAnswer(call ->
		{
			AnchorApiClient.ResultCallback<SeaChartingEvent.ChartPositions> callback = call.getArgument(0);
			callback.complete(ApiResult.ok(200, gson.fromJson("{\"charts\":[{\"chartId\":\"SPYGLASS_SHIPYARD\",\"x\":3000,\"y\":3100,"
				+ "\"plane\":0},{\"chartId\":\"FROM_THE_FUTURE\",\"x\":1,\"y\":1,\"plane\":0}]}", SeaChartingEvent.ChartPositions.class)));
			return null;
		}).when(api).getSeaChartPositions(any());
		activate();
		service.tick(true);
		verify(api, times(1)).getSeaChartPositions(any());
		assertEquals("{SPYGLASS_SHIPYARD=3000,3100,0}", service.chartPositions().toString());
		assertNull("Unknown until the website lists the clan's charts", service.chartState(A, false));

		service.event().clan = new SeaChartingEvent.Clan();
		service.event().clan.completedChartIds = List.of(B.name());
		service.event().excludedChartIds = List.of(C.name());
		assertEquals(ChartState.NEEDED, service.chartState(A, false));
		assertEquals(ChartState.CLANMATE, service.chartState(A, true));
		assertEquals(ChartState.DONE, service.chartState(B, false));
		assertNull(service.chartState(C, false));
		service.completed(A);
		assertEquals(ChartState.DONE, service.chartState(A, true));
	}

	@Test public void nothingIsReportedOutsideAnEvent()
	{
		service.tick(true);
		service.completed(A);
		now = END + 1;
		service.tick(true);
		service.completed(A);
		assertEquals(0, service.queued());
		assertTrue(sent.isEmpty());
	}

	@Test public void aChartFinishedBeforeTheWebsiteAnswersKeepsItsTime()
	{
		behind = 30_000;
		now = START + 5_000;
		service.completed(A);
		now += 2_000;
		service.tick(true);
		assertEquals(Instant.ofEpochMilli(START + 35_000).toString(), sent.get(0).reports.get(0).occurredAt);
	}

	@Test public void aNewCharacterKeepsChartsUntilItsFirstSync()
	{
		service.logout();
		now = START + 1_000;
		service.login("New", "2");
		eventExists = false;
		service.tick(true);
		service.completed(A);
		assertEquals(0, service.queued());
		eventExists = true;
		now += 60_000;
		service.tick(true);
		assertEquals(A.name(), sent.get(0).reports.get(0).data.get("chartId"));
		assertEquals("New", sent.get(0).player.name);
	}

	@Test public void withoutAnEventTheWebsiteIsAskedRarely()
	{
		eventExists = false;
		service.tick(true);
		now += 170_000; service.tick(true);
		assertEquals("Every minute just after login", 2, fetches);
		int before = fetches;
		now += 299_000; service.tick(true);
		assertEquals(before, fetches);
		now += 1_000; service.tick(true);
		assertEquals(before + 1, fetches);
	}

	@Test public void reportsWaitUntilTheWebsiteAgreesTheEventStarted()
	{
		now = START - 500;
		service.tick(true);
		serverState = "scheduled";
		now = START + 100;
		service.tick(true);
		service.completed(A);
		service.tick(true);
		assertTrue(sent.isEmpty());
		serverState = null;
		now += 60_000;
		service.tick(true);
		assertEquals(1, sent.size());
		assertEquals(0, service.queued());
	}

	@Test public void retriesKeepTheSameIdAndBackOff()
	{
		activate();
		service.completed(A);
		statuses.add(503);
		statuses.add(0);
		service.tick(true);
		assertTrue(service.hasProblem());
		now += 4_000; service.tick(true);
		assertEquals(1, sent.size());
		now += 1_000; service.tick(true);
		assertEquals(2, sent.size());
		now += 15_000; service.tick(true);
		assertEquals(3, sent.size());
		assertEquals(sent.get(0).reports.get(0).reportId, sent.get(2).reports.get(0).reportId);
		assertFalse(service.hasProblem());
		assertEquals(0, service.queued());
	}

	@Test public void aRejectedReportIsNotRetriedOrShownAsDone()
	{
		activate();
		service.event().clan = new SeaChartingEvent.Clan();
		service.event().clan.completedChartIds = List.of();
		rejectedChart = A.name();
		service.completed(A);
		service.tick(true);
		assertEquals(0, service.queued());
		assertEquals(ChartState.CLANMATE, service.chartState(A, true));
	}

	@Test public void aConflictDropsTheQueueAndRefreshes()
	{
		activate();
		service.completed(A);
		statuses.add(409);
		int before = fetches;
		service.tick(true);
		assertEquals(0, service.queued());
		now += 1_000;
		service.tick(true);
		assertEquals(before + 1, fetches);
	}

	@Test public void authFailureKeepsTheQueueUntilTheConnectionWorks()
	{
		activate();
		service.completed(A);
		statuses.add(401);
		service.tick(true);
		now += 30_000; service.tick(true);
		assertEquals(1, sent.size());
		assertEquals(1, service.queued());
		assertTrue(service.hasAuthProblem());
		service.credentialsChanged();
		service.tick(true);
		assertEquals(0, service.queued());
	}

	@Test public void anAccountProblemKeepsEveryReport()
	{
		activate();
		service.completed(A); service.completed(B);
		statuses.add(422);
		service.tick(true);
		assertEquals(2, service.queued());
		assertTrue(service.hasProblem());
		now += 60_000; service.tick(true);
		assertEquals(0, service.queued());
		assertFalse(service.hasProblem());
	}

	@Test public void oneMalformedReportDoesNotLoseTheOthers()
	{
		activate();
		service.completed(A); service.completed(B); service.completed(C);
		badChart = B.name();
		for (int i = 0; i < 12; i++) { now += 1_000; service.tick(true); }
		assertEquals(0, service.queued());
		badChart = null;
		assertTrue(sent.stream().anyMatch(q -> q.reports.size() == 1 && q.reports.get(0).data.containsValue(C.name())));
	}

	@Test public void queuedReportsAreSentAfterLoggingOut()
	{
		activate();
		service.completed(A);
		service.logout();
		service.completed(B);
		service.tick(true);
		assertEquals(1, sent.get(0).reports.size());
		assertEquals(0, service.queued());
	}

	@Test public void unsentReportsSurviveARestart() throws Exception
	{
		String[] disk = new String[1];
		Filepath file = mock(Filepath.class), temp = mock(Filepath.class);
		when(file.getParent()).thenReturn(file);
		when(file.getFileName()).thenReturn("events.json");
		when(file.joinSegment(any())).thenReturn(temp);
		when(file.isFile()).thenAnswer(call -> disk[0] != null);
		when(file.openReader()).thenAnswer(call -> new StringReader(disk[0]));
		doAnswer(call -> { disk[0] = call.getArgument(0); return null; }).when(temp).write(anyString());
		service = new SeaChartingEventService(api, gson, file, Runnable::run, () -> now);
		service.login("Player", "1");
		activate();
		service.completed(A);
		service = new SeaChartingEventService(api, gson, file, Runnable::run, () -> now);
		service.load();
		service.tick(true);
		assertEquals(A.name(), sent.get(0).reports.get(0).data.get("chartId"));
	}

	private void activate()
	{
		now = START + 1_000;
		service.tick(true);
		assertTrue(service.isActive());
	}

	private SeaChartingEvent event()
	{
		SeaChartingEvent event = new SeaChartingEvent();
		long server = now + behind;
		event.eventId = "event";
		event.startsAt = Instant.ofEpochMilli(START).toString();
		event.endsAt = Instant.ofEpochMilli(END).toString();
		event.state = serverState != null ? serverState : server < START ? "scheduled" : server < END ? "active" : "ended";
		return event;
	}
}
