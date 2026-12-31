package com.icss.backend.modules.schedule.service;

import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.entity.ScheduleJob;
import com.icss.backend.modules.system.dto.ScheduleRules;

public interface ScheduleRuleService {
    ScheduleRules getCurrentRules();
    ScheduleRules getSavedRules(Semester semester);
    ScheduleRules getLessonRules(Long semesterId);
    ScheduleRules getJobRules(ScheduleJob job);
    ScheduleRules getSaveRules(Semester semester, String sourceTaskId);
    String serialize(ScheduleRules rules);
}
