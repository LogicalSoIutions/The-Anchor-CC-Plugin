package com.theanchor.service;

import com.theanchor.AnchorConfig;
import com.theanchor.api.AnchorApiClient;
import com.theanchor.api.AnchorApiClient.ApiResult;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.AnchorDataService.Connection;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class AnchorDataServiceTest
{
	private final AnchorDataService data = new AnchorDataService();
	private ApiResult<AnchorModels.Profile> response;
	private final List<AnchorApiClient.ResultCallback<Map>> sessionChecks = new ArrayList<>();
	private String code = "good";

	@Before
	public void setUp() throws Exception
	{
		AnchorApiClient api = mock(AnchorApiClient.class);
		inject("api", api);
		doAnswer(call -> sessionChecks.add(call.getArgument(0))).when(api).validateSession(any());
		inject("config", new AnchorConfig() { @Override public String authenticationCode() { return code; } });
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

	@Test
	public void aRejectedCodeIsRetriedLessOftenUntilItWorks()
	{
		data.validate();
		answer(401);
		assertEquals(Connection.INVALID, data.connection());

		List<Integer> retriedAt = new ArrayList<>();
		for (int minute = 1; minute <= 40; minute++)
		{
			int before = sessionChecks.size();
			data.retryConnection();
			if (sessionChecks.size() == before) continue;
			retriedAt.add(minute);
			assertEquals("still shown as rejected while checking", Connection.INVALID, data.connection());
			answer(minute == 38 ? 200 : 403);
		}
		assertEquals(List.of(1, 3, 8, 23, 38), retriedAt);
		assertEquals(Connection.CONNECTED, data.connection());
	}

	@Test
	public void outagesAreRetriedEveryMinute()
	{
		data.validate();
		answer(503);
		for (int minute = 1; minute <= 5; minute++)
		{
			data.retryConnection();
			assertEquals(1 + minute, sessionChecks.size());
			answer(0);
			assertEquals(Connection.UNAVAILABLE, data.connection());
		}
	}

	@Test
	public void loginOrRefreshRetriesARejectedCodeImmediately()
	{
		data.validate();
		answer(401);
		data.reconnect();
		assertEquals(2, sessionChecks.size());
		answer(200);
		data.reconnect();
		data.retryConnection();
		assertEquals("a working connection is left alone", 2, sessionChecks.size());
	}

	@Test
	public void aLateRejectionOfTheOldCodeIsIgnored()
	{
		code = "old";
		data.validate();
		code = "new";
		data.validate();
		answer(200);
		sessionChecks.get(0).complete(ApiResult.error(401, "rejected"));
		assertEquals(Connection.CONNECTED, data.connection());
	}

	/** Answers the newest session check. */
	private void answer(int status)
	{
		sessionChecks.get(sessionChecks.size() - 1)
			.complete(status == 200 ? ApiResult.ok(200, Map.of()) : ApiResult.error(status, "failed"));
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
