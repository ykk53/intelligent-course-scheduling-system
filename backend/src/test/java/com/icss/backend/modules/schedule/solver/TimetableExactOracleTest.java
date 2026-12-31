package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.ClassLoadPrioritySupport;
import java.time.Duration;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import static org.junit.jupiter.api.Assertions.*;

/** Exhaustive independent integer objective, including gaps, merged classes and forbidden slots. */
class TimetableExactOracleTest {
    static Stream<Arguments> cases() {
        return java.util.stream.IntStream.range(0,32).boxed().flatMap(mask->Stream.of(false,true)
                .flatMap(cross->Stream.of(20260519L,20260521L).flatMap(seed->Stream.of(false,true)
                        .map(teacherPreference->Arguments.of(mask,cross,seed,teacherPreference)))));
    }
    @ParameterizedTest(name="mask={0}, cross={1}, seed={2}, teacher={3}") @MethodSource("cases")
    void tinyMatrix_shouldReachExhaustivelyProvenBestScore(int mask,boolean cross,long seed,boolean teacherPreference) {
        var problem=TimetableBoundaryRegressionTest.problem(2,2,1,true,cross,1,1,2);
        var a=problem.getLessons().get(0);var b=problem.getLessons().get(1);
        b.setTeacherId(a.getTeacherId());b.getTeachingTask().setTeacher(a.getTeachingTask().getTeacher());
        b.getTeachingTask().getCourse().setCourseName(a.getTeachingTask().getCourse().getCourseName());
        a.setClassGroupIds("1,2");a.setClassGroupNames("测试班,合班");
        for(var lesson:problem.getLessons()) {
            lesson.setTimeslotRange(lesson.getTimeslotRange().stream().filter(s->s.getDayOfWeek()==1 || s.getDayOfWeek()==5).toList());
            lesson.setSameCourseSameDayEnabled((mask&1)!=0);lesson.setPreferConsecutiveLessonsEnabled((mask&2)!=0);
            lesson.setAvoidFridayAfternoonEnabled((mask&4)!=0);lesson.setMatchHistoricalTimetableEnabled((mask&8)!=0);
        }
        ClassLoadPrioritySupport.apply(problem.getLessons(),(mask&16)!=0);
        TeacherPreference forbidden=new TeacherPreference();forbidden.setTeacher(a.getTeachingTask().getTeacher());
        forbidden.setDayOfWeek(1);forbidden.setPeriodLabel("2");forbidden.setPreferenceLevel(-1);
        var preferences=new ArrayList<TeacherPreference>();preferences.add(forbidden);
        if(teacherPreference) {
            var positive=new TeacherPreference();positive.setTeacher(a.getTeachingTask().getTeacher());
            positive.setDayOfWeek(1);positive.setPeriodLabel("3-4");positive.setPreferenceLevel(1);preferences.add(positive);
        }
        problem.setTeacherPreferences(preferences);
        // History targets the two single-period courses, at distinct legal starts.
        problem.setHistoricalPreferences(List.of(new HistoricalTimetablePreference("CLASS_COURSE_TIME","测试班","课程0",null,5,1,1,3)));
        BendableLongScore[] optimum={null};
        for(var x:a.getTimeslotRange()) for(var y:b.getTimeslotRange()) for(var z:problem.getLessons().get(2).getTimeslotRange()) {
            a.setTimeslot(x);b.setTimeslot(y);problem.getLessons().get(2).setTimeslot(z);
            var score=independent(problem,mask,cross,teacherPreference);
            if(optimum[0]==null || score.compareTo(optimum[0])>0) optimum[0]=score;
        }
        problem.getLessons().forEach(l->l.setTimeslot(null));
        var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed)
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(300))));
        var solved=factory.buildSolver().solve(problem);
        assertEquals(optimum[0],independent(solved,mask,cross,teacherPreference),"solver must reach the exact optimum on this small instance");
        assertEquals(independent(solved,mask,cross,teacherPreference),ScoreManager.<TimetableSolution,BendableLongScore>create(factory).updateScore(solved),
                "all layers must agree with the independent arithmetic");
    }
    private BendableLongScore independent(TimetableSolution solution,int mask,boolean cross,boolean teacherPreference) {
        var ls=solution.getLessons();long hard=0,overlap=0,singles=0,evening=0,friday=0,pref=0,quality=0,teacher=0;
        long[] daily=new long[5];var occupancy=new HashMap<String,Set<Integer>>();
        for(int i=0;i<ls.size();i++) {
            var a=ls.get(i);int day=a.getTimeslot().getDayOfWeek(),start=a.getTimeslot().getPeriodNumber(),end=start+a.getSpanUnits()-1;
            daily[day-1]+=a.getSpanUnits();evening+=Math.max(0,end-Math.max(start,5)+1);
            if(day==5) friday+=Math.max(0,Math.min(end,4)-Math.max(start,3)+1);
            if(i<2 && day==1 && start<=2 && end>=2) hard--;
            if(teacherPreference && i<2 && day==1) teacher+=start<=4 && end>=3 ? 1 : -1;
            if((mask&8)!=0 && i<2 && day==5 && start==1) pref+=24;
            for(long classId:a.getClassGroupIdSet()) for(int p=start;p<=end;p++)
                occupancy.computeIfAbsent(classId+":"+day,k->new HashSet<>()).add(p);
            for(int j=i+1;j<ls.size();j++) {
                var b=ls.get(j);if(day!=b.getTimeslot().getDayOfWeek()) continue;
                int bs=b.getTimeslot().getPeriodNumber(),be=bs+b.getSpanUnits()-1;
                int common=(int)a.getClassGroupIdSet().stream().filter(b.getClassGroupIdSet()::contains).count();
                int intersect=Math.max(0,Math.min(end,be)-Math.max(start,bs)+1);overlap+=(long)common*intersect;
                quality-=(long)common*a.getSpanUnits()*b.getSpanUnits()*TimetableScorePolicy.CLASS_DAILY_LOAD_WEIGHT;
                pref-=(long)common*a.getSpanUnits()*b.getSpanUnits()*TimetableScorePolicy.CLASS_DAILY_LOAD_PREFERENCE_WEIGHT;
                if(i==0 && j==1) {
                    if(intersect>0) hard--;
                    if((mask&1)!=0) pref+=TimetableScorePolicy.SAME_COURSE_DAY_WEIGHT;
                    boolean adjacent=end+1==bs || be+1==start;
                    boolean samePart=(Math.min(start,bs)-1)/2==(Math.max(end,be)-1)/2;
                    if((mask&2)!=0 && adjacent && (cross || samePart)) pref+=TimetableScorePolicy.CONSECUTIVE_WEIGHT;
                }
            }
        }
        for(long load:daily) quality-=load*load*TimetableScorePolicy.WEEKLY_LOAD_WEIGHT;
        for(var occupied:occupancy.values()) for(int[] part:List.of(new int[]{1,2},new int[]{3,4},new int[]{5,5})) {
            int lo=99,hi=0,count=0;
            for(int p:occupied) if(p>=part[0] && p<=part[1]) {lo=Math.min(lo,p);hi=Math.max(hi,p);count++;}
            if(count>0) {
                if(lo==part[0]+1) singles++;
                quality-=(long)(hi-lo+1-count)*TimetableScorePolicy.INTRA_PART_GAP_WEIGHT;
                pref-=(long)(hi-lo+1-count)*TimetableScorePolicy.INTRA_PART_GAP_PREFERENCE_WEIGHT;
            }
        }
        return BendableLongScore.of(new long[]{hard},new long[]{-overlap,0,-singles,0,0,0,0,0,0,teacher,pref,quality,(mask&4)!=0?-friday:0,-evening});
    }
}
