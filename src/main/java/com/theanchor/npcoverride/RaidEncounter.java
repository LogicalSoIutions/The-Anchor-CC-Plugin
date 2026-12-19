package com.theanchor.npcoverride;

import java.util.HashMap;
import java.util.Map;
import net.runelite.api.InstanceTemplates;
import net.runelite.api.gameval.NpcID;

enum RaidEncounter
{
	MAIDEN("tob", "maiden"),
	BLOAT("tob", "bloat"),
	NYLOCAS("tob", "nylocas"),
	SOTETSEG("tob", "sotetseg"),
	XARPUS("tob", "xarpus"),
	VERZIK("tob", "verzik"),
	TEKTON("cox", "tekton"),
	VASA("cox", "vasa"),
	VESPULA("cox", "vespula"),
	VANGUARDS("cox", "vanguards"),
	MUTTADILES("cox", "muttadiles"),
	GUARDIANS("cox", "guardians"),
	SHAMANS("cox", "shamans"),
	MYSTICS("cox", "skeletal-mystics"),
	ICE_DEMON("cox", "ice-demon"),
	TIGHTROPE("cox", "tightrope"),
	OLM("cox", "olm"),
	AKKHA("toa", "akkha"),
	BABA("toa", "baba"),
	KEPHRI("toa", "kephri"),
	ZEBAK("toa", "zebak"),
	WARDENS("toa", "wardens"),
	ARCHIVE_GUARDIAN("archive", "archive-guardian"),
	BORK("archive", "bork"),
	DAGONHAI("archive", "dagonhai"),
	DREADNOTH("archive", "dreadnoth"),
	EZEKIEL("archive", "ezekiel"),
	MOIA("archive", "moia"),
	XARTH("archive", "xarth"),
	OCELLUS("archive", "ocellus");

	final String activityKey;
	final String key;

	RaidEncounter(String activityKey, String key)
	{
		this.activityKey = activityKey;
		this.key = key;
	}

