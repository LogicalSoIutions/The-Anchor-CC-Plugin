package com.theanchor.seacharting;

import com.theanchor.progress.SeaChart;
import java.util.EnumMap;
import java.util.Map;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import net.runelite.api.gameval.ItemID;

/** Drink crates that interrupt a crew, from the OSRS Wiki's sealed crate table. */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class DrinkHazard
{
	private static final Map<SeaChart, DrinkHazard> ALL = new EnumMap<>(SeaChart.class);

	static
	{
		teleports(SeaChart.DRINK_CRATE_SLUG_BALM, ItemID.SAILING_CHARTING_DRINK_CRATE_SLUG_BALM);
		teleports(SeaChart.DRINK_CRATE_WAY_HOME, ItemID.SAILING_CHARTING_DRINK_CRATE_WAY_HOME);
		teleports(SeaChart.DRINK_CRATE_FISHIER_STOUT, ItemID.SAILING_CHARTING_DRINK_CRATE_FISHIER_STOUT);
		teleports(SeaChart.DRINK_CRATE_EXILES_WELCOME, ItemID.SAILING_CHARTING_DRINK_CRATE_EXILES_WELCOME);
		teleports(SeaChart.DRINK_CRATE_WINTER_SUN, ItemID.SAILING_CHARTING_DRINK_CRATE_WINTER_SUN);
		teleports(SeaChart.DRINK_CRATE_KGP_MARTINI, ItemID.SAILING_CHARTING_DRINK_CRATE_KGP_MARTINI);
		teleports(SeaChart.DRINK_CRATE_PORTAL_PERRY, ItemID.SAILING_CHARTING_DRINK_CRATE_PORTAL_PERRY);
		teleports(SeaChart.DRINK_CRATE_SEA_SHANDY, ItemID.SAILING_CHARTING_DRINK_CRATE_SEA_SHANDY);
		teleports(SeaChart.DRINK_CRATE_ELVEN_WINE, ItemID.SAILING_CHARTING_DRINK_CRATE_ELVEN_WINE);
		spawns(SeaChart.DRINK_CRATE_PRYING_TIMES, ItemID.SAILING_CHARTING_DRINK_CRATE_PRYING_TIMES);
		spawns(SeaChart.DRINK_CRATE_POSSIBLE_ALBUMEN, ItemID.SAILING_CHARTING_DRINK_CRATE_POSSIBLE_ALBUMEN);
		spawns(SeaChart.DRINK_CRATE_BLUE_LAGOON, ItemID.SAILING_CHARTING_DRINK_CRATE_BLUE_LAGOON);
		spawns(SeaChart.DRINK_CRATE_SNAKE_GRAVY, ItemID.SAILING_CHARTING_DRINK_CRATE_SNAKE_GRAVY);
		spawns(SeaChart.DRINK_CRATE_MONKFISH_STOUT, ItemID.SAILING_CHARTING_DRINK_CRATE_MONKFISH_STOUT);
		spawns(SeaChart.DRINK_CRATE_FISH_STOUTIER, ItemID.SAILING_CHARTING_DRINK_CRATE_FISH_STOUTIER);
		spawns(SeaChart.DRINK_CRATE_CORPSE_REVIVER, ItemID.SAILING_CHARTING_DRINK_CRATE_CORPSE_REVIVER);
	}

	final int bottle;
	final boolean teleports;

	private static void teleports(SeaChart chart, int bottle) { ALL.put(chart, new DrinkHazard(bottle, true)); }
	private static void spawns(SeaChart chart, int bottle) { ALL.put(chart, new DrinkHazard(bottle, false)); }

	static Map<SeaChart, DrinkHazard> all() { return ALL; }

	/** Null for a chart without a known hazard. */
	public static DrinkHazard of(SeaChart chart) { return ALL.get(chart); }

	/** Such as "teleports you". */
	public String effect() { return teleports ? "teleports you" : "spawns a monster"; }
}
