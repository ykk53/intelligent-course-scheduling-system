package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.util.ScheduleParticipationSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleParticipationServiceTest {
    final CourseRepository courses = mock(CourseRepository.class);
    final SemesterRepository semesters = mock(SemesterRepository.class);
    final ScheduleJobRepository jobs = mock(ScheduleJobRepository.class);
    final ManualScheduleEntryRepository entries = mock(ManualScheduleEntryRepository.class);
    final ScheduleRuleService rules = mock(ScheduleRuleService.class);
    final ScheduleExclusionService exclusions = new ScheduleExclusionService(courses, semesters, jobs, entries, rules, new ObjectMapper());
    final ScheduleParticipationService service = new ScheduleParticipationService(courses, exclusions, jobs, entries, rules);
    final Semester semester = new Semester();
    Course first, second;

    Course course(long id, String name) {
        Course c = new Course(); c.setId(id); c.setCourseName(name); c.setTeacherName("教师" + id);
        c.setClassGroup("甲班;乙班"); c.setSemesterId(1L); c.setIsActive(1); c.setDefaultLessonCount(2);
        c.setSubjectCode("C" + id); c.setTeachingClass("教学班" + id); c.setScheduleExcluded(true); return c;
    }
    @BeforeEach void fixture() {
        semester.setId(1L); first = course(11, "GIS开发大赛实训"); second = course(12, "另一门课");
        when(courses.findBySemesterIdAndIsActive(1L, 1)).thenAnswer(call -> List.of(first, second));
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of());
        when(rules.getSavedRules(semester)).thenReturn(ScheduleRules.defaults());
    }
    ScheduleSaveRequest request(Long... ids) {
        var r = new ScheduleSaveRequest(); r.setParticipatingCourseIds(List.of(ids)); r.setPlacements(List.of()); return r;
    }
    void confirm(ScheduleSaveRequest r) {
        var p = service.preview(semester, r); r.setExclusionsVersion(p.version());
        r.setConfirmedParticipationCourseIds(p.courses().stream().map(ScheduleExclusionSettings.ExcludedCourse::courseId).toList());
    }
    @Test void previewListsEveryAffectedTeachingTaskWithoutChangingEntities() {
        var p = service.preview(semester, request(11L, 12L));
        assertEquals(2, p.courses().size()); assertEquals("C11", p.courses().get(0).courseCode());
        assertEquals("GIS开发大赛实训", p.courses().get(0).courseName());
        assertTrue(first.isScheduleExcluded()); verify(courses, never()).saveAll(any());
    }
    @Test void unconfirmedRestorationRejectsBeforeWrites() {
        assertThrows(BusinessException.class, () -> service.restore(semester, request(11L), false));
        assertTrue(first.isScheduleExcluded()); verify(courses, never()).saveAll(any());
    }
    @Test void exactConfirmationRestoresOnlyListedCourses() {
        var r = request(11L); confirm(r); service.restore(semester, r, false);
        assertFalse(first.isScheduleExcluded()); assertTrue(second.isScheduleExcluded());
        verify(courses).saveAll(List.of(first));
    }
    @Test void changedExclusionVersionRejectsRatherThanSilentlyAcceptingNewScope() {
        var r = request(11L); confirm(r); second.setScheduleExcluded(false);
        assertThrows(BusinessException.class, () -> service.restore(semester, r, false)); assertTrue(first.isScheduleExcluded());
    }
    @Test void courseMetadataChangesRequireNewConfirmation() {
        var r = request(11L); confirm(r); first.setTeacherName("新教师");
        assertThrows(BusinessException.class, () -> service.restore(semester, r, false));
    }
    @Test void confirmingSubsetOrExtraCourseRejects() {
        var r = request(11L, 12L); confirm(r); r.setConfirmedParticipationCourseIds(List.of(11L));
        assertThrows(BusinessException.class, () -> service.restore(semester, r, false));
        var extra = request(11L); confirm(extra); extra.setConfirmedParticipationCourseIds(List.of(11L, 12L));
        assertThrows(BusinessException.class, () -> service.restore(semester, extra, false));
    }
    @Test void duplicateConfirmationRejects() {
        var r = request(11L); confirm(r); r.setConfirmedParticipationCourseIds(List.of(11L, 11L));
        assertThrows(BusinessException.class, () -> service.restore(semester, r, false));
    }
    @Test void duplicateRequestedCoursesRejects() {
        assertThrows(BusinessException.class, () -> service.preview(semester, request(11L, 11L)));
    }
    @Test void foreignOrDeletedCourseRejects() {
        assertThrows(BusinessException.class, () -> service.preview(semester, request(99L)));
    }
    @Test void automaticConcentratedPracticeCannotBeRestored() {
        first.setCourseName("专业实习"); assertThrows(BusinessException.class, () -> service.preview(semester, request(11L)));
    }
    @Test void runningSolverRejectsScopeChanges() {
        var r = request(11L); confirm(r); when(jobs.existsBySemesterIdAndStatusIn(any(), any())).thenReturn(true);
        assertThrows(BusinessException.class, () -> service.restore(semester, r, false)); assertTrue(first.isScheduleExcluded());
    }
    @Test void noAffectedCoursesNeedsNoConfirmation() {
        first.setScheduleExcluded(false); service.restore(semester, request(11L), false);
        verify(courses, never()).saveAll(any());
    }
    @Test void placementsAlsoRequireExplicitRestorationConfirmation() {
        var r = request(); var p = new PlacementDTO(); p.setCourseId(11L); r.setPlacements(List.of(p));
        assertEquals(1, service.preview(semester, r).courses().size());
        assertThrows(BusinessException.class, () -> service.restore(semester, r, false));
    }
    @Test void multipleClassesDoNotDuplicateAffectedCourse() {
        var r = request(11L); var a = new PlacementDTO(); a.setCourseId(11L); var b = new PlacementDTO(); b.setCourseId(11L);
        r.setPlacements(List.of(a, b)); assertEquals(1, service.preview(semester, r).courses().size());
    }
    @Test void equalNamesRemainTwoDistinctAffectedTeachingTasks() {
        second.setCourseName(first.getCourseName()); assertEquals(2, service.preview(semester, request(11L, 12L)).courses().size());
    }
    @Test void effectiveScopeUsesCopiesAndPreservesOriginalExclusions() {
        var original = Map.of(11L, first, 12L, second);
        var effective = ScheduleParticipationSupport.effectiveCourses(original, List.of(11L));
        assertFalse(effective.get(11L).isScheduleExcluded()); assertTrue(first.isScheduleExcluded());
        assertSame(second, effective.get(12L)); assertEquals(first.getClassGroup(), effective.get(11L).getClassGroup());
    }
    @Test void invalidSavedScheduleBlocksDraftRestorationBeforeChangingScope() {
        var e = new com.icss.backend.modules.schedule.entity.ManualScheduleEntry(); e.setCourseId(12L); e.setClassName("错误班级");
        e.setDay("周一"); e.setStartUnit(1); e.setSpanUnits(2);
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(e));
        var r = request(11L); confirm(r);
        assertThrows(BusinessException.class, () -> service.restore(semester, r, true)); assertTrue(first.isScheduleExcluded());
    }
}
