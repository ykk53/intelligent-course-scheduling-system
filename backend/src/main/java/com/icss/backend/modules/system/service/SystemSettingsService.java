package com.icss.backend.modules.system.service;

import com.icss.backend.modules.system.dto.ScheduleRules;

public interface SystemSettingsService {
    ScheduleRules getSettings();
    ScheduleRules updateSettings(ScheduleRules request);
}
