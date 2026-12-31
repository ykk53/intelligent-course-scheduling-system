package com.icss.backend.modules.schedule.dto;

import com.icss.backend.modules.schedule.dto.TeacherPreferenceSettings.Slot;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.List;

public record TeacherPreferenceRequest(@NotBlank @Size(max = 50) String semester,
        @NotNull @Positive Long teacherId, @NotBlank @Size(max = 64) String version,
        @NotNull @Size(max = 90) List<@NotNull @Valid Slot> slots) { }
