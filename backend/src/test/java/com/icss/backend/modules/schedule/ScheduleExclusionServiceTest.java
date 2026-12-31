package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleExclusionServiceTest {
    CourseRepository courses = mock(CourseRepository.class);
    SemesterRepository semesters = mock(SemesterRepository.class);
    ScheduleJobRepository jobs = mock(ScheduleJobRepository.class);
    ManualScheduleEntryRepository entries = mock(ManualScheduleEntryRepository.class);
    ScheduleRuleService rules = mock(ScheduleRuleService.class);
    ScheduleExclusionService service = new ScheduleExclusionService(courses, semesters, jobs, entries, rules, new ObjectMapper());
    Semester semester;
    Course theory, lab, practice;

    @BeforeEach void setup() {
        semester = new Semester(); semester.setId(1L); semester.setNeedsSchedule(1);
        when(semesters.findByCode("test")).thenReturn(Optional.of(semester));
        when(semesters.findByCodeForUpdate("test")).thenReturn(Optional.of(semester));
        theory = TheoryLabBindingSupportTest.course(1, "班", 2);
        lab = TheoryLabBindingSupportTest.course(2, "班A", 1);
        practice = TheoryLabBindingSupportTest.course(3, "实践班", 1); practice.setCourseName("专业实习");
        theory.setSubjectCode("C001"); lab.setSubjectCode("C001");
        when(courses.findBySemesterIdAndIsActive(1L, 1)).thenReturn(List.of(theory, lab, practice));
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of());
        when(rules.getSavedRules(semester)).thenReturn(ScheduleRules.defaults());
    }
    ScheduleExclusionRequest request(List<Long> ids) { return new ScheduleExclusionRequest(ids, service.getSettings("test").version()); }
    ManualScheduleEntry entry(long id) {
        var e = new ManualScheduleEntry(); e.setCourseId(id); e.setClassName("甲班"); e.setDay("周一");
        e.setStartUnit(id == 1 ? 1 : 3); e.setSpanUnits(id == 1 ? 2 : 1); return e;
    }

    @Test void campusChange_shouldRejectStaleExclusionSelection() {
        var old=request(List.of());
        theory.setCampus("下沙");
        assertThrows(BusinessException.class,()->service.updateSettings("test",old));
        assertFalse(theory.isScheduleExcluded());
    }
    @Test void readIncludesCodesAndAutomaticExclusionsWithoutHidingRecords() {
        var settings = service.getSettings("test"); assertEquals(3, settings.courses().size());
        assertEquals("C001", settings.courses().get(0).courseCode());
        assertTrue(settings.courses().get(2).automatic()); assertTrue(settings.courses().get(2).excluded());
        assertFalse(settings.courses().get(0).excluded());
    }
    @Test void manualSelectionCanBeSavedRepeatedAndRestored() {
        var first = service.updateSettings("test", request(List.of(1L)));
        assertTrue(theory.isScheduleExcluded()); assertFalse(WeeklyScheduleScope.includes(theory));
        assertTrue(WeeklyScheduleScope.includes(lab)); assertFalse(WeeklyScheduleScope.includes(practice));
        assertEquals(first.version(), service.updateSettings("test", request(List.of(1L))).version());
        service.updateSettings("test", request(List.of())); assertTrue(WeeklyScheduleScope.includes(theory));
    }
    @Test void educationObservationCanBeManuallyExcludedAndRestored() {
        practice.setCourseName("教育见习");
        var settings = service.getSettings("test");
        var row = settings.courses().stream().filter(c -> c.courseId().equals(practice.getId())).findFirst().orElseThrow();
        assertEquals("教育见习", row.courseName());
        assertFalse(row.automatic());
        assertFalse(row.excluded());
        assertFalse(practice.isScheduleExcluded());
        var excluded = service.updateSettings("test", request(List.of(practice.getId())));
        assertTrue(excluded.courses().get(2).excluded());
        assertFalse(excluded.courses().get(2).automatic());
        assertTrue(practice.isScheduleExcluded());
        assertFalse(WeeklyScheduleScope.includes(practice));
        var saved = service.updateSettings("test", request(List.of()));
        assertFalse(saved.courses().get(2).excluded());
        assertFalse(saved.courses().get(2).automatic());
        assertFalse(practice.isScheduleExcluded());
        assertTrue(WeeklyScheduleScope.includes(practice));
        assertTrue(WeeklyScheduleScope.includes(theory));
        assertTrue(WeeklyScheduleScope.includes(lab));
    }
    @Test void duplicateForeignAndAutomaticIdsCannotBeWritten() {
        for (var ids : List.of(List.of(1L, 1L), List.of(999L), List.of(3L))) {
            assertThrows(BusinessException.class, () -> service.updateSettings("test", request(ids)));
        }
        verify(courses, never()).saveAll(any()); verify(entries, never()).deleteAll(any(Iterable.class));
    }
    @Test void staleVersionCannotOverwriteSelection() {
        var stale = request(List.of()); service.updateSettings("test", request(List.of(1L)));
        assertThrows(BusinessException.class, () -> service.updateSettings("test", stale));
        assertTrue(theory.isScheduleExcluded());
    }
    @Test void changedSourceRejectsOldDialog() {
        var stale = request(List.of(1L)); theory.setCourseName("更新名称");
        assertThrows(BusinessException.class, () -> service.updateSettings("test", stale));
        assertFalse(theory.isScheduleExcluded());
    }
    @Test void pendingOrRunningJobPreventsMutation() {
        when(jobs.existsBySemesterIdAndStatusIn(1L, List.of("pending", "running"))).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.updateSettings("test", request(List.of(1L))));
        assertFalse(theory.isScheduleExcluded());
    }
    @Test void historicalAndMissingSemesterAreRejected() {
        semester.setNeedsSchedule(0);
        assertThrows(BusinessException.class, () -> service.getSettings("test"));
        assertThrows(BusinessException.class, () -> service.updateSettings("test", new ScheduleExclusionRequest(List.of(), "v")));
        assertThrows(BusinessException.class, () -> service.getSettings("missing"));
        assertThrows(BusinessException.class, () -> service.getSettings(" "));
    }
    @Test void excludingCourseDeletesOnlyItsSavedPlacements() {
        var left = entry(1); var right = entry(2);
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(left, right));
        service.updateSettings("test", request(List.of(1L)));
        verify(entries).deleteAll(List.of(left));
        assertTrue(WeeklyScheduleScope.includes(lab));
    }
    @Test void restoringIncompleteBoundGroupRequiresMovingSavedPartToPool() {
        theory.setScheduleExcluded(true);
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(entry(2)));
        var error = assertThrows(BusinessException.class, () -> service.updateSettings("test", request(List.of())));
        assertTrue(error.getMessage().contains("移回待排池")); verify(courses, never()).saveAll(any());
        verify(entries, never()).deleteAll(any(Iterable.class));
    }
    @Test void manualSaveRejectsExcludedCourseEvenIfClientBypassesUi() {
        theory.setScheduleExcluded(true); var p = new PlacementDTO(); p.setCourseId(1L); p.setClassName("甲班");
        p.setDay("周一"); p.setStartUnit(1); p.setSpan(2);
        var error = assertThrows(BusinessException.class, () -> ManualScheduleValidator.validate(List.of(p), Map.of(1L, theory), 1L, ScheduleRules.defaults()));
        assertTrue(error.getMessage().contains("已排除"));
    }
    @Test void emptyCourseSemesterCanSaveEmptySelection() {
        when(courses.findBySemesterIdAndIsActive(1L, 1)).thenReturn(List.of());
        assertTrue(service.updateSettings("test", request(List.of())).courses().isEmpty());
    }
}
