package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.requirements.*;
import org.junit.jupiter.api.Test;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;
import static org.junit.jupiter.api.Assertions.*;

class RequirementProjectionCalibrationTest {
    @org.junit.jupiter.api.io.TempDir Path output;
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(SolverFactory.create(new TimefoldConfig().solverConfig()));
    TimetableSolution problem(int... spans){return TimetableBoundaryRegressionTest.problem(4,4,4,false,false,spans);}
    Timeslot slot(TimetableSolution p,int day,int period){return p.getTimeslots().stream().filter(s->s.getDayOfWeek()==day && s.getPeriodNumber()==period).findFirst().orElseThrow();}
    RequirementRule objective(String id,Kind kind,Set<Long> courses,int weight){return new RequirementRule(id,kind,Direction.PREFER,Priority.SPECIAL,Strength.NORMAL,"ALL",courses,Set.of(),Set.of(),0,weight,List.of("本次优先"),"EXPLICIT_TEXT",Priority.SPECIAL,"白名单目标");}
    Set<Long> ids(List<Lesson> lessons){return lessons.stream().map(l->l.getTeachingTask().getCourse().getId()).collect(Collectors.toSet());}
    void attach(TimetableSolution p,RequirementSet set){p.getLessons().forEach(l->l.setRequirements(set));p.setConstraintWeightOverrides(set.overrides());}
    @Test void relationProjectionCountsExactScopedPairOnceAndKeepsOutsideOrdinaryPairs() {
        var p=problem(1,1,1);p.getLessons().forEach(l->{l.getTeachingTask().getCourse().setCourseName("共同课程");l.setSameCourseSameDayEnabled(true);});
        for(int i=0;i<3;i++)p.getLessons().get(i).setTimeslot(slot(p,1,i+1));
        var before=SCORES.updateScore(p);
        var set=new RequirementSet(List.of(objective("r1",Kind.SAME_COURSE_DAY,ids(p.getLessons().subList(0,2)),4)),Map.of());attach(p,set);
        var after=SCORES.updateScore(p);assertEquals(4,after.softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));
        assertEquals(before.softScore(TimetableScorePolicy.PREFERENCE)-4,after.softScore(TimetableScorePolicy.PREFERENCE));
        assertEquals(0,after.hardScore(0));
    }
    @Test void dailyBalanceProjectionRemovesOnlyScopedPairAndGapProjectionKeepsHigherSingleGap() {
        var p=problem(1,1,1);for(int i=0;i<3;i++)p.getLessons().get(i).setTimeslot(slot(p,1,i+1));
        var before=SCORES.updateScore(p);attach(p,new RequirementSet(List.of(objective("r1",Kind.DAILY_BALANCE,ids(p.getLessons().subList(0,2)),1)),Map.of()));
        var after=SCORES.updateScore(p);assertEquals(-1,after.softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));assertEquals(before.softScore(TimetableScorePolicy.QUALITY)+20,after.softScore(TimetableScorePolicy.QUALITY));
        var gaps=problem(1,1);gaps.getLessons().get(0).setTimeslot(slot(gaps,1,1));gaps.getLessons().get(1).setTimeslot(slot(gaps,1,3));
        before=SCORES.updateScore(gaps);attach(gaps,new RequirementSet(List.of(objective("r1",Kind.INTRA_PART_GAP,ids(gaps.getLessons()),4)),Map.of()));
        after=SCORES.updateScore(gaps);assertEquals(-4,after.softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));assertEquals(before.softScore(TimetableScorePolicy.QUALITY)+80,after.softScore(TimetableScorePolicy.QUALITY));
        assertEquals(before.softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP),after.softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
    }
    @Test void finiteStrengthsResolveSameLayerOpposingPreferencesByMeasuredUnits() {
        var p=problem(2);var l=p.getLessons().get(0);Set<Integer> friday=Set.of(cell(5,5),cell(5,6),cell(5,7),cell(5,8));
        for(int avoidWeight:List.of(4,16)) {
            var avoid=new RequirementRule("avoid",Kind.PREFER_TIME,Direction.AVOID,Priority.SPECIAL,avoidWeight==4?Strength.NORMAL:Strength.FOCUS,"ALL",ids(p.getLessons()),Set.of(),friday,0,avoidWeight,List.of("避开"),"USER_EDIT",null,"");
            var prefer=new RequirementRule("prefer",Kind.PREFER_TIME,Direction.PREFER,Priority.SPECIAL,Strength.STRONG,"ALL",ids(p.getLessons()),Set.of(),friday,0,8,List.of("安排"),"USER_EDIT",null,"");
            attach(p,new RequirementSet(List.of(avoid,prefer),Map.of()));l.setTimeslot(slot(p,5,5));var fri=SCORES.updateScore(p);l.setTimeslot(slot(p,4,5));var thu=SCORES.updateScore(p);
            assertEquals(avoidWeight==4, fri.compareTo(thu)>0);
        }
    }
    @Test void reusableSeedsAcrossMultipleLoadsRecordBusinessMetricsForTwoFixedProfiles() throws Exception {
        List<Map<String,Object>> rows=new ArrayList<>();
        for(int size:List.of(6,12,24))for(long seed:List.of(20260519L,20260521L))for(boolean focus:List.of(false,true)) {
            int[] spans=new int[size];Arrays.fill(spans,2);var p=problem(spans);
            for(int i=0;i<size;i++){var lesson=p.getLessons().get(i);lesson.getTeachingTask().getCourse().setCourseName("课程组"+(i/4));
                var teacher=p.getLessons().get(i/4*4).getTeachingTask().getTeacher();lesson.getTeachingTask().setTeacher(teacher);lesson.setTeacherId(teacher.getId());}
            var courses=ids(p.getLessons());
            var time=new RequirementRule("time",Kind.PREFER_TIME,Direction.AVOID,Priority.SPECIAL,focus?Strength.FOCUS:Strength.NORMAL,"ALL",courses,Set.of(),Set.of(cell(5,5),cell(5,6),cell(5,7),cell(5,8)),0,focus?16:4,List.of("避开周五下午"),"USER_EDIT",null,"");
            var configured=new RequirementSet(List.of(time,objective("day",Kind.SAME_COURSE_DAY,courses,4),objective("consecutive",Kind.CONSECUTIVE,courses,4),objective("balance",Kind.DAILY_BALANCE,courses,1),objective("gaps",Kind.INTRA_PART_GAP,courses,4)),Map.of());
            configured.attach(p.getLessons(),List.of());p.getLessons().forEach(l->l.setTimeslot(null));
            var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed)
                    .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofSeconds(1)))).buildSolver().solve(p);
            assertEquals(0,solved.getScore().initScore());assertEquals(0,solved.getScore().hardScore(0));
            var row=new LinkedHashMap<String,Object>();row.put("size",size);row.put("weeklyUnits",size*2);row.put("capacity",60);row.put("seed",seed);row.put("budgetMs",1000);row.put("profile",focus?"time-focus":"normal");
            row.put("metrics",configured.report(solved.getLessons(),solved.getTimeslots()));row.put("hardViolations",0);rows.add(row);
        }
        Path report=output.resolve("calibration.json");
        Files.writeString(report,new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(Map.of("policy",RequirementSet.POLICY,"rows",rows,"interpretation","固定预算可复用种子的业务指标；不跨配置比较原始总分，不承诺全局最优")));
    }
    @Test void allFiniteStrengthCombinationsHaveIndependentlyCountedMetricsAndCannotAlterHardScore() throws Exception {
        var p=problem(1,1,1,1);var teacher=p.getLessons().get(0).getTeachingTask().getTeacher();
        int[][] positions={{5,5},{5,6},{4,5},{4,7}};
        for(int i=0;i<4;i++){var l=p.getLessons().get(i);l.getTeachingTask().getCourse().setCourseName("相同课程");l.getTeachingTask().setTeacher(teacher);l.setTeacherId(teacher.getId());l.setTimeslot(slot(p,positions[i][0],positions[i][1]));}
        int combinations=0;
        for(int time:List.of(1,2,4))for(int sameDay:List.of(1,2,4))for(int consecutive:List.of(1,2,4))for(int balance:List.of(1,2,4))for(int gaps:List.of(1,2,4)) {
            var courses=ids(p.getLessons());
            var avoid=new RequirementRule("time",Kind.PREFER_TIME,Direction.AVOID,Priority.SPECIAL,Strength.NORMAL,"ALL",courses,Set.of(),Set.of(cell(5,5),cell(5,6),cell(5,7),cell(5,8)),0,4*time,List.of("周五避开"),"USER_EDIT",null,"");
            attach(p,new RequirementSet(List.of(avoid,objective("same",Kind.SAME_COURSE_DAY,courses,4*sameDay),objective("consecutive",Kind.CONSECUTIVE,courses,4*consecutive),objective("balance",Kind.DAILY_BALANCE,courses,balance),objective("gap",Kind.INTRA_PART_GAP,courses,4*gaps)),Map.of()));
            var score=SCORES.updateScore(p);
            // Four unit lessons: 2 forbidden-window units, 2 same-day pairs, 1 adjacent pair, 2 same-class day products and 1 gap.
            assertEquals(-8L*time+8L*sameDay+4L*consecutive-2L*balance-4L*gaps,score.softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));
            assertEquals(0,score.hardScore(0));combinations++;
        }
        Files.writeString(output.resolve("strength-combinations.json"),new ObjectMapper().writeValueAsString(Map.of("combinations",combinations,"allPassed",true,"metrics",Map.of("avoidUnits",2,"sameDayPairs",2,"adjacentPairs",1,"dailyProducts",2,"gapUnits",1))));
        assertEquals(243,combinations);
    }
}
