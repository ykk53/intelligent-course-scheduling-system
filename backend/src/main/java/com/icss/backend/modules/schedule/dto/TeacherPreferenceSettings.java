package com.icss.backend.modules.schedule.dto;

import com.icss.backend.modules.system.dto.ScheduleRules;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.util.List;

public record TeacherPreferenceSettings(String semester, TeacherOption teacher, List<Slot> slots,
        ScheduleRules rules, String version, boolean writable, int retainedSlotCount) {
    public record TeacherOption(Long id, String name) { }
    public record Slot(@Min(1) @Max(5) int dayOfWeek, @Min(1) @Max(18) int period,
                       @Min(-1) @Max(1) int preference) { }
}
