package com.icss.backend.modules.schedule.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.ScheduleJob;
import com.icss.backend.modules.schedule.repository.ManualScheduleEntryRepository;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import com.icss.backend.modules.schedule.repository.SchedulePlanRepository;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.service.SystemSettingsService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Service
@Transactional(readOnly = true)
public class ScheduleRuleServiceImpl implements ScheduleRuleService {
    private final SystemSettingsService settings;
    private final SemesterRepository semesters;
    private final ScheduleJobRepository jobs;
    private final SchedulePlanRepository plans;
    private final ManualScheduleEntryRepository entries;
    private final ObjectMapper mapper;

    public ScheduleRuleServiceImpl(SystemSettingsService settings, SemesterRepository semesters,
            ScheduleJobRepository jobs, SchedulePlanRepository plans,
            ManualScheduleEntryRepository entries, ObjectMapper mapper) {
        this.settings = settings;
        this.semesters = semesters;
        this.jobs = jobs;
        this.plans = plans;
        this.entries = entries;
        this.mapper = mapper;
    }

    @Override
    public ScheduleRules getCurrentRules() { return settings.getSettings(); }

    @Override
    public ScheduleRules getSavedRules(Semester semester) {
        if (StringUtils.hasText(semester.getScheduleRulesJson())) return read(semester.getScheduleRulesJson());
        return entries.existsBySemesterId(semester.getId()) ? ScheduleRules.legacy() : getCurrentRules();
    }

    @Override
    public ScheduleRules getLessonRules(Long semesterId) {
        return plans.findBySemesterIdAndIsLatest(semesterId, 1)
                .map(plan -> plan.getSourceJob() == null ? ScheduleRules.legacy() : getJobRules(plan.getSourceJob()))
                .orElseGet(() -> getSavedRules(semesters.findById(semesterId)
                        .orElseThrow(() -> new BusinessException(4004, "学期不存在"))));
    }

    @Override
    public ScheduleRules getJobRules(ScheduleJob job) { return read(job.getRulesSnapshotJson()); }

    @Override
    public ScheduleRules getSaveRules(Semester semester, String sourceTaskId) {
        if (!StringUtils.hasText(sourceTaskId)) return getSavedRules(semester);
        long jobId;
        try { jobId = Long.parseLong(sourceTaskId); }
        catch (NumberFormatException e) { throw new BusinessException(4001, "排课任务编号无效"); }
        ScheduleJob job = jobs.findById(jobId)
                .orElseThrow(() -> new BusinessException(4004, "排课任务不存在"));
        if (!job.getSemester().getId().equals(semester.getId()) || !"completed".equals(job.getStatus())) {
            throw new BusinessException(4002, "只能保存当前学期已完成任务的课表");
        }
        return getJobRules(job);
    }

    @Override
    public String serialize(ScheduleRules rules) {
        try { return mapper.writeValueAsString(rules); }
        catch (JsonProcessingException e) { throw new BusinessException(5000, "排课规则保存失败"); }
    }

    private ScheduleRules read(String json) {
        if (!StringUtils.hasText(json)) return ScheduleRules.legacy();
        try {
            ScheduleRules rules = mapper.readValue(json, ScheduleRules.class);
            if (rules == null || rules.periodCounts() == null || rules.allowCourseOverlap() == null
                    || rules.allowCrossPeriod() == null || rules.version() == null) {
                throw new BusinessException(5000, "排课规则快照不完整");
            }
            return rules;
        } catch (JsonProcessingException e) { throw new BusinessException(5000, "排课规则快照读取失败"); }
    }
}
