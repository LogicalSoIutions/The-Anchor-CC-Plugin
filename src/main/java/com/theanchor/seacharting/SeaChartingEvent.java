package com.theanchor.seacharting;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;

/** Sea charting event data, as defined by the website's event contract. */
public final class SeaChartingEvent
{
	public String eventId;
	public String name;
	public String state;
	public String startsAt;
	public String endsAt;
	public List<String> excludedChartIds;
	public Clan clan;

	public static final class Envelope
	{
		public String serverTime;
		public SeaChartingEvent event;
	}

	public static final class Clan
	{
		public int completedCount;
		public int requiredCount;
		/** Null when the website did not say. */
		public List<String> completedChartIds;
	}

	public static final class ChartPositions
	{
		public List<ChartPosition> charts;
	}

	public static final class ChartPosition
	{
		public String chartId;
		public int x;
		public int y;
		public int plane;
	}

	@NoArgsConstructor
	@AllArgsConstructor
	public static final class Player
	{
		public String name;
		public String accountHash;
	}

	@AllArgsConstructor
	public static final class Location
	{
		public final int x;
		public final int y;
		public final int plane;

		@Override public String toString() { return x + "," + y + "," + plane; }
	}

	public static final class Report
	{
		public String reportId;
		public String type;
		public String occurredAt;
		public Map<String, String> data;
	}

	public static final class ReportRequest
	{
		public int schemaVersion = 1;
		public String eventId;
		public Player player;
		public List<Report> reports = new ArrayList<>();
	}

	public static final class ReportResponse
	{
		public List<Result> results;
		public Clan clan;
	}

	public static final class Result
	{
		public String reportId;
		public String status;
		public String reason;
	}

	/** A report waiting to be accepted, kept with the event and player it belongs to. */
	public static final class Queued
	{
		public String eventId;
		public Player player;
		public Report report;
	}

	/** Written to disk so a chart finished just before a crash or logout still counts. */
	static final class Saved
	{
		List<Queued> queue = new ArrayList<>();
	}
}
