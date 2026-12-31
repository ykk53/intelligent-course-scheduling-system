package com.icss.backend.modules.schedule.dto;

import java.util.List;

public record ScheduleParticipationPreview(String version,
        List<ScheduleExclusionSettings.ExcludedCourse> courses) { }
