package com.theanchor.api;

import com.google.gson.Gson;
import com.theanchor.AnchorConfig;
import com.theanchor.seacharting.SeaChartingEvent;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import static org.junit.Assert.*;

public class SeaChartingApiTest
{
	private Request request;

	@Test public void aConflictIsNotTreatedAsSuccess() throws Exception
	{
		CompletableFuture<Integer> status = new CompletableFuture<>();
		client(409, "{\"error\":\"not active\"}").sendSeaChartingReports(new SeaChartingEvent.ReportRequest(), result ->
			status.complete(result.isSuccessful() ? -1 : result.statusCode));
		assertEquals(409, (int) status.get(5, TimeUnit.SECONDS));
		assertEquals("/api/runelite/sea-charting-event/reports", request.url().encodedPath());
		assertEquals("Bearer code", request.header("Authorization"));
	}

	@Test public void refusalsExposeTheirCode() throws Exception
	{
		CompletableFuture<String> error = new CompletableFuture<>();
		AnchorApiClient api = client(422, "{\"error\":\"Review needed\",\"code\":\"account_identity_review_required\"}");
		api.sendSeaChartingReports(new SeaChartingEvent.ReportRequest(), result -> error.complete(result.error));
		assertEquals("account_identity_review_required", error.get(5, TimeUnit.SECONDS));
	}

	@Test public void readsTheContractExample() throws Exception
	{
		CompletableFuture<SeaChartingEvent> event = new CompletableFuture<>();
		client(200, "{\"schemaVersion\":1,\"serverTime\":\"2027-02-06T19:20:00Z\",\"event\":{\"eventId\":\"e\",\"name\":\"Clan Sea Charting\","
			+ "\"state\":\"active\",\"startsAt\":\"2027-02-06T19:00:00Z\",\"endsAt\":\"2027-02-06T22:00:00Z\",\"excludedChartIds\":[\"SPYGLASS_CHARTING_TUTOR\"],"
			+ "\"clan\":{\"completedCount\":1,\"requiredCount\":347,\"completedChartIds\":[\"CURRENT_DUCK_LUMBRIDGE_BASIN\"]}}}")
			.getSeaChartingEvent("123", result -> event.complete(result.value.event));
		assertEquals("SPYGLASS_CHARTING_TUTOR", event.get(5, TimeUnit.SECONDS).excludedChartIds.get(0));
		assertEquals(347, event.get().clan.requiredCount);
		assertEquals("CURRENT_DUCK_LUMBRIDGE_BASIN", event.get().clan.completedChartIds.get(0));
		assertEquals("123", request.url().queryParameter("accountHash"));
	}

	private AnchorApiClient client(int code, String body)
	{
		OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain ->
		{
			request = chain.request();
			return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("")
				.body(ResponseBody.create(MediaType.parse("application/json"), body)).build();
		}).build();
		AnchorConfig config = new AnchorConfig() { @Override public String authenticationCode() { return "code"; } };
		return new AnchorApiClient(http, new Gson(), config, "https://example.invalid");
	}
}
