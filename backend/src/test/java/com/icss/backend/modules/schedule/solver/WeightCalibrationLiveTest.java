package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.api.solver.SolverManager;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.LoggerFactory;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/** Production full-range solver; all source inputs are read-only and placements stay in files. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_WEIGHT_TUNING",matches="true")
class WeightCalibrationLiveTest extends RealSemesterAuditSupport {
    @Test
    @EnabledIfSystemProperty(named="icss.tuning.guard",matches="true")
    void databaseIntegrity_afterTemporaryRegression_shouldMatchCalibrationSource() throws Exception {
        Path output=Path.of(System.getProperty("icss.tuning.output","../.codex/local-acceptance/weight-tuning-20261024/final-matrix"));
        var before=json.readTree(Files.readString(output.resolve("results.json"))).path("databaseBefore");
        var after=json.valueToTree(databaseHashes());
        Files.writeString(output.resolve("post-regression-integrity.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(
                Map.of("databaseUnchanged",before.equals(after),"databaseAfter",after)),StandardCharsets.UTF_8);
        assertEquals(before,after,"temporary acceptance must preserve all original scheduling table contents");
    }
    @Test void calibration_actualSemester_shouldMeasurePlacementsAndPreserveSourceData() throws Exception {
        Path output=Path.of(System.getProperty("icss.tuning.output","../.codex/local-acceptance/weight-tuning-20261024/baseline"));
        Files.createDirectories(output);
        String code=System.getProperty("icss.tuning.semester","2025-2026-2");
        int[] masks=Arrays.stream(System.getProperty("icss.tuning.masks","0,1,2,4,8,31").split(",")).mapToInt(Integer::parseInt).toArray();
        long[] seeds=Arrays.stream(System.getProperty("icss.tuning.seeds","20260519").split(",")).mapToLong(Long::parseLong).toArray();
        String profile=System.getProperty("icss.tuning.profile","defaults");
        Map<String,String> before=databaseHashes();
        var report=new LinkedHashMap<String,Object>();report.put("semester",code);report.put("profile",profile);
        report.put("databaseBefore",before);report.put("scoreVersion",TimetableScorePolicy.VERSION);
        report.put("defaultWeights",TimetableScorePolicy.snapshot(null).get("scoreWeights"));
        report.put("scoreLevelNames",TimetableScorePolicy.LEVEL_NAMES);
        var rows=new ArrayList<Map<String,Object>>();report.put("scenarios",rows);
        try {
            for(long seed:seeds) {
                var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed));
                try(var manager=SolverManager.<TimetableSolution,Long>create(factory)) {
                    var runner=new PrioritizedTimetableSolver(manager,scores);
                    for(int mask:masks) {
                        TimetableSolution problem=load(code,mask);
                        if(rows.isEmpty()) Files.writeString(output.resolve("historical-facts.json"),
                                json.writerWithDefaultPrettyPrinter().writeValueAsString(problem.getHistoricalPreferences()),StandardCharsets.UTF_8);
                        var original=problem.getLessons().stream().collect(java.util.stream.Collectors.toMap(l->l.getId(),
                            l->List.of(l.getSpanUnits(),l.getTeacherId(),l.getClassGroupIds())));
                        problem.setConstraintWeightOverrides(overrides(profile));
                        report.put("rules",problem.getLessons().get(0).getScheduleRules());
                        long started=System.nanoTime();
                        var phases=new ArrayList<Map<String,Object>>();
                        TimetableSolution solved=runner.solve(9200000L+mask,problem,best->{
                            var snapshot=TimetableScorePolicy.snapshotSolution(best);
                            var phase=Map.of("profile",snapshot.get("weightProfile"),"weights",snapshot.get("scoreWeights"),
                                    "preferencesEnabled",best.getLessons().stream().anyMatch(l->l.isSameCourseSameDayEnabled()
                                            || l.isPreferConsecutiveLessonsEnabled() || l.isAvoidFridayAfternoonEnabled() || l.isMatchHistoricalTimetableEnabled()));
                            if(phases.isEmpty() || !phases.get(phases.size()-1).equals(phase)) phases.add(phase);
                        });
                        var score=scores.updateScore(solved);
                        assertEquals(0,score.initScore()); assertEquals(0,score.hardScore(0));
                        var row=TimetableQualityMetrics.measure(solved);
                        row.put("mask",mask);row.put("seed",seed);row.put("score",score.toString());
                        row.put("phases",phases);
                        row.put("seconds",Duration.ofNanos(System.nanoTime()-started).toMillis()/1000.0);
                        var breakdown=new TreeMap<String,Object>();
                        scores.explain(solved).getConstraintMatchTotalMap().values().forEach(t->breakdown.put(t.getConstraintName(),
                                Map.of("score",t.getScore().toString(),"matches",t.getConstraintMatchCount())));
                        row.put("breakdown",breakdown);
                        rows.add(row);
                        Files.writeString(output.resolve("results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report),StandardCharsets.UTF_8);
                        assertEquals(0L,row.get("overlapPairs"));assertEquals(0L,row.get("teacherConflictPairs"));
                        assertEquals(-((Number)row.get("eveningUnits")).longValue(),score.softScore(TimetableScorePolicy.EVENING));
                        assertEquals(problem.getLessons().size(),row.get("assigned"));
                        if(Boolean.getBoolean("icss.tuning.acceptance")) {
                            assertTrue(((Number)row.get("maxClassDailyUnits")).intValue()<=problem.getLessons().get(0).getScheduleRules().totalPeriods(),"legal daily capacity");
                            int classCount=((Number)row.get("classCount")).intValue();
                            long gapCount=((Number)row.get("withinPartGaps")).longValue();
                            assertTrue(gapCount<=Math.ceil(classCount*0.45),"selected preferences must retain reasonable compactness");
                            if((mask & 15)==0) assertTrue(gapCount<=Math.ceil(classCount*0.15),"default compactness reference gate");
                            int[] dayUnits=(int[])row.get("dailyUnits");
                            assertTrue(Arrays.stream(dayUnits).max().orElse(0)<=Arrays.stream(dayUnits).sum()*0.30,"no department-wide daily pile-up");
                        }
                        solved.getLessons().forEach(l->assertTrue(l.getScheduleRules().isLegalStart(l.getTimeslot().getPeriodNumber(),l.getSpanUnits())));
                        solved.getLessons().forEach(l->assertEquals(original.get(l.getId()),List.of(l.getSpanUnits(),l.getTeacherId(),l.getClassGroupIds()),
                                "weekly hours, teachers and merged classes must be preserved"));
                        LoggerFactory.getLogger(getClass()).info("WEIGHT_TUNING profile={} mask={} seed={} friday={} same={} consecutive={} gaps={} squares={} score={}",
                            profile,mask,seed,row.get("fridayAfternoonUnits"),row.get("sameCoursePairs"),row.get("consecutivePairs"),row.get("withinPartGaps"),row.get("classDailySquares"),score);
                    }
                }
            }
        } finally {
            var after=databaseHashes();report.put("databaseAfter",after);report.put("databaseUnchanged",before.equals(after));
            Files.writeString(output.resolve("results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report),StandardCharsets.UTF_8);
            assertEquals(before,after,"calibration must not write any audited table");
        }
    }
    static ConstraintWeightOverrides<BendableLongScore> overrides(String profile) {
        if(profile.equals("defaults")) return ConstraintWeightOverrides.none();
        var weights=new LinkedHashMap<String,BendableLongScore>();
        int[] values=Arrays.stream(profile.split(":")).mapToInt(Integer::parseInt).toArray();
        weights.put("Same course same day",TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE,values[0]));
        weights.put("Prefer consecutive lessons",TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE,values[1]));
        weights.put("Balance class daily load",TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,values[2]));
        weights.put("Balance weekly load",TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,values[3]));
        if(values.length>4) weights.put("Minimize class intra-part gaps",TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY,values[4]));
        return ConstraintWeightOverrides.of(weights);
    }
}
