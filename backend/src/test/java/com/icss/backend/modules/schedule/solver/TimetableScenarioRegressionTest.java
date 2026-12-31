package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.*;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.common.exception.BusinessException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.Arguments;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_FULL_MATRIX",matches="true")
class TimetableScenarioRegressionTest {
    static int[] repeat(int n,int span) {return java.util.stream.IntStream.range(0,n).map(i->span).toArray();}
    static Stream<Arguments> cases() {return Stream.of(
        Arguments.of("daytime-exact-40",4,4,4,true,false,repeat(20,2),0,0),
        Arguments.of("packing-33-hours",4,4,4,true,false,repeat(11,3),0,3),
        Arguments.of("packing-full-45",4,4,4,true,false,repeat(15,3),0,15),
        Arguments.of("cross-period-28",3,3,2,true,true,repeat(7,4),0,4),
        Arguments.of("max-rules-60",6,6,6,false,false,repeat(30,2),0,0),
        Arguments.of("reference-rules-40",5,4,3,false,false,repeat(20,2),0,0),
        Arguments.of("minimum-rules-overflow",1,1,1,true,false,repeat(16,1),1,5),
        Arguments.of("minimum-rules-infeasible",1,1,1,false,false,repeat(16,1),-1,-1),
        Arguments.of("teacher-forbidden-daytime",4,4,4,false,false,repeat(8,2),0,0),
        Arguments.of("teacher-forbidden-necessary-evening",4,4,4,false,false,repeat(12,2),0,4),
        Arguments.of("teacher-impossible",1,1,1,true,false,repeat(16,1),-1,-1),
        Arguments.of("pinned-night",4,4,4,true,false,repeat(8,2),0,2),
        Arguments.of("pinned-overlap",4,4,4,true,false,repeat(8,2),2,0),
        Arguments.of("merged-classes",4,4,4,false,false,repeat(16,2),0,0),
        Arguments.of("sparse-candidates",4,4,4,false,false,repeat(10,4),0,0),
        Arguments.of("illegal-four-block",3,3,2,false,false,new int[]{4},-2,-2)
    );}
    @ParameterizedTest(name="{0}") @MethodSource("cases")
    void productionPipeline_shouldRespectProvenCapacityAndPins(String name,int m,int a,int e,boolean overlap,boolean cross,
            int[] spans,int expectedOverlap,int expectedEvening) throws Exception {
        Path output=Path.of(System.getProperty("icss.matrix.output","../.codex/local-acceptance/weight-tuning-round2-20261024/scenarios"));
        Files.createDirectories(output);
        if(expectedOverlap==-2) {assertThrows(BusinessException.class,()->TimetableBoundaryRegressionTest.problem(m,a,e,overlap,cross,spans));return;}
        var problem=TimetableBoundaryRegressionTest.problem(m,a,e,overlap,cross,spans);
        if(name.startsWith("teacher-")) {
            problem.getLessons().forEach(l->{l.setTeacherId(1L);l.getTeachingTask().setTeacher(problem.getTeachers().get(0));});
            if(name.contains("forbidden")) {
                var forbidden=new ArrayList<TeacherPreference>();
                for(int day=1;day<=5;day++) {var p=new TeacherPreference();p.setTeacher(problem.getTeachers().get(0));
                    p.setDayOfWeek(day);p.setPeriodLabel("1-4");p.setPreferenceLevel(-1);forbidden.add(p);}
                problem.setTeacherPreferences(forbidden);
            }
        }
        var fixed=new TreeMap<Long,Long>();
        if(name.equals("pinned-night") || name.equals("pinned-overlap")) {
            int count=name.equals("pinned-night")?1:2;
            for(int i=0;i<count;i++) {var l=problem.getLessons().get(i);l.setPinned(true);
                l.setTimeslot(problem.getTimeslots().get(name.equals("pinned-night")?8:0));fixed.put(l.getId(),l.getTimeslot().getId());}
        }
        if(name.equals("merged-classes")) problem.getLessons().forEach(l->{l.setClassGroupIds("1,2,2");l.setClassGroupNames("测试班,合班,合班");});
        if(name.equals("sparse-candidates")) {
            problem.setTimeslots(problem.getTimeslots().stream().filter(s->s.getPeriodNumber()==1 || s.getPeriodNumber()==5).toList());
            ScheduleRuleSupport.attach(problem.getLessons(),problem.getTimeslots(),problem.getLessons().get(0).getScheduleRules());
        }
        long started=System.nanoTime();
        var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig());
        var scores=ScoreManager.<TimetableSolution,BendableLongScore>create(factory);
        TimetableSolution solved;
        try(var manager=SolverManager.<TimetableSolution,Long>create(factory)) {
            solved=new PrioritizedTimetableSolver(manager,scores).solve(9300000,problem,best->{});
        }
        var score=scores.updateScore(solved);var row=TimetableQualityMetrics.measure(solved);
        row.put("name",name);row.put("score",score.toString());row.put("expectedOverlap",expectedOverlap);row.put("expectedEvening",expectedEvening);
        row.put("seconds",Duration.ofNanos(System.nanoTime()-started).toMillis()/1000.0);
        row.put("rules",solved.getLessons().get(0).getScheduleRules());
        Files.writeString(output.resolve(name+".json"),new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(row));
        assertEquals(0,score.initScore());
        if(expectedOverlap<0) {assertTrue(score.hardScore(0)<0,"a mathematically impossible hard input must not be reported feasible");return;}
        assertEquals(0,score.hardScore(0));assertEquals(-expectedOverlap,score.softScore(TimetableScorePolicy.OVERLAP));
        assertEquals(-expectedEvening,score.softScore(TimetableScorePolicy.EVENING));
        assertEquals(0L,row.get("teacherConflictPairs"));
        for(var l:solved.getLessons()) {
            assertTrue(l.getScheduleRules().isLegalStart(l.getTimeslot().getPeriodNumber(),l.getSpanUnits()));
            if(fixed.containsKey(l.getId())) assertEquals(fixed.get(l.getId()),l.getTimeslot().getId());
        }
    }
}
