package com.icss.backend.modules.course.dto;

import jakarta.validation.constraints.*;
import java.util.List;

public record CourseDeleteRequest(@NotBlank String semesterCode,
        @NotEmpty @Size(max = 20) List<@NotNull @Positive Long> courseIds, String expectedVersion) { }
