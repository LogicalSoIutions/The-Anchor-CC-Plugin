package com.theanchor.diary;

import com.theanchor.model.AnchorModels;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PvmDiaryCaptureServiceTest
{
	@Test
	public void teamsMustBeAllClanMembers()
	{
		AnchorModels.Party party = new AnchorModels.Party();
		party.detectedPartySize = 3;
		party.detectedClanMemberCount = 2;
		party.detectedNonClanMemberCount = 1;
		assertFalse(PvmDiaryCaptureService.isFullClanTeam(party, 3));
		party.detectedClanMemberCount = 3;
		assertTrue(PvmDiaryCaptureService.isFullClanTeam(party, 3));
		assertTrue(PvmDiaryCaptureService.isFullClanTeam(new AnchorModels.Party(), 1));
	}
}
