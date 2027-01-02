package com.theanchor.pb;

import java.util.List;
import java.util.stream.Collectors;
import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class NewBestMatcherTest
{
	private static final String VARDORVIS = "Your Vardorvis kill count is: <col=ff0000>50</col>.";
	private final NewBestMatcher matcher = new NewBestMatcher();

	@Test
	public void aRaidRoomTimeIsNeverGivenToTheNextBoss()
	{
		assertEquals("", send(1, "Challenge complete: Akkha. Duration: <col=ef1020>0:27.00</col> (new personal best)"));
		assertEquals("", send(2, "Wave 'The Maiden of Sugadinti' (Normal Mode) complete!<br>Duration: <col=ff0000>0:27.00</col> (new personal best)"));
		assertEquals("", send(3, VARDORVIS));
		assertEquals("", send(3, "Fight duration: <col=ff0000>1:10.00</col>. Personal best: 1:02.40"));
	}

	@Test
	public void anUnmatchedTimeIsDroppedInsteadOfHeld()
	{
		assertEquals("", send(1, "Fight duration: <col=ff0000>0:27.00</col> (new personal best)."));
		assertEquals("", send(100, VARDORVIS));
		assertEquals("vardorvis 54.0", send(100, "Fight duration: <col=ff0000>0:54.00</col> (new personal best)."));
	}

	@Test
	public void anOldPersonalBestIsNotNew()
	{
		assertEquals("", send(1, VARDORVIS));
		assertEquals("", send(1, "Fight duration: <col=ff0000>1:10.00</col>. Personal best: 0:27.00"));
	}

	@Test
	public void aKillCountIsUsedOnce()
	{
		send(1, VARDORVIS);
		send(1, "Fight duration: <col=ff0000>1:10.00</col>. Personal best: 1:02.40");
		assertEquals("", send(2, "Fight duration: <col=ff0000>0:27.00</col> (new personal best)."));
	}

	@Test
	public void timesCanArriveBeforeTheKillCount()
	{
		send(1, "Fight duration: <col=ff0000>1:36.40</col> (new personal best)");
		assertEquals("grotesque guardians 96.4", send(1, "Your Grotesque Guardians kill count is: <col=ff0000>179</col>."));
		send(50, "Subdued in <col=ef1020>5:20.60</col> (new personal best).");
		assertEquals("tempoross 320.6", send(50, "Your Tempoross kill count is: <col=ff0000>60</col>."));
		send(90, "Challenge duration: <col=ff0000>10:24</col> (new personal best).");
		assertEquals("gauntlet 624.0", send(90, "Your Gauntlet completion count is: <col=ff0000>124</col>."));
	}

	@Test
	public void killCountFirstActivitiesAreNamed()
	{
		send(1, "Your TzKal-Zuk kill count is: <col=ff0000>2</col>.");
		assertEquals("tzkal-zuk 6271.2", send(1, "Duration: <col=ff0000>104:31.20</col> (new personal best)"));
		send(5, "Your completion count for TzHaar-Ket-Rak's First Challenge is: <col=ff0000>1</col>.");
		assertEquals("tzhaar-ket-rak's first challenge 106.0", send(5, "Challenge duration: <col=ff0000>1:46</col> (new personal best)"));
		send(9, "Your Prifddinas Agility Course lap count is: @mes_hl_red@2</col>.");
		assertEquals("prifddinas agility course 61.0", send(9, "Lap duration: @mes_hl_red@1:01</col> (new personal best)."));
		send(12, "Your Nightmare kill count is: <col=ff0000>1130</col>");
		assertEquals("nightmare 208.0", send(12, "Team size: <col=ff0000>5 players</col> Fight duration: <col=ff0000>3:28</col> (new personal best)"));
	}

	@Test
	public void raidsUseTheChallengeTimeAndTheirOwnCount()
	{
		send(1, "Wave 'The Final Challenge' (Normal Mode) complete!<br>Duration: <col=ff0000>2:42.0</col> (new personal best)<br>"
			+ "Theatre of Blood completion time: <col=ff0000>17:00.20</col> (new personal best)");
		send(1, "Theatre of Blood total completion time: <col=ff0000>24:40.20</col> (new personal best)");
		assertEquals("theatre of blood entry mode 1020.2", send(1, "Your completed Theatre of Blood: Entry Mode count is: <col=ff0000>73</col>."));

		send(200, "Challenge complete: The Wardens. Duration: <col=ef1020>8:30</col><br>Tombs of Amascut: Expert Mode challenge completion time: <col=ef1020>8:31</col> (new personal best)");
		send(200, "Tombs of Amascut total completion time: <col=ef1020>0:01</col> (new personal best)");
		assertEquals("tombs of amascut expert mode 511.0", send(203, "Your completed Tombs of Amascut: Expert Mode count is: <col=ff0000>1</col>."));

		send(300, "<col=ef20ff>Congratulations - your raid is complete!</col><br>Team size: <col=ff0000>24+ players</col> Duration:</col> <col=ff0000>37:04.20</col> (new personal best)</col>>");
		assertEquals("chambers of xeric 2224.2 24+ players", send(300, "Your completed Chambers of Xeric count is: <col=ff0000>51</col>."));
	}

	@Test
	public void aRaidTimeIsNotGivenToAnotherBoss()
	{
		send(1, "Theatre of Blood completion time: <col=ff0000>17:00.20</col> (new personal best)");
		assertEquals("", send(2, VARDORVIS));
	}

	@Test
	public void selfNamedTimesNeedNoKillCount()
	{
		assertEquals("corrupted gauntlet 300.0", send(1, "Corrupted challenge duration: <col=ff0000>5:00</col> (new personal best)."));
		assertEquals("fortis colosseum 1500.0", send(2, "Colosseum duration: <col=ff0000>25:00</col> (new personal best)"));
		assertEquals("hallowed sepulchre floor 5 206.0",
			send(3, "Floor 5 time: <col=ff0000>3:26</col> (new personal best)<br>Overall time: <col=ff0000>9:17</col>. Personal best: 9:15<br>"));
		assertEquals("hallowed sepulchre floor 5 286.0, hallowed sepulchre 593.0",
			send(4, "Floor 5 time: <col=ff0000>4:46</col> (new personal best)<br>Overall time: <col=ff0000>9:53</col> (new personal best)<br>"));
	}

	@Test
	public void theScreenshotTextNamesTheBoss()
	{
		matcher.onMessage(VARDORVIS, 1);
		assertEquals(List.of("Your Vardorvis kill count is: 50.", "Fight duration: 0:54.00 (new personal best)."),
			matcher.onMessage("Fight duration: <col=ff0000>0:54.00</col> (new personal best).", 1).get(0).text);
	}

	private String send(int tick, String message)
	{
		return matcher.onMessage(message, tick).stream()
			.map(best -> best.boss + " " + best.seconds + (best.team == null ? "" : " " + best.team))
			.collect(Collectors.joining(", "));
	}
}
