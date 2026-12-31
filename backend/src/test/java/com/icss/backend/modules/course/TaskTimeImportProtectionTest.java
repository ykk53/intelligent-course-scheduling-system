package com.icss.backend.modules.course;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.PublicCourseSupport;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskTimeImportProtectionTest {
    Course course(long id) {var c=new Course();c.setId(id);c.setSemesterId(1L);c.setIsActive(1);c.setCourseName("程序设计");
        c.setTeacherName("教师"+id);c.setClassGroup("甲班");c.setDefaultLessonCount(2);c.setWeeksText("1-16周");
        c.setTeachingClass("P1");c.setSubjectCode("P1");c.setTaskTimeText("星期一第1-2节{1-16周}");return c;}
    PlacementDTO p(long id,int day,int first) {var p=new PlacementDTO();p.setCourseId(id);p.setClassName("甲班");p.setDay(PublicCourseSupport.DAYS.get(day-1));p.setStartUnit(first);p.setSpan(2);return p;}
    @Test void taskDefaultsUnlockedAndReturningToPoolDoesNotRestoreSourcePosition() {
        var c=course(1);assertFalse(c.isImportPositionLocked());assertTrue(PublicCourseSupport.protect(List.of(),List.of(c)).isEmpty());
        assertEquals(3,ManualScheduleValidator.validate(List.of(p(1,2,3)),Map.of(1L,c),1L,ScheduleRules.legacy()).get(0).getStartUnit());
    }
    @Test void unlockedPublicCanReturnToPoolAndLockedTaskCannot() {
        var c=course(1);c.setTaskTimeText(null);c.setPublicImportId(9L);c.setPublicDay(1);c.setPublicStartUnit(1);
        assertTrue(c.isImportPositionLocked());c.setImportPositionLocked(false);
        assertTrue(PublicCourseSupport.protect(List.of(),List.of(c)).isEmpty());
        c.setImportPositionLocked(true);assertEquals(1,PublicCourseSupport.protect(List.of(),List.of(c)).size());
        assertThrows(BusinessException.class,()->PublicCourseSupport.protect(List.of(p(1,2,1)),List.of(c)));
    }
    @Test void originalTaskOverlapCanBeSavedButNewOverlapCannotBypassRules() {
        var a=course(1);var b=course(2);var cs=Map.of(1L,a,2L,b);
        assertEquals(2,ManualScheduleValidator.validate(List.of(p(1,1,1),p(2,1,1)),cs,1L,ScheduleRules.legacy()).size());
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(p(1,2,1),p(2,2,1)),cs,1L,ScheduleRules.legacy()));
        b.setTeacherName(a.getTeacherName());assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(p(1,1,1),p(2,1,1)),cs,1L,ScheduleRules.legacy()));
    }
    @Test void disjointTaskWeeksCanSharePositionsAndTeacherWithoutFalseConflict() {
        var a=course(1);var b=course(2);a.setWeeksText("1-8周");b.setWeeksText("9-16周");b.setTeacherName(a.getTeacherName());
        assertEquals(2,ManualScheduleValidator.validate(List.of(p(1,2,3),p(2,2,3)),Map.of(1L,a,2L,b),1L,ScheduleRules.legacy()).size());
    }
    @Test void taskTypeAndIndependentIdentityDoNotChangeWhenCurrentPositionChanges() {
        var theory=course(1);var lab=course(2);lab.setTeachingClass("P1A");theory.setTaskHourType("理论");lab.setTaskHourType("实验");
        theory.setPublicDay(4);theory.setPublicStartUnit(8);
        assertFalse(TheoryLabBindingSupport.isExperimental(theory));assertTrue(TheoryLabBindingSupport.isExperimental(lab));
        assertTrue(TheoryLabBindingSupport.pairs(List.of(theory,lab)).isEmpty());
        theory.setTaskTimeText("");lab.setTaskTimeText("");lab.setTeacherName(theory.getTeacherName());
        assertEquals(1,TheoryLabBindingSupport.pairs(List.of(theory,lab)).size());
    }
    @Test void sourceSpanCannotBeShortenedWhileSaving() {
        var c=course(1);var p=p(1,2,1);p.setSpan(1);
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(p),Map.of(1L,c),1L,ScheduleRules.legacy()));
    }
    @Test void ordinaryExplicitLabTypeWithoutASuffixStillUsesTheOriginalFullTeachingClassKey() {
        var theory=course(1);var lab=course(2);theory.setTaskTimeText("");lab.setTaskTimeText("");
        theory.setTaskHourType("理论");lab.setTaskHourType("实验");lab.setTeacherName(theory.getTeacherName());
        assertEquals(1,TheoryLabBindingSupport.pairs(List.of(theory,lab)).size());
    }
}
