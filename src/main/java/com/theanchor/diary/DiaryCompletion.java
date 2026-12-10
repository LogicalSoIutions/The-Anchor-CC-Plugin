package com.theanchor.diary;

/** A freshly observed clear with the activity's completion time and exact team size. */
final class DiaryCompletion
{
	final String activity;
	final String variant;
	final int teamSize;
	final long durationMillis;
	// The submissions UI uses the same record field layout for timed evidence.
	final String recordType = "overall";

	DiaryCompletion(String activity, String variant, int teamSize, long durationMillis)
	{
		this.activity = activity;
		this.variant = variant;
		this.teamSize = teamSize;
		this.durationMillis = durationMillis;
	}

	DiaryCompletion withVariant(String variant)
	{
		return new DiaryCompletion(activity, variant, teamSize, durationMillis);
	}
}
