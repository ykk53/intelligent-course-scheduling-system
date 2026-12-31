package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.solver.SolverFactory;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TimetableBoundaryRegressionTest {
    static TimetableSolution problem(int morning,int afternoon,int evening,boolean overlap,boolean cross,int... spans) {
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(morning,afternoon,evening),overlap,cross,1L);
        var slots=new ArrayList<Timeslot>();
        for(int d=1;d<=5;d++) for(int p=1;p<=rules.totalPeriods();p++) {
            Timeslot slot=new Timeslot();slot.setId((long)slots.size()+1);slot.setDayOfWeek(d);slot.setPeriodNumber(p);slots.add(slot);
        }
        var lessons=new ArrayList<Lesson>();
        for(int i=0;i<spans.length;i++) {
            Teacher teacher=new Teacher();teacher.setId((long)i+1);teacher.setName("教师"+i);
            Course course=new Course();course.setId((long)i+1);course.setCourseName("课程"+i);
            TeachingTask task=new TeachingTask();task.setId((long)i+1);task.setTeacher(teacher);task.setCourse(course);
            Lesson lesson=new Lesson();lesson.setId((long)i+1);lesson.setTeacherId(teacher.getId());lesson.setTeachingTask(task);
            lesson.setSpanUnits(spans[i]);lesson.setClassGroupIds("1");lesson.setClassGroupNames("测试班");lessons.add(lesson);
        }
        ScheduleRuleSupport.attach(lessons,slots,rules);
        return new TimetableSolution(slots,lessons.stream().map(l->l.getTeachingTask().getTeacher()).toList(),List.of(),List.of(),new ScheduleSolveOptions(),lessons);
    }
    @Test void consecutive_shouldRespectBothLunchAndEveningBoundaries() {
        var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig());
        var scores=ScoreManager.<TimetableSolution,ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore>create(factory);
        for(int[] parts:List.of(new int[]{4,4,4},new int[]{5,4,3},new int[]{6,6,6})) {
            for(boolean cross:List.of(false,true)) for(int end:List.of(parts[0],parts[0]+parts[1])) {
                var source=problem(parts[0],parts[1],parts[2],false,cross,1,1);
                var a=source.getLessons().get(0);var b=source.getLessons().get(1);
                b.setTeacherId(a.getTeacherId());b.getTeachingTask().getCourse().setCourseName(a.getTeachingTask().getCourse().getCourseName());
                a.setPreferConsecutiveLessonsEnabled(true);b.setPreferConsecutiveLessonsEnabled(true);
                a.setTimeslot(source.getTimeslots().get(end-1));b.setTimeslot(source.getTimeslots().get(end));
                long reward=scores.explain(source).getConstraintMatchTotalMap().values().stream()
                    .filter(t->t.getConstraintName().equals("Prefer consecutive lessons")).mapToLong(t->t.getScore().softScore(TimetableScorePolicy.PREFERENCE)).sum();
                assertEquals(cross?TimetableScorePolicy.CONSECUTIVE_WEIGHT:0,reward,"cross="+cross+" boundary="+end);
            }
        }
    }
    @Test void feasibilityCopy_shouldKeepNecessaryEveningCandidates() {
        var source=problem(4,4,4,true,false,Collections.nCopies(11,3).stream().mapToInt(Integer::intValue).toArray());
        var copy=new PrioritizedTimetableSolver(null,null).feasibilityProblem(source);
        assertNotNull(copy);
        assertTrue(copy.getLessons().get(0).getTimeslotRange().stream().anyMatch(s->s.getPeriodNumber()==9));
    }
    @Test void sparseStarts_shouldNotConfuseCandidateCountWithOccupiedCapacity() {
        var source=problem(4,4,4,false,false,4,4,4,4,4,4,4,4,4,4);
        source.setTimeslots(source.getTimeslots().stream().filter(s->s.getPeriodNumber()==1 || s.getPeriodNumber()==5).toList());
        ScheduleRuleSupport.attach(source.getLessons(),source.getTimeslots(),source.getLessons().get(0).getScheduleRules());
        assertNotNull(new PrioritizedTimetableSolver(null,null).feasibilityProblem(source));
    }
    @Test void feasibilityCopy_shouldPreserveRestrictedDaysAndSourceAssignments() {
        var source=problem(4,4,4,false,false,2,2,2,2,2,2,2,2);
        for(int i=0;i<source.getLessons().size();i++) {
            var lesson=source.getLessons().get(i);
            lesson.setTimeslotRange(lesson.getTimeslotRange().stream().filter(s->s.getDayOfWeek()<=4).toList());
            lesson.setTimeslot(source.getTimeslots().get((i/2)*12+(i%2)*2));
        }
        var copy=new PrioritizedTimetableSolver(null,null).feasibilityProblem(source);
        assertNotNull(copy);
        for(int i=0;i<source.getLessons().size();i++) {
            assertNotSame(source.getLessons().get(i),copy.getLessons().get(i));
            assertEquals(source.getLessons().get(i).getTimeslotRange(),copy.getLessons().get(i).getTimeslotRange());
            assertEquals(source.getLessons().get(i).getTimeslot(),copy.getLessons().get(i).getTimeslot());
        }
    }
    @Test void feasibilityCopy_shouldRetainPinnedSlotsWithoutBalanceGates() {
        var source=problem(4,4,4,false,false,1,1,1,1,1,1,1,1,1,1);
        for(int i=0;i<10;i++) source.getLessons().get(i).setTimeslot(source.getTimeslots().get((i/2)*12+(i%2)*2));
        source.getLessons().forEach(l->l.setPinned(true));
        var copy=new PrioritizedTimetableSolver(null,null).feasibilityProblem(source);
        assertNotNull(copy);
        assertTrue(copy.getLessons().stream().allMatch(Lesson::isPinned));
        assertEquals(source.getLessons().stream().map(Lesson::getTimeslot).toList(),copy.getLessons().stream().map(Lesson::getTimeslot).toList());
    }
}