	private static final Map<Integer, RaidEncounter> NPC_ENCOUNTERS = new HashMap<>();
	static
	{
		add(MAIDEN, NpcID.TOB_MAIDEN_100, NpcID.MAIDEN_BLOOD_SLUG);
		add(MAIDEN, NpcID.TOB_MAIDEN_100_STORY, NpcID.MAIDEN_BLOOD_SLUG_STORY);
		add(MAIDEN, NpcID.TOB_MAIDEN_100_HARD, NpcID.MAIDEN_BLOOD_SLUG_HARD);
		add(BLOAT, NpcID.TOB_BLOAT, NpcID.TOB_BLOAT);
		add(BLOAT, NpcID.TOB_BLOAT_STORY, NpcID.TOB_BLOAT_HARD);
		add(NYLOCAS, NpcID.TOB_NYLOCAS_INCOMING_MELEE, NpcID.TOB_NYLOCAS_SUPPORT);
		add(NYLOCAS, NpcID.TOB_NYLOCAS_INCOMING_MELEE_STORY, NpcID.TOB_NYLOCAS_SUPPORT_STORY);
		add(NYLOCAS, NpcID.TOB_NYLOCAS_INCOMING_MELEE_HARD, NpcID.TOB_NYLOCAS_SUPPORT_HARD);
		add(SOTETSEG, NpcID.TOB_SOTETSEG_NONCOMBAT, NpcID.TOB_SOTETSEG_CREEPER);
		add(SOTETSEG, NpcID.TOB_SOTETSEG_NONCOMBAT_STORY, NpcID.TOB_SOTETSEG_CREEPER_HARD);
		add(XARPUS, NpcID.TOB_XARPUS_STATIC, NpcID.XARPUS_DEATH);
		add(XARPUS, NpcID.TOB_XARPUS_STATIC_STORY, NpcID.XARPUS_DEATH_STORY);
		add(XARPUS, NpcID.TOB_XARPUS_STATIC_HARD, NpcID.XARPUS_DEATH_HARD);
		add(VERZIK, NpcID.VERZIK_INITIAL, NpcID.TOB_VERZIK_CREEPER);
		add(VERZIK, NpcID.VERZIK_INITIAL_STORY, NpcID.TOB_VERZIK_CREEPER_STORY);
		add(VERZIK, NpcID.VERZIK_INITIAL_HARD, NpcID.TOB_VERZIK_CREEPER_HARD);

		add(TEKTON, NpcID.RAIDS_TEKTON_WAITING, NpcID.RAIDS_TEKTON_HAMMERING);
		add(VASA, NpcID.RAIDS_VASANISTIRIO_DORMANT, NpcID.RAIDS_VASANISTIRIO_CRYSTAL);
		add(VESPULA, NpcID.RAIDS_VESPULA_FLYING, NpcID.RAIDS_VESPULA_VESPINE_WALKING);
		add(VANGUARDS, NpcID.RAIDS_VANGUARD_DORMANT, NpcID.RAIDS_VANGUARD_MAGIC);
		add(MUTTADILES, NpcID.RAIDS_DOGODILE_SUBMERGED, NpcID.RAIDS_DOGODILE_MEAT_TREE);
		add(GUARDIANS, NpcID.RAIDS_STONEGUARDIANS_LEFT, NpcID.RAIDS_STONEGUARDIANS_RIGHT_DEAD);
		add(SHAMANS, NpcID.RAIDS_LIZARDSHAMAN_A, NpcID.RAIDS_LIZARDSHAMAN_B);
		add(MYSTICS, NpcID.RAIDS_SKELETONMYSTIC_A, NpcID.RAIDS_SKELETONMYSTIC_C);
		add(ICE_DEMON, NpcID.RAIDS_ICEDEMON_NONCOMBAT, NpcID.RAIDS_ICEFIEND);
		add(TIGHTROPE, NpcID.RAIDS_TIGHTROPE_RANGER, NpcID.RAIDS_TIGHTROPE_MAGE);
		add(OLM, NpcID.OLM_HAND_RIGHT_SPAWNING, NpcID.OLM_FIREWALL_NPC);

		add(AKKHA, NpcID.AKKHA_SPAWN, NpcID.AKKHA_HEADBAR_NPC);
		add(BABA, NpcID.TOA_BABA, NpcID.TOA_BABA_SARC_NPC);
		add(KEPHRI, NpcID.TOA_KEPHRI_BOSS_SHIELDED, NpcID.TOA_KEPHRI_SCARAB_RANGEKITE);
		add(ZEBAK, NpcID.TOA_ZEBAK, NpcID.TOA_ZEBAK_BLOOD_CLOUD_SMALL);
		add(WARDENS, NpcID.TOA_WARDEN_ELIDINIS_PHASE1_INACTIVE, NpcID.TOA_WARDENS_AKKHA);

		add(ARCHIVE_GUARDIAN, NpcID.TFA_GUARDIAN_START, NpcID.ARCHIVE_GUARDIAN_TENTACLE);
		add(BORK, NpcID.TFA_BORK, NpcID.TFA_SMORK);
		add(DAGONHAI, NpcID.TFA_DAGONHAI_LEADER, NpcID.TFA_DAGONHAI_RIFT);
		add(DREADNOTH, NpcID.TFA_JELLY_BOSS, NpcID.TFA_JELLY_MINION);
		add(EZEKIEL, NpcID.TFA_EZEKIEL, NpcID.TFA_EZEKIEL_DEATH_SWORD);
		add(MOIA, NpcID.TFA_MOIA, NpcID.TFA_MOIA);
		add(MOIA, NpcID.TFA_MOIA_MINION, NpcID.TFA_MOIA_MINION);
		add(XARTH, NpcID.TFA_XARTH, NpcID.TFA_XARTH_CORPSE_DOUSED);
		add(OCELLUS, NpcID.TFA_OCELLUS_INTRO, NpcID.TFA_OCELLUS_P3_VOID_VINE);
	}

	private static void add(RaidEncounter encounter, int firstId, int lastId)
	{
		for (int id = firstId; id <= lastId; id++) NPC_ENCOUNTERS.put(id, encounter);
	}

	static RaidEncounter forNpc(String activity, int npcId)
	{
		RaidEncounter encounter = NPC_ENCOUNTERS.get(npcId);
		return encounter != null && encounter.activityKey.equals(activity) ? encounter : null;
	}

	static RaidEncounter forChambersTemplate(int chunk)
	{
		InstanceTemplates template = InstanceTemplates.findMatch(chunk);
		if (template == null) return null;
		switch (template)
		{
			case RAIDS_TEKTON: return TEKTON;
			case RAIDS_VASA: return VASA;
			case RAIDS_VESPULA: return VESPULA;
			case RAIDS_VANGUARDS: return VANGUARDS;
			case RAIDS_MUTTADILES: return MUTTADILES;
			case RAIDS_GUARDIANS: return GUARDIANS;
			case RAIDS_SHAMANS: return SHAMANS;
			case RAIDS_MYSTICS: return MYSTICS;
			case RAIDS_ICE_DEMON: return ICE_DEMON;
			case RAIDS_TIGHTROPE: return TIGHTROPE;
			default: return null;
		}
	}
}
