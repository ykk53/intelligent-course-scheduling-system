package com.icss.backend.modules.report.dto;

import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.List;

public record SemesterSettings(long version, String currentSemesterCode, List<Item> semesters) {
    public record Item(Long id, String code, String name, LocalDate startDate, LocalDate endDate,
                       boolean needsSchedule, boolean hidden, boolean hasSavedSchedule) {}
    public record Create(@Min(2000) @Max(2098) int startYear,
                         @Min(2001) @Max(2099) int endYear, @Min(1) @Max(2) int term,
                         @NotNull @PositiveOrZero Long expectedVersion) {}
    public record Change(@NotNull @PositiveOrZero Long expectedVersion) {}
    public record Visibility(@NotNull Boolean hidden, @NotNull @PositiveOrZero Long expectedVersion) {}
}
