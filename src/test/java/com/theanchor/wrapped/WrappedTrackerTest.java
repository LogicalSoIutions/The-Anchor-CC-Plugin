package com.theanchor.wrapped;

import com.theanchor.AnchorConfig;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class WrappedTrackerTest
{
	@Test
	public void bankKeepsFirstReading()
	{
		WrappedModels.BankDelta bank = new WrappedModels.BankDelta();
		bank.observe(100, "first");
		bank.observe(300, "second");
		bank.observe(75, "third");
		bank.observe(150, "last");
		assertEquals(Long.valueOf(100), bank.startValueGp);
		assertEquals(Long.valueOf(75), bank.minValueGp);
		assertEquals(Long.valueOf(300), bank.peakValueGp);
		assertEquals(Long.valueOf(150), bank.latestValueGp);
	}

	@Test
	public void retryRespectsCurrentConsent()
	{
		List<WrappedModels.WrappedBatchRequest> pending = new ArrayList<>();
		WrappedModels.WrappedBatchRequest bankOnly = new WrappedModels.WrappedBatchRequest();
		bankOnly.bank = new WrappedModels.BankDelta();
		bankOnly.bank.observe(100, "first");
		pending.add(bankOnly);
		WrappedModels.WrappedBatchRequest mixed = new WrappedModels.WrappedBatchRequest();
		mixed.ge = new WrappedModels.GeDelta();
		mixed.ge.boughtGp = 200;
		mixed.combat = new WrappedModels.CombatDelta();
		mixed.combat.deaths = 1;
		pending.add(mixed);
		assertNull(WrappedTrackerService.nextAllowedBatch(pending, new AnchorConfig()
		{
			@Override public boolean wrappedEnabled() { return false; }
		}));
		assertEquals(2, pending.size());
		assertSame(mixed, WrappedTrackerService.nextAllowedBatch(pending, new AnchorConfig() {}));
		assertNull(mixed.ge);
		assertEquals(1, mixed.combat.deaths);
		assertEquals(1, pending.size());
	}
}
