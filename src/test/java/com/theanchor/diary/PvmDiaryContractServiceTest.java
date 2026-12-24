package com.theanchor.diary;

import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.lang.reflect.Field;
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
}
