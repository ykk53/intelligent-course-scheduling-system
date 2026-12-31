package com.icss.backend.modules.schedule;

import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.ScheduleAnalysisService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentSnapshotPeriodLoadsTest {
    @Test void equalDayCountsDoNotHideDifferentDistributionOrWeekendRest() {
        var first=analysis.analyzeSnapshot(List.of(row("周一",1,2),row("周三",1,2),row("周五",1,2)),courses,ScheduleRules.defaults(),"","验收241").distribution();
        var second=analysis.analyzeSnapshot(List.of(row("周一",1,2),row("周二",1,2),row("周三",1,2)),courses,ScheduleRules.defaults(),"","验收241").distribution();
        assertEquals(List.of(1,3,5),first.teachingDays());assertEquals(3,first.teachingDayCount());assertEquals(3,second.teachingDayCount());
        assertEquals(List.of(2,4),first.freeWeekdays());assertEquals(List.of(2,4,6,7),first.freeDays());
        assertEquals(1,first.longestFreeWeekdayRun());assertEquals(2,first.longestFreeWeekRun());
        assertEquals(2,second.longestFreeWeekdayRun());assertEquals(4,second.longestFreeWeekRun());
        assertEquals(List.of("周二","周四","周六至周日"),first.freeWeekRuns().stream().map(ScheduleSnapshotAnalysis.DayRun::label).toList());
        assertEquals(List.of(1,1,2),first.freeWeekRuns().stream().map(ScheduleSnapshotAnalysis.DayRun::dayCount).toList());
        assertEquals(List.of(4,5,6,7),second.freeWeekRuns().get(0).days());
        assertEquals("周四至周日",second.freeWeekRuns().get(0).label());
        var empty=analysis.analyzeSnapshot(List.of(),courses,ScheduleRules.defaults(),"","").distribution();
        assertEquals(0,empty.teachingDayCount());assertEquals(5,empty.longestFreeWeekdayRun());assertEquals(7,empty.longestFreeWeekRun());
    }
    final ScheduleAnalysisService analysis=new ScheduleAnalysisService(null,null,null,null,null);
    final Map<Long,Course> courses=new HashMap<>();
    AgentSnapshotPeriodLoadsTest() {var course=new Course();course.setId(1L);course.setCourseName("算法");course.setTeacherName("教师");courses.put(1L,course);}
    PlacementDTO row(String day,int start,int span) {var row=new PlacementDTO();row.setCourseId(1L);row.setClassName("验收241");row.setDay(day);row.setStartUnit(start);row.setSpan(span);return row;}
    @Test void crossingBlockIsSplitByActualPeriodsRatherThanAssignedEntirelyToItsStartingPart() {
        var result=analysis.analyzeSnapshot(List.of(row("周一",1,2),row("周五",5,2),row("周五",7,2)),courses,ScheduleRules.legacy(),"","验收241");
        var friday=result.dailyLoads().get(4);assertEquals(2,friday.classBlockCount());assertEquals(4,friday.classPeriodCount());
        var morning=friday.partLoads().get(0);assertEquals("上午",morning.partName());assertEquals(1,morning.classPeriodCount());assertEquals(List.of(5),morning.occupiedPeriods());
        var afternoon=friday.partLoads().get(1);assertEquals("下午",afternoon.partName());assertEquals(3,afternoon.classPeriodCount());assertEquals(List.of(6,7,8),afternoon.occupiedPeriods());assertEquals(3,afternoon.longestConsecutivePeriodCount());
        assertEquals(1,morning.classBlockCount());assertEquals(2,afternoon.classBlockCount());
        assertEquals(0,friday.unmappedPeriodCount());assertTrue(result.dailyLoads().get(2).partLoads().isEmpty());
        assertEquals(List.of(5,6,7,8),friday.occupiedPeriods());assertEquals(4,friday.longestConsecutivePeriodCount());
        assertEquals(3,result.metrics().getMorningPeriods());assertEquals(3,result.metrics().getAfternoonPeriods());
    }
    @Test void changingRuleBoundaryChangesSplitWithoutChangingWholeDayTotal() {
        var rows=List.of(row("周五",5,2),row("周五",7,2));
        var friday=analysis.analyzeSnapshot(rows,courses,ScheduleRules.defaults(),"","验收241").dailyLoads().get(4);
        assertEquals(4,friday.classPeriodCount());assertEquals(1,friday.partLoads().size());
        assertEquals("下午",friday.partLoads().get(0).partName());assertEquals(4,friday.partLoads().get(0).classPeriodCount());
        assertEquals(List.of(5,6,7,8),friday.partLoads().get(0).occupiedPeriods());
    }
    @Test void cumulativeClassPeriodsAndUnionOfOccupiedPeriodsAreDistinctForMultipleClasses() {
        var first=row("周五",6,2);var second=row("周五",6,2);second.setClassName("验收242");
        var friday=analysis.analyzeSnapshot(List.of(first,second),courses,ScheduleRules.legacy(),"","").dailyLoads().get(4);
        assertEquals(4,friday.classPeriodCount());assertEquals(4,friday.partLoads().get(0).classPeriodCount());
        assertEquals(List.of(6,7),friday.partLoads().get(0).occupiedPeriods());assertEquals(2,friday.partLoads().get(0).longestConsecutivePeriodCount());
        assertEquals(List.of(6,7),friday.occupiedPeriods());assertEquals(2,friday.longestConsecutivePeriodCount());
    }
}
