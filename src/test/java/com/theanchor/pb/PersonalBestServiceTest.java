package com.theanchor.pb;

import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PersonalBestServiceTest
{
	@Test
	public void adventureLogAndKillMessageAreTheSameRecord()
	{
		assertEquals(PersonalBestService.recordKey(PersonalBestService.pbRecordFromKey("duke sucellus", 90)),
			PersonalBestService.recordKey(PersonalBestService.fromKey("Duke Sucellus", 90)));
	}

	@Test
	public void onlyThePlayersOwnAdventureLogCounts()
	{
		assertTrue(PersonalBestService.isSamePlayer(PersonalBestService.logOwner("<col=000000>The Exploits of Iron\u00A0Man</col>"), "Iron Man"));
		assertFalse(PersonalBestService.isSamePlayer(PersonalBestService.logOwner("The Exploits of Someone Else"), "Iron Man"));
		assertFalse(PersonalBestService.isSamePlayer(PersonalBestService.logOwner("Counters"), "Iron Man"));
	}
}
