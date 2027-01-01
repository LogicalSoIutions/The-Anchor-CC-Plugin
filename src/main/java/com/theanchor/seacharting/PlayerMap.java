package com.theanchor.seacharting;

import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;

/** Where the player's boat is on the main map. Aboard, the player's own tiles are relative to the boat. */
final class PlayerMap
{
	private PlayerMap() { }

	/** Null when ashore. */
	static WorldPoint aboardAt(Client client)
	{
		Player player = client.getLocalPlayer();
		WorldView view = player == null ? null : player.getWorldView();
		WorldView top = client.getTopLevelWorldView();
		if (view == null || view.isTopLevel() || top == null) return null;
		WorldEntity boat = top.worldEntities().byIndex(view.getId());
		LocalPoint point = boat == null ? null : boat.transformToMainWorld(player.getLocalLocation());
		return point == null ? null : WorldPoint.fromLocal(top, point.getX(), point.getY(), top.getPlane());
	}
}
