package com.theanchor.pb;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class PersonalBestServiceTest
{
	@Test
	public void scoreboardAndSavedBestAreTheSameRecord()
	{
		assertEquals(PersonalBestService.recordKey(PersonalBestService.pbRecordFromKey("duke sucellus", 90)),
			PersonalBestService.recordKey(PersonalBestService.fromKey("Duke Sucellus", 90)));
	}
}
