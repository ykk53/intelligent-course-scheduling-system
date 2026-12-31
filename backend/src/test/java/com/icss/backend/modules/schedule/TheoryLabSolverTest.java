package com.icss.backend.modules.schedule;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.SolverConfig;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.time.Duration;
import java.util.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TheoryLabSolverTest {
    static List<Timeslot> slots() {
        return IntStream.range(0, 90).mapToObj(i -> { var s = new Timeslot();
            s.setId(1000L + i * 7); s.setDayOfWeek(i / 18 + 1); s.setPeriodNumber(i % 18 + 1); return s; }).toList();
    }
    static Lesson lesson(long id, Course course) {
        Teacher teacher = new Teacher(); teacher.setId(10L); teacher.setName("教师甲"); teacher.setIsActive(1);
        var task = new TeachingTask(); task.setId(id); task.setCourse(course); task.setTeacher(teacher); task.setWeeksText("1-16");
        ClassGroup group = new ClassGroup(); group.setId(1L); group.setClassName("甲班");
        var assignment = new TeachingTaskClass(); assignment.setClassGroup(group); task.setClassAssignments(List.of(assignment));
        Lesson result = new LessonGenerator().generateForTask(task).get(0); result.setId(id); return result;
    }
    static List<Lesson> pair(int theory, int lab, boolean bound) {
        Course t = TheoryLabBindingSupportTest.course(1,"班",theory), l = TheoryLabBindingSupportTest.course(2,"班A",lab);
        t.setTheoryLabBound(bound); return new ArrayList<>(List.of(lesson(1,t),lesson(2,l)));
    }
    static SolverFactory<TimetableSolution> factory(long seed) {
        return SolverFactory.create(new SolverConfig().withSolutionClass(TimetableSolution.class).withEntityClasses(Lesson.class)
                .withConstraintProviderClass(TimetableConstraintProvider.class).withRandomSeed(seed).withTerminationSpentLimit(Duration.ofMillis(300)));
    }
    @Test void solveAcrossSeedsAndThresholdsExpandsIntoTwoOrderedRecordsWithIdenticalScore() {
        for (int seed=1;seed<=4;seed++) for(int[] counts:List.of(new int[]{1,1},new int[]{2,1},new int[]{2,2},new int[]{3,2})) {
            var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),true,true,4L);
            List<Lesson> raw=pair(counts[0],counts[1],true); raw.forEach(l -> l.setScheduleRules(rules));
            raw.forEach(l -> {l.setSameCourseSameDayEnabled(true);l.setPreferConsecutiveLessonsEnabled(true);l.setMatchHistoricalTimetableEnabled(true);});
            var blocks=TheoryLabLessonSupport.combine(raw);
            var active=ScheduleRuleSupport.attach(blocks,slots(),rules);
            assertEquals(1,blocks.size()); assertEquals(counts[0]+counts[1],blocks.get(0).getSpanUnits());
            var solution=factory(seed).buildSolver().solve(new TimetableSolution(active,List.of(),List.of(),List.of(),new ScheduleSolveOptions(),blocks));
            assertEquals(0,solution.getScore().hardScore(0));
            var expanded=TheoryLabLessonSupport.expand(solution.getLessons(),active);
            TheoryLabLessonSupport.validate(expanded,rules); assertEquals(2,expanded.size());
            assertNotEquals(expanded.get(0).getTeachingTask().getCourse().getId(),expanded.get(1).getTeachingTask().getCourse().getId());
            var score=ScoreManager.<TimetableSolution,BendableLongScore>create(factory(seed)).updateScore(
                    new TimetableSolution(active,List.of(),List.of(),List.of(),new ScheduleSolveOptions(),expanded));
            assertEquals(score,solution.getScore(),"Binding must not change the existing score calculation");
        }
    }
    @Test void unselectedOverThreeStaysSeparateAndLargeIndividualDurationIsNotClamped() {
        assertEquals(2,TheoryLabLessonSupport.combine(pair(2,2,false)).size());
        assertEquals(6,pair(6,1,false).get(0).getSpanUnits());
    }
    @Test void boundScorePreservesSeparateHistoricalMatchesAndTeacherPreferences() {
        var raw=pair(2,1,true);var rules=ScheduleRules.defaults();
        raw.forEach(l -> {l.setScheduleRules(rules);l.setSameCourseSameDayEnabled(true);
            l.setPreferConsecutiveLessonsEnabled(true);l.setMatchHistoricalTimetableEnabled(true);});
        raw.get(0).setTimeslot(slots().get(0));raw.get(1).setTimeslot(slots().get(2));
        var history=List.of(
                new HistoricalTimetablePreference(HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME,"甲班","地理信息系统","教师甲",1,1,2,3),
                new HistoricalTimetablePreference(HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME,"甲班","地理信息系统","教师甲",1,3,1,3));
        TeacherPreference prefer=new TeacherPreference();prefer.setTeacher(raw.get(0).getTeachingTask().getTeacher());
        prefer.setDayOfWeek(1);prefer.setPeriodLabel("2");prefer.setPreferenceLevel(2);
        TeacherPreference forbid=new TeacherPreference();forbid.setTeacher(raw.get(0).getTeachingTask().getTeacher());
        forbid.setDayOfWeek(1);forbid.setPeriodLabel("3");forbid.setPreferenceLevel(-1);
        var manager=ScoreManager.<TimetableSolution,BendableLongScore>create(factory(1));
        var original=manager.updateScore(new TimetableSolution(slots(),List.of(),List.of(prefer,forbid),history,new ScheduleSolveOptions(),raw));
        assertTrue(original.softScore(TimetableScorePolicy.PREFERENCE)>0);assertEquals(-1,original.hardScore(0));
        var bound=manager.updateScore(new TimetableSolution(slots(),List.of(),List.of(prefer,forbid),history,new ScheduleSolveOptions(),TheoryLabLessonSupport.combine(raw)));
        assertEquals(original,bound);
    }
    @Test void candidatesExcludeCrossPartStartsAndMissingRealLabStart() {
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),true,true,1L);
        var blocks=TheoryLabLessonSupport.combine(pair(2,1,true));
        var active=ScheduleRuleSupport.attach(blocks,slots(),rules);
        assertFalse(blocks.get(0).getTimeslotRange().stream().anyMatch(s -> List.of(3,4,7,8,11,12).contains(s.getPeriodNumber())));
        var missing=slots().stream().filter(s -> !(s.getDayOfWeek()==1 && s.getPeriodNumber()==3)).toList();
        ScheduleRuleSupport.attach(blocks,missing,rules);
        assertFalse(blocks.get(0).getTimeslotRange().stream().anyMatch(s -> s.getDayOfWeek()==1 && s.getPeriodNumber()==1));
        assertFalse(active.isEmpty());
    }
    @Test void fixedPairRemainsFixedAndPartialOrBrokenPinsAreRejected() {
        var raw=pair(2,1,true); var rules=ScheduleRules.defaults();
        raw.forEach(l -> {l.setScheduleRules(rules);l.setPinned(true);});
        raw.get(0).setTimeslot(slots().get(0));raw.get(1).setTimeslot(slots().get(2));
        var combined=TheoryLabLessonSupport.combine(raw);assertTrue(combined.get(0).isPinned());
        assertEquals(2,combined.size(),"Already placed courses remain independent pinned lessons");
        var expanded=TheoryLabLessonSupport.expand(combined,slots());assertEquals(1,expanded.get(0).getTimeslot().getPeriodNumber());
        assertEquals(3,expanded.get(1).getTimeslot().getPeriodNumber());
        var partial=pair(2,1,true);partial.get(0).setPinned(true);
        assertThrows(BusinessException.class,()->TheoryLabLessonSupport.combine(partial));
    }
    @Test void oversizedPairIsAutomaticallySeparatedBeforeSearch() {
        var blocks=TheoryLabLessonSupport.combine(pair(4,3,true));
        assertEquals(2, blocks.size());
        assertDoesNotThrow(()->ScheduleRuleSupport.attach(blocks,slots(),ScheduleRules.defaults()));
    }
    @Test void smallPairsStayIndependentWhenExplicitlySeparatedAndSupportPartialPlacement() {
        for (int[] counts : List.of(new int[]{1,1},new int[]{1,2},new int[]{2,1})) {
            var raw=pair(counts[0],counts[1],false);
            raw.get(0).setTimeslot(slots().get(0));
            var blocks=TheoryLabLessonSupport.combine(raw);
            assertEquals(2,blocks.size()); assertTrue(blocks.stream().allMatch(l -> l.getBoundLab()==null));
            assertDoesNotThrow(() -> TheoryLabLessonSupport.validate(raw,ScheduleRules.defaults()));
            assertEquals(counts[0],blocks.get(0).getSpanUnits()); assertEquals(counts[1],blocks.get(1).getSpanUnits());
        }
    }
    @Test void manualRelocationMovesOnlyDraggedCardAndObeysItsOwnSpan() {
        var raw=pair(2,1,false);raw.get(0).setTimeslot(slots().get(0));raw.get(1).setTimeslot(slots().get(2));
        var moved=TheoryLabLessonSupport.relocate(raw,2L,slots().get(24),slots(),ScheduleRules.defaults());
        assertEquals(raw.get(0),moved.get(0));assertEquals(1,moved.get(0).getTimeslot().getDayOfWeek());
        assertEquals(2,moved.get(1).getTimeslot().getDayOfWeek());assertEquals(7,moved.get(1).getTimeslot().getPeriodNumber());
        var split=TheoryLabLessonSupport.relocate(raw,2L,slots().get(23),slots(),ScheduleRules.defaults());
        assertEquals(6,split.get(1).getTimeslot().getPeriodNumber());
        assertThrows(BusinessException.class,()->TheoryLabLessonSupport.relocate(raw,1L,slots().get(11),slots(),ScheduleRules.defaults()));
    }
    @Test void separatedManualPairRemainsPinnedWhilePendingPairIsSearchedAsOneBlock() {
        var rules=ScheduleRules.defaults();
        for(int seed=1;seed<=4;seed++) {
            var raw=pair(2,1,false);raw.forEach(l -> {l.setScheduleRules(rules);l.getTeachingTask().getCourse().setClassGroup("甲班");});
            var first=new ManualScheduleEntry();first.setCourseId(1L);first.setClassName("甲班");first.setDay("周三");first.setStartUnit(5);first.setSpanUnits(2);
            var second=new ManualScheduleEntry();second.setCourseId(2L);second.setClassName("甲班");second.setDay("周五");second.setStartUnit(10);second.setSpanUnits(1);
            IncrementalScheduleSupport.pin(raw,List.of(first,second),slots(),1L,rules);
            var t=TheoryLabBindingSupportTest.course(3,"新班",2);var l=TheoryLabBindingSupportTest.course(4,"新班A",1);
            raw.add(lesson(-3,t));raw.add(lesson(-4,l));raw.forEach(part -> part.setScheduleRules(rules));
            var blocks=TheoryLabLessonSupport.combine(raw);assertEquals(3,blocks.size());
            assertEquals(1,blocks.stream().filter(b -> b.getBoundLab()!=null).count());
            var active=ScheduleRuleSupport.attach(blocks,slots(),rules);
            var solution=factory(seed).buildSolver().solve(new TimetableSolution(active,List.of(),List.of(),List.of(),new ScheduleSolveOptions(),blocks));
            assertEquals(0,solution.getScore().hardScore(0));
            var expanded=TheoryLabLessonSupport.expand(solution.getLessons(),active);TheoryLabLessonSupport.validate(expanded,rules);
            var byCourse=expanded.stream().collect(java.util.stream.Collectors.toMap(part -> part.getTeachingTask().getCourse().getId(),part -> part));
            assertEquals(3,byCourse.get(1L).getTimeslot().getDayOfWeek());assertEquals(5,byCourse.get(1L).getTimeslot().getPeriodNumber());
            assertEquals(5,byCourse.get(2L).getTimeslot().getDayOfWeek());assertEquals(10,byCourse.get(2L).getTimeslot().getPeriodNumber());
            assertEquals(byCourse.get(3L).getTimeslot().getDayOfWeek(),byCourse.get(4L).getTimeslot().getDayOfWeek());
            assertEquals(byCourse.get(3L).getTimeslot().getPeriodNumber()+2,byCourse.get(4L).getTimeslot().getPeriodNumber());
        }
    }
    @Test void differentDayIsHardAndSolveHonorsItAcrossSeedsIncludingPinnedTheory() {
        for (int seed=1;seed<=3;seed++) for(int[] counts:List.of(new int[]{1,1},new int[]{2,1},new int[]{1,2},new int[]{2,2})) {
            var raw=pair(counts[0],counts[1],false);var rules=ScheduleRules.defaults();
            raw.forEach(l -> l.setScheduleRules(rules));
            raw.get(0).getTeachingTask().getCourse().setTheoryLabDifferentDay(true);
            var active=ScheduleRuleSupport.attach(raw,slots(),rules);
            raw.get(0).setTimeslot(active.get(0)); raw.get(1).setTimeslot(active.get(2));
            var manager=ScoreManager.<TimetableSolution,BendableLongScore>create(factory(seed));
            assertEquals(-1,manager.updateScore(new TimetableSolution(active,List.of(),List.of(),List.of(),new ScheduleSolveOptions(),raw)).hardScore(0));
            assertThrows(BusinessException.class, () -> TheoryLabLessonSupport.validate(raw,rules));
            raw.get(0).setPinned(true); raw.get(1).setTimeslot(null);
            var solved=factory(seed).buildSolver().solve(new TimetableSolution(active,List.of(),List.of(),List.of(),new ScheduleSolveOptions(),raw));
            assertEquals(0,solved.getScore().hardScore(0));
            assertNotEquals(solved.getLessons().get(0).getTimeslot().getDayOfWeek(),solved.getLessons().get(1).getTimeslot().getDayOfWeek());
            TheoryLabLessonSupport.validate(solved.getLessons(),rules);
        }
    }

}
