package com.theanchor.diary;

import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.*;

public class PvmDiaryContractServiceTest
{
	@Test
	@SuppressWarnings("unchecked")
	public void runsOnceLoadedAndKeepsTheContractWhenARefreshFails() throws Exception
	{
		AnchorApiClient api = mock(AnchorApiClient.class);
		PvmDiaryContractService service = new PvmDiaryContractService();
		Field field = PvmDiaryContractService.class.getDeclaredField("api");
		field.setAccessible(true);
		field.set(service, api);
		Runnable retry = mock(Runnable.class);
		service.refresh(retry);
		ArgumentCaptor<AnchorApiClient.ResultCallback<AnchorModels.PvmDiaryContract>> callback =
			ArgumentCaptor.forClass(AnchorApiClient.ResultCallback.class);
		verify(api).getPvmDiaryContract(callback.capture());
		assertFalse(service.isLoaded());
		verifyNoInteractions(retry);

		AnchorModels.PvmDiaryContract contract = new AnchorModels.PvmDiaryContract();
		contract.catalogueVersion = "1";
		callback.getValue().complete(AnchorApiClient.ApiResult.ok(200, contract));
		assertTrue(service.isLoaded());
		verify(retry).run();

		callback.getValue().complete(AnchorApiClient.ApiResult.error(503, "down"));
		assertTrue(service.isLoaded());
		verify(retry).run();
	}

	@Test
	public void onlyAnUnclaimedTierAddsProgress() throws Exception
	{
		AnchorModels.PvmDiaryContract contract = new AnchorModels.PvmDiaryContract();
		AnchorModels.PvmDiaryContractActivity activity = new AnchorModels.PvmDiaryContractActivity();
		activity.id = "inferno"; activity.kind = "time"; activity.teamSize = 1;
		activity.tiers = List.of(tier("easy", 3000L, false), tier("medium", 2000L, false), tier("hard", 1000L, false));
		contract.activities = List.of(activity);
		PvmDiaryContractService service = new PvmDiaryContractService();
		Field field = PvmDiaryContractService.class.getDeclaredField("contract");
		field.setAccessible(true);
		field.set(service, contract);

		AnchorModels.PvmDiaryStatus status = new AnchorModels.PvmDiaryStatus();
		AnchorModels.PvmDiaryActivity progress = new AnchorModels.PvmDiaryActivity();
		progress.id = "inferno";
		progress.tiers = List.of(tier("easy", 3000L, true), tier("medium", 2000L, false), tier("hard", 1000L, false));
		status.activities = List.of(progress);
		assertTrue(service.addsProgress(run(2500), null));
		assertFalse(service.addsProgress(run(2500), status));
		assertTrue(service.addsProgress(run(1500), status));

		AnchorModels.PvmDiarySubmission waiting = new AnchorModels.PvmDiarySubmission();
		waiting.activityId = "inferno"; waiting.result = 1800L;
		status.pendingSubmissions = List.of(waiting);
		assertFalse(service.addsProgress(run(1500), status));
		assertTrue(service.addsProgress(run(900), status));
	}

	private static Map<String, Object> run(long millis)
	{
		return Map.of("activityId", "inferno", "teamSize", 1, "result", millis);
	}

	private static AnchorModels.PvmDiaryTier tier(String name, Long target, boolean completed)
	{
		AnchorModels.PvmDiaryTier tier = new AnchorModels.PvmDiaryTier();
		tier.tier = name; tier.target = target; tier.completed = completed;
		return tier;
	}
}
