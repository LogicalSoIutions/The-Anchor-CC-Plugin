package com.theanchor.evidence;

import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.api.AnchorApiClient.ApiResult;
import com.theanchor.diary.PvmDiaryContractService;
import com.theanchor.model.AnchorModels;
import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ScheduledExecutorService;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class EventPipelineTest
{
	private final EventPipeline pipeline = new EventPipeline();
	private final EvidenceStore.Record record = new EvidenceStore.Record();
	private final Queue<Runnable> scheduled = new ArrayDeque<>();
	private final Queue<ApiResult<Map>> submits = new ArrayDeque<>();
	private final AnchorApiClient api = mock(AnchorApiClient.class);

	@Before
	public void setUp() throws Exception
	{
		record.metadata = new AnchorModels.EventEnvelope();
		record.metadata.eventId = "event";
		record.metadata.eventType = "diary";
		record.metadata.details.put("teamSize", 3);
		record.metadata.details.put("autoSubmit", true);
		record.metadata.party = new AnchorModels.Party();
		record.metadata.party.submittedPartySize = 3;
		record.submissionId = "submission";
		record.status = AnchorModels.EventStatus.DRAFT;

		AnchorConfig config = mock(AnchorConfig.class);
		when(config.autoSubmitEnabled()).thenReturn(true);
		EvidenceStore store = mock(EvidenceStore.class);
		when(store.records()).thenReturn(List.of(record));
		when(store.record("event")).thenReturn(record);
		PvmDiaryContractService contract = mock(PvmDiaryContractService.class);
		when(contract.isEligible(any())).thenReturn(true);
		ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
		doAnswer(call -> { ((Runnable) call.getArgument(0)).run(); return null; }).when(executor).execute(any());
		when(executor.schedule(any(Runnable.class), anyLong(), any())).thenAnswer(call -> { scheduled.add(call.getArgument(0)); return null; });
		doAnswer(call -> { callback(call.getArgument(6)).complete(ApiResult.ok(200, Map.of("status", "draft"))); return null; })
			.when(api).updateSubmission(any(), anyInt(), anyInt(), anyInt(), any(), any(), any());
		doAnswer(call -> { callback(call.getArgument(1)).complete(submits.remove()); return null; }).when(api).submit(any(), any());

		inject("config", config);
		inject("store", store);
		inject("diaryContract", contract);
		inject("executor", executor);
		inject("api", api);
	}

	@Test
	public void aDraftIsSubmittedAfterTheWebsiteComesBack()
	{
		submits.add(ApiResult.error(502, "down"));
		submits.add(ApiResult.ok(200, Map.of("status", "submitted")));
		pipeline.retryAll();
		assertEquals(EventPipeline.SUBMIT_RETRY, record.error);
		assertEquals(1, scheduled.size());
		scheduled.remove().run();
		assertEquals(AnchorModels.EventStatus.SUBMITTED, record.status);
		assertNull(record.error);
		assertTrue(scheduled.isEmpty());
	}

	@Test
	public void aDraftTheServerRejectedIsNotRetried()
	{
		submits.add(ApiResult.error(422, "invalid"));
		pipeline.retryAll();
		assertEquals("invalid", record.error);
		assertTrue(scheduled.isEmpty());
		pipeline.retryAll();
		verify(api, times(1)).submit(any(), any());
	}

	@SuppressWarnings("unchecked")
	private static AnchorApiClient.ResultCallback<Map> callback(Object value) { return (AnchorApiClient.ResultCallback<Map>) value; }

	private void inject(String name, Object value) throws Exception
	{
		Field field = EventPipeline.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(pipeline, value);
	}
}
