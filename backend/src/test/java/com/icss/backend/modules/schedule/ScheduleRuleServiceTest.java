package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.entity.ScheduleJob;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.impl.ScheduleRuleServiceImpl;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.service.SystemSettingsService;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleRuleServiceTest {
    private final SystemSettingsService settings = mock(SystemSettingsService.class);
    private final ScheduleJobRepository jobs = mock(ScheduleJobRepository.class);
    private final ManualScheduleEntryRepository entries = mock(ManualScheduleEntryRepository.class);
    private final ScheduleRuleServiceImpl service = new ScheduleRuleServiceImpl(settings, mock(SemesterRepository.class),
            jobs, mock(SchedulePlanRepository.class), entries, new ObjectMapper());
    private Semester semester(long id) { Semester value = new Semester(); value.setId(id); return value; }

    @Test void getSavedRules_existingSnapshot_shouldIgnoreCurrentGlobalRules() {
        Semester semester = semester(1); semester.setScheduleRulesJson(service.serialize(ScheduleRules.defaults()));
        assertEquals(ScheduleRules.defaults(), service.getSavedRules(semester));
        verifyNoInteractions(settings);
    }
    @Test void getSavedRules_legacyEntries_shouldKeepLegacyLayoutAndCrossingBehavior() {
        when(entries.existsBySemesterId(1L)).thenReturn(true);
        assertEquals(ScheduleRules.legacy(), service.getSavedRules(semester(1)));
        verifyNoInteractions(settings);
    }
    @Test void getSavedRules_emptyTimetable_shouldUseCurrentGlobalRules() {
        when(settings.getSettings()).thenReturn(ScheduleRules.defaults());
        assertEquals(ScheduleRules.defaults(), service.getSavedRules(semester(1)));
    }
    @Test void getSaveRules_completedTask_shouldUseItsSnapshot() {
        ScheduleJob job = new ScheduleJob(); job.setSemester(semester(1)); job.setStatus("completed");
        job.setRulesSnapshotJson(service.serialize(new ScheduleRules(new ScheduleRules.PeriodCounts(6,6,6), true, true, 7L)));
        when(jobs.findById(5L)).thenReturn(Optional.of(job));
        assertEquals(18, service.getSaveRules(semester(1), "5").totalPeriods());
        verifyNoInteractions(settings);
    }
    @Test void getSaveRules_foreignTask_shouldReject() {
        ScheduleJob job = new ScheduleJob(); job.setSemester(semester(2)); job.setStatus("completed");
        when(jobs.findById(5L)).thenReturn(Optional.of(job));
        assertThrows(BusinessException.class, () -> service.getSaveRules(semester(1), "5"));
    }
    @Test void getSavedRules_corruptSnapshot_shouldFailRatherThanSilentlyUseDefaults() {
        Semester semester = semester(1); semester.setScheduleRulesJson("{}");
        assertThrows(BusinessException.class, () -> service.getSavedRules(semester));
        verifyNoInteractions(settings);
    }
}
