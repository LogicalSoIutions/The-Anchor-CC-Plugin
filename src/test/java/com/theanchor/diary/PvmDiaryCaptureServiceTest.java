package com.theanchor.diary;

import com.theanchor.evidence.EventPipeline;
import com.theanchor.model.AnchorModels;
import com.theanchor.service.AnchorDataService;
import com.theanchor.service.PartyTracker;
import java.lang.reflect.Field;
import java.util.List;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.events.ChatMessage;
import org.junit.Test;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class PvmDiaryCaptureServiceTest
{
	@Test
	public void deepDoomRunSubmitsEachTierOnce() throws Exception
	{
		AnchorModels.PvmDiaryContractActivity doom = new AnchorModels.PvmDiaryContractActivity();
		doom.id = "doom"; doom.kind = "wave"; doom.teamSize = 1;
		doom.tiers = List.of(tier("easy", 10L), tier("medium", 16L), tier("hard", 40L));
		AnchorModels.PvmDiaryContract contract = new AnchorModels.PvmDiaryContract();
		contract.activities = List.of(doom);
		PvmDiaryContractService contracts = new PvmDiaryContractService();
		set(contracts, "contract", contract);
		PartyTracker parties = mock(PartyTracker.class);
		AnchorModels.Party solo = new AnchorModels.Party();
		solo.detectedPartySize = 1;
		when(parties.snapshot("Doom of Mokhaiotl", true)).thenReturn(solo);
		EventPipeline pipeline = mock(EventPipeline.class);
		PvmDiaryCaptureService service = new PvmDiaryCaptureService();
		set(service, "client", mock(Client.class));
		set(service, "diaryContract", contracts);
		set(service, "parties", parties);
		set(service, "pipeline", pipeline);
		set(service, "data", mock(AnchorDataService.class));

		for (int level = 1; level <= 20; level++)
		{
			String label = level <= 8 ? String.valueOf(level) : "8+ (" + level + ")";
			say(service, "Delve level: " + label);
			say(service, "Delve level: " + label + " duration: @mes_hl_red@1:24.60</col>"
				+ (level % 2 == 0 ? " (new personal best)" : ". Personal best: @mes_hl_red@0:58.20</col>"));
			if (level == 8) say(service, "Delve level 1 - 8 duration: @mes_hl_red@12:01.80</col>");
			say(service, "Deep delves completed: @mes_hl_red@16</col>");
		}

		for (long level : new long[] {10, 16})
			verify(pipeline).capture(eq("diary"), eq("doom|wave|" + level), any(), isNull(),
				argThat(details -> Long.valueOf(level).equals(details.get("result"))
					&& Boolean.TRUE.equals(details.get("autoSubmit"))), eq(solo));
		verifyNoMoreInteractions(pipeline);
	}

	private static void say(PvmDiaryCaptureService service, String text)
	{
		ChatMessage message = new ChatMessage();
		message.setType(ChatMessageType.GAMEMESSAGE);
		message.setMessage(text);
		service.onChatMessage(message);
	}

	private static AnchorModels.PvmDiaryTier tier(String name, Long target)
	{
		AnchorModels.PvmDiaryTier tier = new AnchorModels.PvmDiaryTier();
		tier.tier = name; tier.target = target;
		return tier;
	}

	private static void set(Object target, String name, Object value) throws Exception
	{
		Field field = target.getClass().getDeclaredField(name);
		field.setAccessible(true);
		field.set(target, value);
	}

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
