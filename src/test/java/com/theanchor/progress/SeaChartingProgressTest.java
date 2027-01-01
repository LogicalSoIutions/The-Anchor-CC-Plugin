package com.theanchor.progress;

import com.theanchor.api.AnchorApiClient;
import com.theanchor.model.AnchorModels;
import java.util.Arrays;
import net.runelite.api.Client;
import net.runelite.api.Player;
import net.runelite.api.gameval.DBTableID;
import net.runelite.api.gameval.VarbitID;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class SeaChartingProgressTest
{
	@Test
	public void coversEveryChartOnce()
	{
		assertEquals(358, SeaChart.values().length);
		assertEquals(358, Arrays.stream(SeaChart.values()).mapToInt(c -> c.varbit).distinct().count());
		assertEquals(358, Arrays.stream(SeaChart.values()).mapToInt(c -> c.row).distinct().count());
	}

	@Test
	public void reportsCompletedChartsWithTypeAndSea()
	{
		Client client = mock(Client.class);
		when(client.getLocalPlayer()).thenReturn(mock(Player.class));
		when(client.getIntStack()).thenReturn(new int[1]);
		when(client.getVarbitValue(VarbitID.SAILING_CHARTING_SPYGLASS_WIZARDS_TOWER_COMPLETE)).thenReturn(1);
		when(client.getDBTableField(SeaChart.SPYGLASS_WIZARDS_TOWER.row,
			DBTableID.SailingChartingCore.COL_SAILING_SEA, 0)).thenReturn(new Object[]{9289});
		when(client.getDBTableField(9289, DBTableID.SailingSea.COL_NAME, 0)).thenReturn(new Object[]{"Bay of Sarim"});
		when(client.getDBTableField(SeaChart.CURRENT_DUCK_FAIRY_RING.row,
			DBTableID.SailingChartingCore.COL_SAILING_SEA, 0)).thenReturn(new Object[]{1});
		when(client.getDBTableField(1, DBTableID.SailingSea.COL_NAME, 0)).thenReturn(new Object[]{"Bonus Currents"});
		when(client.getDBTableField(SeaChart.CURRENT_DUCK_FAIRY_RING.row,
			DBTableID.SailingChartingCore.COL_SAILING_SEA_SECONDARY, 0)).thenReturn(new Object[]{9289});

		AnchorModels.SeaChartingProgress result =
			new PlayerProgressService(client, mock(AnchorApiClient.class)).collect().seaCharting;

		assertEquals(1, result.completedCount);
		assertEquals(358, result.totalCount);
		AnchorModels.SeaChartSnapshot chart = result.charts.get(SeaChart.SPYGLASS_WIZARDS_TOWER.ordinal());
		assertEquals("SPYGLASS_WIZARDS_TOWER", chart.id);
		assertEquals("SPYGLASS", chart.type);
		assertEquals("Bay of Sarim", chart.sea);
		assertTrue(chart.completed);
		assertEquals("Bay of Sarim", result.charts.get(SeaChart.CURRENT_DUCK_FAIRY_RING.ordinal()).sea);
		assertNull(result.charts.get(0).sea);
	}
}
