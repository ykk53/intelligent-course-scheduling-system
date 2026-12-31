package com.icss.backend.modules.schedule.dto;

import java.util.List;

/** Exact per-day facts for the internal snapshot reader, separate from presentation strings. */
public record ScheduleSnapshotAnalysis(ScheduleAnalysisVO metrics, List<DailyLoad> dailyLoads,
                                       Distribution distribution) {
    public record Distribution(List<Integer> teachingDays, int teachingDayCount,
                               List<Integer> freeWeekdays, List<Integer> freeDays,
                               int longestFreeWeekdayRun, int longestFreeWeekRun,
                               List<DayRun> freeWeekdayRuns, List<DayRun> freeWeekRuns) { }
    public record DayRun(int startDay, int endDay, int dayCount, List<Integer> days, String label) { }
    public record DailyLoad(int day, String dayName, long classBlockCount, int classPeriodCount,
                            List<PartLoad> partLoads, int unmappedPeriodCount,
                            List<Integer> occupiedPeriods, int longestConsecutivePeriodCount) { }
    public record PartLoad(String partName, int classBlockCount, int classPeriodCount, List<Integer> occupiedPeriods,
                           int longestConsecutivePeriodCount) { }
}
