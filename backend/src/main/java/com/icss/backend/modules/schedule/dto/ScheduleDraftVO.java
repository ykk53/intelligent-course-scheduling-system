package com.icss.backend.modules.schedule.dto;

import com.icss.backend.modules.system.dto.ScheduleRules;
import java.time.LocalDateTime;
import java.util.List;

public record ScheduleDraftVO(int slot, String name, long version, LocalDateTime updatedAt,
        int courseCount, boolean valid, String invalidReason, List<PlacementDTO> placements,
        ScheduleRules rules, String sourceTaskId, Long id, List<Long> participatingCourseIds,
        List<ScheduleExclusionSettings.ExcludedCourse> coursesToRestore, TheoryLabBindingSettings bindings) { }
