package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.impl.TheoryLabBindingServiceImpl;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TheoryLabBindingServiceTest {
    CourseRepository courses=mock(CourseRepository.class);
    SemesterRepository semesters=mock(SemesterRepository.class);
    ScheduleJobRepository jobs=mock(ScheduleJobRepository.class);
    ManualScheduleEntryRepository entries=mock(ManualScheduleEntryRepository.class);
    ScheduleRuleService rules=mock(ScheduleRuleService.class);
    TheoryLabBindingServiceImpl service=new TheoryLabBindingServiceImpl(courses,semesters,jobs,entries,rules,new ObjectMapper());
    Course theory,lab;
    @BeforeEach void fixture() {
        Semester semester=new Semester();semester.setId(1L);semester.setCode("test");semester.setNeedsSchedule(1);
        when(semesters.findByCode("test")).thenReturn(Optional.of(semester));
        when(semesters.findByCodeForUpdate("test")).thenReturn(Optional.of(semester));
        theory=TheoryLabBindingSupportTest.course(1,"班",2);lab=TheoryLabBindingSupportTest.course(2,"班A",2);
        when(courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(theory,lab));
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of());
        when(rules.getSavedRules(semester)).thenReturn(ScheduleRules.defaults());
    }
    TheoryLabBindingRequest request(List<Long> selected) { return new TheoryLabBindingRequest(selected,service.getSettings("test").version()); }
    @Test void overThreeDefaultsTogetherAndSelectionCanBeSavedAndReversed() {
        assertTrue(service.getSettings("test").courses().get(0).bound());
        var selected=service.updateSettings("test",request(List.of(1L)));assertTrue(selected.courses().get(0).bound());
        var reverted=service.updateSettings("test",request(List.of()));assertFalse(reverted.courses().get(0).bound());
    }
    @Test void staleDialogAndChangedSourceAreRejected() {
        var stale=request(List.of(1L));theory.setDefaultLessonCount(3);
        assertThrows(BusinessException.class,()->service.updateSettings("test",stale));
        verify(courses,never()).saveAll(any());
    }
    @Test void foreignAndRepeatedIdsAreRejectedBeforeWrite() {
        for(var ids:List.of(List.of(2L),List.of(999L),List.of(1L,1L))) {
            assertThrows(BusinessException.class,()->service.updateSettings("test",request(ids)));
        }
        verify(courses,never()).saveAll(any());
    }
    @Test void twoAndThreePeriodPairsAreSelectableAndPersistBothModesAndDifferentDay() {
        for (int[] counts : List.of(new int[]{1,1},new int[]{2,1},new int[]{1,2})) {
            theory.setDefaultLessonCount(counts[0]); lab.setDefaultLessonCount(counts[1]); theory.setTheoryLabBound(true);
            var initial=service.getSettings("test").courses().get(0);
            assertFalse(initial.automatic()); assertTrue(initial.bound());
            String version=service.getSettings("test").version();
            var apart=service.updateSettings("test",options(counts[0],counts[1],true,true)).courses().get(0);
            assertFalse(apart.automatic()); assertFalse(apart.bound()); assertTrue(apart.differentDay());
            assertFalse(service.getSettings("test").courses().get(0).bound());
            assertNotEquals(version,service.getSettings("test").version());
            var together=service.updateSettings("test",options(counts[0],counts[1],false,false)).courses().get(0);
            assertTrue(together.bound()); assertFalse(together.differentDay());
            assertFalse(service.updateSettings("test",request(List.of())).courses().get(0).bound());
            assertTrue(service.updateSettings("test",request(List.of(1L))).courses().get(0).bound());
        }
    }
    @Test void timedCoursesRemainAbsentAndCannotBeSubmittedAsBindingOptions() {
        lab.setDefaultLessonCount(1); theory.setTaskTimeText("星期一第1-2节{1-16周}");
        assertTrue(service.getSettings("test").courses().isEmpty());
        assertThrows(BusinessException.class,()->service.updateSettings("test",options(2,1,true,false)));
        assertTrue(theory.isTheoryLabBound()); verify(courses,never()).saveAll(any());
    }
    @Test void smallPairModeChangesKeepExistingManualPositionsAndRejectNewDifferentDay() {
        lab.setDefaultLessonCount(1);
        var first=new ManualScheduleEntry(); first.setCourseId(1L); first.setClassName("甲班"); first.setDay("周一"); first.setStartUnit(1); first.setSpanUnits(2);
        var second=new ManualScheduleEntry(); second.setCourseId(2L); second.setClassName("甲班"); second.setDay("周三"); second.setStartUnit(5); second.setSpanUnits(1);
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(first,second));
        assertFalse(service.updateSettings("test",options(2,1,true,false)).courses().get(0).bound());
        assertTrue(service.updateSettings("test",options(2,1,false,false)).courses().get(0).bound());
        assertEquals("周三",second.getDay()); assertEquals(5,second.getStartUnit());
        assertThrows(BusinessException.class,()->service.updateSettings("test",options(2,1,true,true)));
        assertEquals(2,theory.getDefaultLessonCount()); assertFalse(theory.isTheoryLabDifferentDay());
    }
    @Test void runningJobPreventsMutation() {
        when(jobs.existsBySemesterIdAndStatusIn(1L,List.of("pending","running"))).thenReturn(true);
        assertThrows(BusinessException.class,()->service.updateSettings("test",request(List.of(1L))));
        assertTrue(theory.isTheoryLabBound());
    }
    @Test void oversizedGroupIsRejectedEvenWithCrossingAllowed() {
        theory.setDefaultLessonCount(4);lab.setDefaultLessonCount(3);
        assertThrows(BusinessException.class,()->service.updateSettings("test",request(List.of(1L))));
        verify(courses,never()).saveAll(any());
    }
    @Test void alreadySeparatedScheduleMustBeMovedBackBeforeEnablingBinding() {
        var entry=new ManualScheduleEntry();entry.setCourseId(1L);entry.setClassName("甲班");entry.setDay("周一");entry.setStartUnit(1);entry.setSpanUnits(2);
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(entry));
        var error=assertThrows(BusinessException.class,()->service.updateSettings("test",request(List.of(1L))));
        assertTrue(error.getMessage().contains("移回待排池"));verify(courses,never()).saveAll(any());
    }
    @Test void unknownSemesterReturnsEmptyReadAndRejectsWrite() {
        when(semesters.findByCode("missing")).thenReturn(Optional.empty());
        when(semesters.findByCodeForUpdate("missing")).thenReturn(Optional.empty());
        assertTrue(service.getSettings("missing").courses().isEmpty());
        assertThrows(BusinessException.class,()->service.updateSettings("missing",request(List.of())));
    }
    TheoryLabBindingRequest options(int theoryUnits, int labUnits, boolean separate, boolean differentDay) {
        return new TheoryLabBindingRequest(null, service.getSettings("test").version(), List.of(
                new TheoryLabBindingRequest.CourseOption(1L, theoryUnits, labUnits, separate, differentDay)));
    }
    @Test void redistributesBothWaysWithoutChangingTotalHoursAndPersistsDifferentDay() {
        theory.setDefaultLessonCount(3); lab.setDefaultLessonCount(1);
        int hours = theory.getTotalHours() + lab.getTotalHours();
        var saved = service.updateSettings("test", options(2, 2, true, true)).courses().get(0);
        assertFalse(saved.bound()); assertTrue(saved.differentDay()); assertEquals(2, saved.theoryUnits());
        assertEquals(2, saved.labUnits()); assertEquals(hours, theory.getTotalHours() + lab.getTotalHours());
        saved = service.updateSettings("test", options(3, 1, false, false)).courses().get(0);
        assertTrue(saved.bound()); assertFalse(saved.differentDay()); assertEquals(3, saved.theoryUnits());
    }
    @Test void invalidTotalsAndBoundDifferentDayFailWithoutMutatingEntities() {
        for (int[] counts : List.of(new int[]{0,4}, new int[]{3,2}, new int[]{Integer.MAX_VALUE,Integer.MAX_VALUE}))
            assertThrows(BusinessException.class, () -> service.updateSettings("test", options(counts[0], counts[1], true, false)));
        assertThrows(BusinessException.class, () -> service.updateSettings("test", options(2,2,false,true)));
        assertEquals(2, theory.getDefaultLessonCount()); verify(courses, never()).saveAll(any());
    }
    @Test void exceedingMaximumDefaultsApartAndRefusesLeftMoveWithCrossPeriodEnabled() {
        theory.setDefaultLessonCount(3); lab.setDefaultLessonCount(3);
        var row = service.getSettings("test").courses().get(0);
        assertTrue(row.forcedSeparate()); assertFalse(row.bound());
        assertEquals(0, service.updateSettings("test", options(3,3,true,true)).courses().get(0).totalUnits() - 6);
        assertThrows(BusinessException.class, () -> service.updateSettings("test", options(3,3,false,false)));
    }
    @Test void changedTimeRulesInvalidateDialog() {
        var request = options(2,2,true,true);
        when(rules.getSavedRules(any())).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3), false,false,9L));
        assertThrows(BusinessException.class, () -> service.updateSettings("test", request));
    }
    @Test void durationChangeWithExistingScheduleIsRejected() {
        var entry=new ManualScheduleEntry();entry.setCourseId(1L);entry.setClassName("甲班");entry.setDay("周一");entry.setStartUnit(1);entry.setSpanUnits(2);
        when(entries.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(List.of(entry));
        assertThrows(BusinessException.class, () -> service.updateSettings("test", options(3,1,true,false)));
        assertEquals(2, theory.getDefaultLessonCount());
    }

}
