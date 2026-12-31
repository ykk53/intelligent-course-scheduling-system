package com.icss.backend.modules.course;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.PublicCourseSupport;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.util.ManualScheduleValidator;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PublicCourseProtectionTest {
    Course course(long id,boolean fixed) { Course c=new Course();c.setId(id);c.setSemesterId(1L);c.setIsActive(1);c.setClassGroup("A;B");
        c.setCourseName("课程"+id);c.setTeacherName("教师"+id);c.setDefaultLessonCount(2);c.setWeeksText("1-16周");c.setLocation("教室");
        if(fixed){c.setPublicImportId(1L);c.setPublicDay(1);c.setPublicStartUnit(1);}return c; }
    @Test void emptySaveRestoresEveryFixedClassAndRemainsIdempotent() {
        var c=course(1,true);var result=ManualScheduleValidator.validate(List.of(),Map.of(1L,c),1L,ScheduleRules.legacy());
        assertEquals(2,result.size());assertEquals(Set.of("A","B"),result.stream().map(PlacementDTO::getClassName).collect(java.util.stream.Collectors.toSet()));
        assertEquals(2,PublicCourseSupport.protect(result,List.of(c)).size());
    }
    @Test void changingFixedGeometryOrRoomFails() {
        var c=course(1,true);var p=PublicCourseSupport.protect(List.of(),List.of(c)).get(0);p.setStartUnit(3);
        assertThrows(BusinessException.class,()->PublicCourseSupport.protect(List.of(p),List.of(c)));
        p.setStartUnit(1);p.setRoomName("别的教室");assertThrows(BusinessException.class,()->PublicCourseSupport.protect(List.of(p),List.of(c)));
    }
    @Test void publicOrdinaryOverlapFollowsTheOverlapSwitchWithoutMovingPublicCourses() {
        var c=course(1,true);var normal=course(2,false);var p=new PlacementDTO();p.setCourseId(2L);p.setClassName("A");p.setDay("周一");p.setStartUnit(1);p.setSpan(2);
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),true,true,1L);
        var result=ManualScheduleValidator.validate(List.of(p),Map.of(1L,c,2L,normal),1L,rules);
        assertEquals(4,result.size());
        assertTrue(result.stream().filter(row->row.getCourseId().equals(1L)).allMatch(row->row.getDay().equals("周一") && row.getStartUnit()==1 && row.getSpan()==2));
        var disabled=new ScheduleRules(rules.periodCounts(),false,rules.allowCrossPeriod(),rules.version());
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(p),Map.of(1L,c,2L,normal),1L,disabled));
    }
    @Test void publicTaskOverlapAtAnAdjustedPositionCanBeSavedButTeacherConflictStillFails() {
        var c=course(1,true);var task=course(2,false);
        task.setTaskTimeText("星期二第3-4节{1-16周}");task.setImportPositionLocked(false);
        var p=new PlacementDTO();p.setCourseId(2L);p.setClassName("A");p.setDay("周一");p.setStartUnit(1);p.setSpan(2);
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),true,true,1L);
        assertEquals(4,ManualScheduleValidator.validate(List.of(p),Map.of(1L,c,2L,task),1L,rules).size());
        task.setTeacherName(c.getTeacherName());
        var error=assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(p),Map.of(1L,c,2L,task),1L,rules));
        assertTrue(error.getMessage().contains("教师"));
        assertTrue(error.getMessage().contains("时间冲突"));
    }
    @Test void disjointPublicWeeksCanShareSourcePositions() {
        var left=course(1,true);var right=course(2,true);left.setWeeksText("1-8周");right.setWeeksText("9-16周");
        assertEquals(4,ManualScheduleValidator.validate(List.of(),Map.of(1L,left,2L,right),1L,ScheduleRules.legacy()).size());
        right.setWeeksText("8-16周");assertEquals(4,ManualScheduleValidator.validate(List.of(),Map.of(1L,left,2L,right),1L,ScheduleRules.legacy()).size());
    }
    @Test void overlappingPublicEventsRemainFixedAndDoNotDependOnOrdinaryOverlapSwitch() {
        var left=course(1,true);var right=course(2,true);
        for(boolean overlap:List.of(false,true)) {
            var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),overlap,true,1L);
            assertEquals(4,ManualScheduleValidator.validate(List.of(),Map.of(1L,left,2L,right),1L,rules).size());
        }
        right.setTeacherName(left.getTeacherName());
        assertThrows(BusinessException.class,()->ManualScheduleValidator.validate(List.of(),Map.of(1L,left,2L,right),1L,ScheduleRules.legacy()));
    }
}
