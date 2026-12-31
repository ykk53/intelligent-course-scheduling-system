package com.icss.backend.modules.system.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Immutable configuration; the same value is used throughout a solve and its later edits. */
public record ScheduleRules(
        @NotNull @Valid PeriodCounts periodCounts,
        @NotNull Boolean allowCourseOverlap,
        @NotNull Boolean allowCrossPeriod,
        @NotNull @Min(0) Long version,
        @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = SolveTimeLimitDeserializer.class)
        @Min(1) @Max(10) Integer solveTimeLimitMinutes) {

    /** Historical snapshots and existing callers retain their original server budget. */
    public ScheduleRules(PeriodCounts counts, Boolean overlap, Boolean cross, Long version) {
        this(counts, overlap, cross, version, null);
    }

    public ScheduleRules withSolveTimeLimitMinutes(Integer minutes) {
        return new ScheduleRules(periodCounts, allowCourseOverlap, allowCrossPeriod, version, minutes);
    }

    public record PeriodCounts(@Min(1) @Max(6) int morning,
                               @Min(1) @Max(6) int afternoon,
                               @Min(1) @Max(6) int evening) { }

    public static ScheduleRules defaults() {
        return new ScheduleRules(new PeriodCounts(4, 4, 4), false, false, 0L);
    }

    public static ScheduleRules legacy() {
        return new ScheduleRules(new PeriodCounts(5, 4, 3), false, true, -1L);
    }

    public int totalPeriods() {
        return periodCounts.morning() + periodCounts.afternoon() + periodCounts.evening();
    }

    public int partOf(int period) {
        if (period < 1 || period > totalPeriods()) return -1;
        if (period <= periodCounts.morning()) return 0;
        return period <= periodCounts.morning() + periodCounts.afternoon() ? 1 : 2;
    }

    public boolean isLegalStart(int start, int span) {
        if (start < 1 || span < 1 || start + span - 1 > totalPeriods()) return false;
        return Boolean.TRUE.equals(allowCrossPeriod) || partOf(start) == partOf(start + span - 1);
    }

    public int firstPeriod(String part) {
        return switch (part) {
            case "下午" -> periodCounts.morning() + 1;
            case "晚上" -> periodCounts.morning() + periodCounts.afternoon() + 1;
            default -> 1;
        };
    }
}
