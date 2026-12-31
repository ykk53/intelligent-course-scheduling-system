package com.icss.backend.modules.schedule.service;

import com.icss.backend.modules.schedule.dto.TeacherPreferenceRequest;
import com.icss.backend.modules.schedule.dto.TeacherPreferenceSettings;
import java.util.List;

public interface TeacherPreferenceService {
    List<TeacherPreferenceSettings.TeacherOption> listTeachers(String semester);
    TeacherPreferenceSettings getSettings(String semester, Long teacherId);
    TeacherPreferenceSettings saveSettings(TeacherPreferenceRequest request);
}
