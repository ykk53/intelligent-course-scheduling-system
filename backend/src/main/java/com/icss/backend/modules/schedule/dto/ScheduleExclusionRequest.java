package com.icss.backend.modules.schedule.dto;

import jakarta.validation.constraints.*;
import java.util.List;

public record ScheduleExclusionRequest(
        @NotNull @Size(max = 10000) List<@NotNull @Positive Long> courseIds,
        @NotBlank @Size(max = 64) String version) { }
