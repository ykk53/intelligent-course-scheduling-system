package com.icss.backend.modules.schedule.service;

import com.icss.backend.modules.schedule.dto.TheoryLabBindingRequest;
import com.icss.backend.modules.schedule.dto.TheoryLabBindingSettings;

public interface TheoryLabBindingService {
    TheoryLabBindingSettings getSettings(String semester);
    TheoryLabBindingSettings updateSettings(String semester, TheoryLabBindingRequest request);
}
