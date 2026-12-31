package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;

/** Independently enumerate both new pair levels and single-gap lengths, without provider helpers. */
class GapPairExactOracleTest {
    static Stream<Arguments> cases() {
        return Stream.of(4,5).flatMap(m -> Stream.of(false,true).flatMap(cross ->
                Stream.of(false,true).flatMap(teacher -> Stream.of(false,true).flatMap(options ->
                Stream.of(false,true).flatMap(campus -> Stream.of(20260519L,20260521L).map(seed -> Arguments.of(m,cross,teacher,options,campus,seed)))))));
    }

    @ParameterizedTest @MethodSource("cases")
    void tinyPairProblem_shouldReachTheIndependentlyProvenOptimum(int morning,boolean cross,
            boolean teacher,boolean options,boolean campus,long seed) {
        var p=GapAndUnboundPairTest.pair(morning,4,3,cross,2,2);
        if(campus) {p.getLessons().get(0).getTeachingTask().getCourse().setCampus("下沙");p.getLessons().get(1).getTeachingTask().getCourse().setCampus("仓前");}
        var extra=TimetableBoundaryRegressionTest.problem(morning,4,3,true,cross,1).getLessons().get(0);
        extra.setId(3L);extra.setTeacherId(3L);extra.getTeachingTask().getCourse().setId(3L);
        extra.setScheduleRules(p.getLessons().get(0).getScheduleRules());
        var all=new ArrayList<>(p.getLessons());all.add(extra);p.setLessons(all);
        for(var l:all) {
            l.setTimeslotRange(p.getTimeslots().stream().filter(slot->slot.getDayOfWeek()<=2
                    && (slot.getPeriodNumber()<=morning || slot.getPeriodNumber()==morning+1))
                    .filter(slot->l.getScheduleRules().isLegalStart(slot.getPeriodNumber(),l.getSpanUnits())).toList());
            l.setSameCourseSameDayEnabled(options);l.setPreferConsecutiveLessonsEnabled(options);
            l.setMatchHistoricalTimetableEnabled(options);
        }
        if(teacher) p.setTeacherPreferences(List.of(GapAndUnboundPairTest.preference(all.get(1),1,(morning+1)+"-"+(morning+2),7)));
        p.setHistoricalPreferences(List.of(new HistoricalTimetablePreference("CLASS_COURSE_TIME","测试班","测试理论实验课程",null,2,1,2,3)));
        BendableLongScore optimum=null;
        var a=all.get(0);var b=all.get(1);var c=all.get(2);
        for(var x:a.getTimeslotRange()) for(var y:b.getTimeslotRange()) for(var z:c.getTimeslotRange()) {
            a.setTimeslot(x);b.setTimeslot(y);c.setTimeslot(z);
            var score=independent(p,morning,cross,teacher,options,campus);
            if(optimum==null || score.compareTo(optimum)>0) optimum=score;
        }
        all.forEach(l->l.setTimeslot(null));
        var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed)
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(500))));
        var solved=factory.buildSolver().solve(p);
        var actual=independent(solved,morning,cross,teacher,options,campus);
        assertEquals(optimum,actual);
        assertEquals(actual,ScoreManager.<TimetableSolution,BendableLongScore>create(factory).updateScore(solved));
    }

    private BendableLongScore independent(TimetableSolution p,int morning,boolean cross,boolean teacher,boolean options,boolean campus) {
        var ls=p.getLessons();long hard=0,singles=0,leading=0,quality=0,pref=0,teacherScore=0;
        int[] daily=new int[5];var occupied=new HashMap<Integer,Set<Integer>>();
        for(int i=0;i<ls.size();i++) {
            var l=ls.get(i);int day=l.getTimeslot().getDayOfWeek(),start=l.getTimeslot().getPeriodNumber(),end=l.getEndPeriod();
            daily[day-1]+=l.getSpanUnits();
            for(int period=start;period<=end;period++) occupied.computeIfAbsent(day,k->new HashSet<>()).add(period);
            if(teacher && i<2 && day==1) teacherScore+=end>=morning+1 && start<=morning+2 ? 7 : -1;
            if(options && i<2 && day==2 && start==1) pref+=24;
            for(int j=i+1;j<ls.size();j++) {
                var r=ls.get(j);
                if(day!=r.getTimeslot().getDayOfWeek()) continue;
                boolean intersects=start<=r.getEndPeriod() && r.getTimeslot().getPeriodNumber()<=end;
                if(intersects) {hard--;if(i==0 && j==1) hard--;}
                quality-=20L*l.getSpanUnits()*r.getSpanUnits();
            }
        }
        for(int d:daily) quality-=(long)d*d;
        for(var periods:occupied.values()) for(int[] part:List.of(new int[]{1,morning},new int[]{morning+1,morning+4},new int[]{morning+5,morning+7})) {
            if (!periods.contains(part[0]) && periods.contains(part[0]+1)) leading++;
            int previous=-1;
            for(int at=part[0];at<=part[1];at++) if(periods.contains(at)) {
                if(previous>=0) {int length=at-previous-1;quality-=80L*length;if(length==1) singles++;}
                previous=at;
            }
        }
        var a=ls.get(0);var b=ls.get(1);
        boolean same=a.getTimeslot().getDayOfWeek().equals(b.getTimeslot().getDayOfWeek());
        boolean adjacent=same && (a.getEndPeriod()+1==b.getTimeslot().getPeriodNumber() || b.getEndPeriod()+1==a.getTimeslot().getPeriodNumber());
        int first=Math.min(a.getTimeslot().getPeriodNumber(),b.getTimeslot().getPeriodNumber());
        int last=Math.max(a.getEndPeriod(),b.getEndPeriod());
        boolean samePart=last<=morning || first>morning && last<=morning+4 || first>morning+4;
        if(options && same) pref+=4;
        if(options && adjacent && (cross || samePart)) pref+=12;
        boolean theoryFirst=a.getTimeslot().getDayOfWeek()<b.getTimeslot().getDayOfWeek()
                || same && a.getEndPeriod()<b.getTimeslot().getPeriodNumber();
        return BendableLongScore.of(new long[]{hard},new long[]{0,0,-leading,0,-singles,campus && same?-1:0,adjacent && samePart?1:0,same?1:0,theoryFirst?1:0,teacherScore,pref,quality,0,0});
    }
}

