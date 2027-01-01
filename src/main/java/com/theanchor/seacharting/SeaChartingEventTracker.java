package com.theanchor.seacharting;

import com.theanchor.progress.SeaChart;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import javax.inject.Singleton;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.ItemContainer;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.client.eventbus.Subscribe;

/** Notices the local player finishing charts, and warns about drinks that would interrupt the crew. */
@Singleton
public class SeaChartingEventTracker
{
	/** Vars can arrive over several ticks after a login or hop, so nothing is compared until they settle. */
	private static final int SETTLE_TICKS = 5;
	private static final int CRATE_TILES = 15;

	private final Client client;
	private final SeaChartingEventService service;
	private final Set<String> warned = new HashSet<>();

	private boolean newSession = true;
	private int settleTicks;
	private boolean chartsDirty;
	private boolean[] charts;
	private long chartsAccount;
	/** The event that was running when the charts were last read, or null. */
	private String chartsEvent;
	private volatile DrinkHazard hazard;

	@Inject
	SeaChartingEventTracker(Client client, SeaChartingEventService service)
	{
		this.client = client;
		this.service = service;
	}

	public void startUp()
	{
		charts = null;
		beginSession();
	}

	public void shutDown()
	{
		service.logout();
		beginSession();
	}

	/** The drink the player is carrying or next to, or null. */
	public DrinkHazard hazard() { return hazard; }

	private void beginSession()
	{
		newSession = true;
		settleTicks = 0;
		hazard = null;
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.HOPPING || state == GameState.CONNECTION_LOST || state == GameState.LOGIN_SCREEN) beginSession();
		if (state == GameState.LOGIN_SCREEN) service.logout();
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		int varbit = event.getVarbitId();
		if (varbit >= SeaChart.values()[0].varbit && varbit <= SeaChart.values()[SeaChart.values().length - 1].varbit)
			chartsDirty = true;
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		if (client.getGameState() != GameState.LOGGED_IN || client.getLocalPlayer() == null) return;
		if (newSession)
		{
			String name = client.getLocalPlayer().getName();
			if (name == null || name.isBlank()) return;
			service.login(name, Long.toString(client.getAccountHash()));
			if (++settleTicks < SETTLE_TICKS) return;
			newSession = false;
			// Charts finished during the same event but not seen, such as in the second before a disconnect, still count.
			boolean resumed = charts != null && chartsAccount == client.getAccountHash()
				&& chartsEvent != null && chartsEvent.equals(service.activeEventId());
			if (!resumed) charts = readCharts();
			chartsAccount = client.getAccountHash();
			chartsDirty = resumed;
		}
		if (chartsDirty) checkCharts();
		chartsEvent = service.activeEventId();
		checkDrinks();
	}

	private boolean[] readCharts()
	{
		SeaChart[] all = SeaChart.values();
		boolean[] values = new boolean[all.length];
		for (int i = 0; i < all.length; i++) values[i] = client.getVarbitValue(all[i].varbit) > 0;
		return values;
	}

	private void checkCharts()
	{
		chartsDirty = false;
		boolean[] current = readCharts();
		for (int i = 0; i < current.length; i++)
		{
			if (!current[i] || charts[i]) continue;
			charts[i] = true;
			service.completed(SeaChart.values()[i]);
		}
	}

	private void checkDrinks()
	{
		DrinkHazard found = null;
		if (service.isActive())
		{
			ItemContainer inventory = client.getItemContainer(InventoryID.INV);
			WorldPoint boat = PlayerMap.aboardAt(client);
			Map<SeaChart, SeaChartingEvent.Location> positions = service.chartPositions();
			for (Map.Entry<SeaChart, DrinkHazard> entry : DrinkHazard.all().entrySet())
			{
				SeaChart chart = entry.getKey();
				DrinkHazard drink = entry.getValue();
				boolean carried = inventory != null && inventory.contains(drink.bottle);
				if (!carried && !(boat != null && near(boat, positions.get(chart)) && client.getVarbitValue(chart.varbit) == 0)) continue;
				if (found == null || carried) found = drink;
				if (warned.add(chart + (carried ? " carried" : " near"))) warn(chart, drink, carried);
			}
		}
		else warned.clear();
		hazard = found;
	}

	private static boolean near(WorldPoint boat, SeaChartingEvent.Location crate)
	{
		return crate != null && Math.max(Math.abs(boat.getX() - crate.x), Math.abs(boat.getY() - crate.y)) <= CRATE_TILES;
	}

	private void warn(SeaChart chart, DrinkHazard drink, boolean carried)
	{
		String advice = !drink.teleports ? "Dock before you drink it."
			: service.counts(chart) ? "Leave it until your crew is ready to stop." : "It does not count for the event, so you can skip it.";
		client.addChatMessage(ChatMessageType.CONSOLE, "", "<col=ff0000>The Anchor: the drink " + (carried ? "you are carrying " : "in this crate ")
			+ drink.effect() + (drink.teleports ? " off the boat. " : ". ") + advice + "</col>", null);
	}
}
