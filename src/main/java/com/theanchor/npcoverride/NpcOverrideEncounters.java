package com.theanchor.npcoverride;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.gameval.VarbitID;

final class NpcOverrideEncounters
{
	// Template regions for raid interiors, from RuneLite's Discord game areas.
	private static final Set<Integer> THEATRE = Set.of(12611, 12612, 12613, 12867, 12869, 13122, 13123, 13125, 13379);
	private static final Set<Integer> TOMBS = Set.of(14160, 14162, 14164, 14674, 14676, 15184, 15186, 15188, 15696, 15698, 15700);
	private static final Set<Integer> ARCHIVE = Set.of(16214, 16726, 16215, 16727, 16216, 16728, 16472, 16474);
	private static final Map<String, String> BOSSES = Map.ofEntries(
		Map.entry("alchemical hydra", "hydra"), Map.entry("hespori", "hespori"),
		Map.entry("the nightmare", "nightmare"), Map.entry("phosani's nightmare", "phosani"),
		Map.entry("vorkath", "vorkath"), Map.entry("zulrah", "zulrah"), Map.entry("nex", "nex"),
		Map.entry("dawn", "guardians"), Map.entry("dusk", "guardians"), Map.entry("the mimic", "mimic"),
		Map.entry("sol heredit", "colosseum"), Map.entry("scurrius", "scurrius"), Map.entry("yama", "yama"),
		Map.entry("the hueycoatl", "huey"), Map.entry("hueycoatl tail", "huey"),
		Map.entry("hueycoatl body", "huey"), Map.entry("maggot king", "maggot-king"));

	@Inject private Client client;
	private WorldView observedView;
	private String observedKey;
	private int observedRegion;
	private int observedPlane;
	private int observedTick;
	private RaidEncounter observedEncounter;
	private WorldPoint observedEncounterTile;
	private int observedEncounterTick;
	private int observedTemplateRegion;
	private int observedTemplatePlane;

	void clear()
	{
		observedView = null;
		observedKey = null;
		observedEncounter = null;
	}

	void observe(Player player)
	{
		if (player.isDead()) return;
		String key = currentActivity(player);
		if (key == null) return;
		if (observedView != player.getWorldView() || !key.equals(observedKey))
			observedEncounter = null;
		observedView = player.getWorldView();
		observedKey = key;
		observedRegion = player.getWorldLocation().getRegionID();
		observedPlane = player.getWorldLocation().getPlane();
		observedTick = client.getTickCount();
		RaidEncounter room = currentEncounter(key, player, false);
		if (room != null)
		{
			observedEncounter = room;
			observedEncounterTile = player.getWorldLocation();
			observedEncounterTick = observedTick;
			WorldPoint template = WorldPoint.fromLocalInstance(observedView.getScene(),
				player.getLocalLocation(), observedView.getPlane());
			observedTemplateRegion = template.getRegionID();
			observedTemplatePlane = template.getPlane();
		}
	}

	String activity(Player player)
	{
		String current = currentActivity(player);
		if (current != null) return current;
		return observedView == player.getWorldView()
			&& observedRegion == player.getWorldLocation().getRegionID()
			&& observedPlane == player.getWorldLocation().getPlane()
			&& client.getTickCount() - observedTick <= 4 ? observedKey : null;
	}

	String encounter(String activity, Player player)
	{
		RaidEncounter room = currentEncounter(activity, player, true);
		return room == null ? null : room.key;
	}

	private RaidEncounter currentEncounter(String activity, Player player, boolean useObservation)
	{
		if (!"cox".equals(activity) && !"tob".equals(activity)
			&& !"toa".equals(activity) && !"archive".equals(activity)) return null;
		WorldView view = player.getWorldView();
		LocalPoint local = player.getLocalLocation();
		if (view == null || !view.isInstance() || local == null || !local.isInScene()) return null;

		if ("cox".equals(activity))
		{
			int[][][] chunks = view.getScene().getInstanceTemplateChunks();
			int chunk = chunks[view.getPlane()][local.getSceneX() / 8][local.getSceneY() / 8];
			RaidEncounter templateRoom = RaidEncounter.forChambersTemplate(chunk);
			if (templateRoom != null) return templateRoom;
		}

		WorldPoint tile = player.getWorldLocation();
		WorldPoint template = WorldPoint.fromLocalInstance(view.getScene(), local, view.getPlane());
		RaidEncounter candidate = null;
		for (NPC npc : view.npcs())
		{
			RaidEncounter encounter = RaidEncounter.forNpc(activity, npc.getId());
			if (encounter == null || npc.isDead() || ("cox".equals(activity) && encounter != RaidEncounter.OLM)) continue;
			WorldPoint npcTile = npc.getWorldLocation();
			if (tile.distanceTo(npcTile) > 32 || !player.getWorldArea().hasLineOfSightTo(view, npc.getWorldArea()))
				continue;
			WorldPoint npcTemplate = WorldPoint.fromLocalInstance(view.getScene(), npc.getLocalLocation(), npcTile.getPlane());
			if (template.getRegionID() != npcTemplate.getRegionID() || template.getPlane() != npcTemplate.getPlane())
				continue;
			if (candidate != null && candidate != encounter)
			{
				observedEncounter = null;
				return null;
			}
			candidate = encounter;
		}

		if (candidate != null) return candidate;
		// A boss can briefly disappear between phases or as the death packet is processed.
		if (useObservation && observedView == view && observedEncounter != null && observedEncounter.activityKey.equals(activity)
			&& client.getTickCount() - observedEncounterTick <= 4 && tile.distanceTo(observedEncounterTile) <= 4
			&& template.getRegionID() == observedTemplateRegion
			&& template.getPlane() == observedTemplatePlane) return observedEncounter;
		return null;
	}

	private String currentActivity(Player player)
	{
		WorldView view = player.getWorldView();
		if (view == null) return null;
		if (view.isInstance())
		{
			if (client.getVarbitValue(VarbitID.RAIDS_CLIENT_INDUNGEON) > 0) return "cox";
			int region = WorldPoint.fromLocalInstance(view.getScene(), player.getLocalLocation(), view.getPlane()).getRegionID();
			if (THEATRE.contains(region)) return "tob";
			if (TOMBS.contains(region)) return "toa";
			if (ARCHIVE.contains(region)) return "archive";
			if (region == 7216) return "colosseum";
		}

		String key = player.getInteracting() instanceof NPC ? bossKey((NPC) player.getInteracting()) : null;
		if (key != null) return key;

		for (NPC npc : view.npcs())
		{
			if (npc.getInteracting() != player) continue;
			key = bossKey(npc);
			if (key != null) return key;
		}
		return null;
	}

	private static String bossKey(NPC npc)
	{
		if (npc.getCombatLevel() <= 0 || npc.isDead()) return null;
		String name = npc.getName();
		return name == null ? null : BOSSES.get(name.toLowerCase(Locale.ROOT).replace('’', '\''));
	}
}
