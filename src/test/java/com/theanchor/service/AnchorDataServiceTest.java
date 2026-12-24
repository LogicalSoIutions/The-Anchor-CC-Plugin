package com.theanchor.service;

import com.theanchor.api.AnchorApiClient;
import com.theanchor.api.AnchorApiClient.ApiResult;
import com.theanchor.model.AnchorModels;
import java.lang.reflect.Field;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class AnchorDataServiceTest
{
	private final AnchorDataService data = new AnchorDataService();
	private ApiResult<AnchorModels.Profile> response;

	@Before
	public void setUp() throws Exception
	{
		AnchorApiClient api = mock(AnchorApiClient.class);
		inject("api", api);
		inject("images", mock(ImageCache.class));
		inject("rules", mock(RulesService.class));
		doAnswer(call ->
		{
			AnchorApiClient.ResultCallback<AnchorModels.Profile> callback = call.getArgument(1);
			callback.complete(response);
			return null;
		}).when(api).getProfile(any(), any());
	}

	@Test
	public void aWebsiteRestartDoesNotTurnTheFeaturesOff()
	{
		refresh("Player", member());
		assertTrue(data.isCurrentPlayerClanMember());

		refresh("Player", ApiResult.error(502, "down"));
		assertTrue(data.isCurrentPlayerClanMember());
		assertTrue(data.isProfileUnavailable());

		refresh("Player", member());
		assertFalse(data.isProfileUnavailable());
	}

	@Test
	public void onlyTemporaryFailuresAskForARetry()
	{
		refresh("Player", ApiResult.error(0, "Network unavailable"));
		assertFalse(data.isCurrentPlayerClanMember());
		assertTrue(data.isProfileUnavailable());

		refresh("Player", member());
		refresh("Player", ApiResult.error(404, "missing"));
		assertFalse(data.isCurrentPlayerClanMember());
		assertFalse(data.isProfileUnavailable());
	}

	@Test
	public void membershipNeverCarriesOverToAnotherAccount()
	{
		refresh("Player", member());
		refresh("Someone", ApiResult.error(502, "down"));
		assertFalse(data.isCurrentPlayerClanMember());
	}

	private void refresh(String name, ApiResult<AnchorModels.Profile> result)
	{
		response = result;
		data.refresh(name);
	}

	private static ApiResult<AnchorModels.Profile> member()
	{
		AnchorModels.Profile profile = mock(AnchorModels.Profile.class);
		try
		{
			Field field = AnchorModels.Profile.class.getField("member");
			field.set(profile, mock(field.getType()));
		}
		catch (ReflectiveOperationException e) { throw new AssertionError(e); }
		return ApiResult.ok(200, profile);
	}

	private void inject(String name, Object value) throws Exception
	{
		Field field = AnchorDataService.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(data, value);
	}
}
