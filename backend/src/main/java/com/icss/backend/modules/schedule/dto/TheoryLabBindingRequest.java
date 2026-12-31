package com.icss.backend.modules.schedule.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.util.List;

public record TheoryLabBindingRequest(@Size(max = 2000) List<@NotNull @Positive Long> theoryCourseIds,
        @NotBlank String version, @Size(max = 2000) List<@NotNull @Valid CourseOption> courses) {
    public TheoryLabBindingRequest(List<Long> theoryCourseIds, String version) { this(theoryCourseIds, version, null); }
    public record CourseOption(@NotNull @Positive Long theoryCourseId, @Positive int theoryUnits,
            @Positive int labUnits, boolean separate, boolean differentDay) { }
}
