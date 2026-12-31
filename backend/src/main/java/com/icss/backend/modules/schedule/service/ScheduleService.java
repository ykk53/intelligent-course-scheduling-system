package com.icss.backend.modules.schedule.service;

import com.icss.backend.modules.schedule.dto.PlanScheduleVO;
import com.icss.backend.modules.schedule.dto.ScheduleResultVO;
import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.dto.ScheduleSaveRequest;

import java.util.Map;

public interface ScheduleService {

    Map<String, String> runSmartSchedule(ScheduleRunRequest request);

    Map<String, String> saveSchedule(ScheduleSaveRequest request);

    ScheduleResultVO getScheduleBySemester(String semesterCode);

    PlanScheduleVO getLatestPlanSchedule(String semesterCode);

    Map<String, Object> getTaskResult(String taskId);
}
