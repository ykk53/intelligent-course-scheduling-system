package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.*;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ContextConfiguration;
import static org.junit.jupiter.api.Assertions.*;

/** Offline weight comparisons on a complete clone; assignments never enter the database. */
@SpringBootTest
@ContextConfiguration(initializers=TeacherCourseAdjacentDaysLiveTest.Database.class)
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_TEACHER_WEIGHT_CALIBRATION",matches="true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TeacherCourseWeightCalibrationTest extends RealSemesterAuditSupport {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(TeacherCourseWeightCalibrationTest.class);
    final Path output=Path.of(System.getProperty("icss.teacher.calibration.output",
            "../.codex/local-acceptance/teacher-adjacent-weight-tuning-20261123/screen"));
    final List<Map<String,Object>> rows=new ArrayList<>();
    final Map<String,Object> report=new LinkedHashMap<>();

    record Profile(String name,int sameCourse,int adjacent,int level) { }
    Profile profile(String name) {
        if(name.equals("off"))return new Profile(name,4,0,TimetableScorePolicy.PREFERENCE);
        if(name.equals("quality20"))return new Profile(name,4,20,TimetableScorePolicy.QUALITY);
        String[] parts=name.split("-");
        return new Profile(name,Integer.parseInt(parts[0].substring(1)),Integer.parseInt(parts[1].substring(1)),TimetableScorePolicy.PREFERENCE);
    }
    void apply(TimetableSolution problem,Profile profile) {
        problem.getSolveOptions().setPreferTeacherCourseAdjacentDaysEnabled(profile.adjacent()>0);
        Map<String,BendableLongScore> overrides=new LinkedHashMap<>();
        overrides.put("Same course same day",TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE,profile.sameCourse()));
        overrides.put(TeacherCourseDayPreference.CONSTRAINT,TimetableScorePolicy.soft(profile.level(),profile.adjacent()));
        problem.setConstraintWeightOverrides(ConstraintWeightOverrides.of(overrides));
    }
    TimetableSolution position(TimetableSolution problem,TimetableSolution anchor,boolean pinned) {
        Map<Long,String> positions=new HashMap<>();
        for(var lesson:anchor.getLessons())positions.put(lesson.getId(),lesson.getTimeslot().getDayOfWeek()+":"+lesson.getTimeslot().getPeriodNumber());
        Map<String,com.icss.backend.modules.schedule.entity.Timeslot> slots=new HashMap<>();
        for(var slot:problem.getTimeslots())slots.put(slot.getDayOfWeek()+":"+slot.getPeriodNumber(),slot);
        assertEquals(positions.keySet(),problem.getLessons().stream().map(l->l.getId()).collect(java.util.stream.Collectors.toSet()));
        problem.getLessons().forEach(lesson->{
            var slot=slots.get(positions.get(lesson.getId()));assertNotNull(slot);lesson.setTimeslot(slot);
            if(pinned && lesson.getId()%3!=0)lesson.setPinned(true);
        });
        return problem;
    }
    TimetableSolution restore(TimetableSolution problem,Path file,int mask) throws Exception {
        var frozen=json.readTree(Files.readString(file));
        if(frozen.has("anchors"))frozen=frozen.path("anchors").path(Integer.toString(mask));
        var placements=frozen.has("placements")?frozen.path("placements"):frozen.path("row").path("placements");
        assertTrue(placements.isArray());
        Map<Long,String> positions=new HashMap<>();
        for(var entry:placements)positions.put(entry.path("id").asLong(),entry.path("day").asInt()+":"+entry.path("start").asInt());
        Map<String,com.icss.backend.modules.schedule.entity.Timeslot> slots=new HashMap<>();
        for(var slot:problem.getTimeslots())slots.put(slot.getDayOfWeek()+":"+slot.getPeriodNumber(),slot);
        for(var lesson:problem.getLessons()) {
            assertTrue(positions.containsKey(lesson.getId()),"frozen input entity missing");
            var slot=slots.get(positions.get(lesson.getId()));assertNotNull(slot);
            assertTrue(lesson.getTimeslotRange().contains(slot));lesson.setTimeslot(slot);
        }
        apply(problem,profile("off"));
        var measured=scores.updateScore(problem);
        long oldPreference=frozen.path("preferenceScore").asLong();
        if(frozen.path("adjacentLevel").asInt()==TimetableScorePolicy.PREFERENCE)
            oldPreference+=(long)frozen.path("adjacentWeight").asInt()*frozen.path("adjacentUnits").asInt();
        assertEquals(oldPreference,measured.softScore(TimetableScorePolicy.PREFERENCE),"frozen preference score must round-trip");
        assertEquals(frozen.path("adjacentUnits").asInt(),TeacherCourseDayPreference.measure(problem).stream()
                .mapToInt(TeacherCourseDayPreference.Metric::penaltyUnits).sum());
        return problem;
    }
    Map<String,Object> row(TimetableSolution solution,Profile profile,long seed,int mask,long millis,String phase) {
        var expanded=new TimetableSolution(solution.getTimeslots(),solution.getTeachers(),solution.getTeacherPreferences(),
                solution.getHistoricalPreferences(),solution.getSolveOptions(),TheoryLabLessonSupport.expand(solution.getLessons(),solution.getTimeslots()));
        var row=new LinkedHashMap<String,Object>(TimetableQualityMetrics.measure(expanded));
        var score=scores.updateScore(solution);
        row.put("profile",profile.name());row.put("sameCourseWeight",profile.sameCourse());row.put("adjacentWeight",profile.adjacent());
        row.put("adjacentLevel",profile.level());row.put("seed",seed);row.put("mask",mask);row.put("phase",phase);row.put("elapsedMillis",millis);
        row.put("planningEntities",solution.getLessons().size());
        row.put("pinnedPlanningEntities",solution.getLessons().stream().filter(l->l.isPinned()).count());
        long boundSame=solution.getLessons().stream().filter(l->l.getBoundLab()!=null
                && Objects.equals(TimetableConstraintProvider.lessonCourseName(l),TimetableConstraintProvider.lessonCourseName(l.getBoundLab()))).count();
        long boundConsecutive=solution.getLessons().stream().filter(l->l.getBoundLab()!=null && l.getTeacherId()!=null
                && Objects.equals(l.getTeacherId(),l.getBoundLab().getTeacherId())
                && Objects.equals(TimetableConstraintProvider.lessonCourseName(l),TimetableConstraintProvider.lessonCourseName(l.getBoundLab()))).count();
        row.put("boundSameCoursePairs",boundSame);row.put("boundConsecutivePairs",boundConsecutive);
        row.put("optionalSameCoursePairs",((Number)row.get("sameCoursePairs")).longValue()-boundSame);
        row.put("optionalConsecutivePairs",((Number)row.get("consecutivePairs")).longValue()-boundConsecutive);
        row.put("higherPriorityScores",Arrays.copyOf(score.softScores(),TimetableScorePolicy.PREFERENCE));
        row.put("preferenceScore",score.softScore(TimetableScorePolicy.PREFERENCE));row.put("qualityScore",score.softScore(TimetableScorePolicy.QUALITY));
        row.put("hardScore",score.hardScore(0));row.put("initScore",score.initScore());
        row.put("teacherMetrics",TeacherCourseDayPreference.measure(solution));
        row.put("adjacentUnits",TeacherCourseDayPreference.measure(solution).stream().mapToInt(TeacherCourseDayPreference.Metric::penaltyUnits).sum());
        var contributions=new TreeMap<String,Object>();
        scores.explain(solution).getConstraintMatchTotalMap().values().forEach(c->contributions.put(c.getConstraintName(),
                Map.of("score",c.getScore().toString(),"matches",c.getConstraintMatchCount())));
        row.put("contributions",contributions);
        return row;
    }
    void save() throws Exception {Files.writeString(output.resolve("results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report));}
    @BeforeAll void setup() throws Exception {
        Files.createDirectories(output);
        assertEquals(TeacherCourseAdjacentDaysLiveTest.database,jdbc.queryForObject("SELECT DATABASE()",String.class));
        report.put("sourceSchemaAndDataBefore",TeacherCourseAdjacentDaysLiveTest.sourceBefore);
        report.put("cloneDataBefore",databaseHashes());report.put("rows",rows);
        report.put("sourceSnapshot","complete isolated clone, no migrations or model calls");
    }
    @Test void compareWeightsFromCommonFeasibleIncumbent() throws Exception {
        String semester=jdbc.queryForObject("SELECT code FROM semester WHERE needs_schedule=1 AND deleted_at IS NULL ORDER BY id DESC LIMIT 1",String.class);
        int seconds=Integer.getInteger("icss.teacher.calibration.seconds",25);
        boolean pinned=Boolean.getBoolean("icss.teacher.calibration.pinned");
        boolean cold=Boolean.getBoolean("icss.teacher.calibration.cold");
        var names=System.getProperty("icss.teacher.calibration.profiles","off,quality20,c4-a1,c4-a2,c4-a4,c4-a8,c4-a20").split(",");
        int[] masks=Arrays.stream(System.getProperty("icss.teacher.calibration.masks","3,31").split(",")).mapToInt(Integer::parseInt).toArray();
        long[] seeds=Arrays.stream(System.getProperty("icss.teacher.calibration.seeds","20260519").split(",")).mapToLong(Long::parseLong).toArray();
        report.put("semester",semester);report.put("budgetSeconds",seconds);report.put("pinnedScenario",pinned);
        report.put("productionColdSolve",cold);
        for(long seed:seeds) {
            var config=new TimefoldConfig().solverConfig().withRandomSeed(seed);
            var factory=SolverFactory.<TimetableSolution>create(config);
            TimetableSolution anchor;
            String frozen=System.getProperty("icss.teacher.calibration.anchor","");
            if(!frozen.isBlank()) {
                anchor=restore(loadBound(semester,3),Path.of(frozen),3);apply(anchor,profile("off"));
                var score=scores.updateScore(anchor);assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));
                rows.add(row(anchor,profile("off"),seed,3,0,"frozen-anchor"));
                report.put("frozenAnchor",frozen);save();
            } else try(var manager=SolverManager.<TimetableSolution,Long>create(factory)) {
                var runner=new PrioritizedTimetableSolver(manager,scores);
                var problem=loadBound(semester,3);apply(problem,profile("off"));
                long start=System.nanoTime();
                anchor=runner.solve(99000000L+Math.floorMod(seed,1000),problem,best->{});
                var score=scores.updateScore(anchor);assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));
                rows.add(row(anchor,profile("off"),seed,3,Duration.ofNanos(System.nanoTime()-start).toMillis(),"production-anchor"));save();
            }
            for(int mask:masks) {
                var scenarioAnchor=frozen.isBlank()?anchor:restore(loadBound(semester,mask),Path.of(frozen),mask);
                var baseline=position(loadBound(semester,mask),scenarioAnchor,pinned);apply(baseline,profile("off"));
                long[] prefix=Arrays.copyOf(scores.updateScore(baseline).softScores(),TimetableScorePolicy.PREFERENCE);
                for(String name:names) {
                    var selected=profile(name);
                    var problem=cold && !pinned?loadBound(semester,mask):position(loadBound(semester,mask),scenarioAnchor,pinned);
                    apply(problem,selected);
                    if(cold && pinned)problem.getLessons().stream().filter(l->!l.isPinned()).forEach(l->l.setTimeslot(null));
                    var initial=scores.updateScore(problem);
                    long start=System.nanoTime();
                    TimetableSolution solved;
                    if(cold) {
                        assertEquals(120,seconds,"production budget is 120 seconds including seed construction");
                        try(var manager=SolverManager.<TimetableSolution,Long>create(factory)) {
                            solved=new PrioritizedTimetableSolver(manager,scores).solve(99100000L+rows.size(),problem,best->{});
                        }
                    } else solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(seed)
                                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofSeconds(seconds))
                                        .withUnimprovedSpentLimit(Duration.ofSeconds(Math.min(seconds,10))))).buildSolver().solve(problem);
                    var score=scores.updateScore(solved);assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));
                    if(!cold)assertTrue(score.compareTo(initial)>=0,"must retain the re-scored common incumbent");
                    int prefixComparison=Arrays.compare(Arrays.copyOf(score.softScores(),TimetableScorePolicy.PREFERENCE),prefix);
                    if(!cold)assertTrue(prefixComparison>=0,"higher priorities must not regress from common incumbent");
                    for(var fixed:problem.getLessons().stream().filter(l->l.isPinned()).toList()) {
                        var actual=solved.getLessons().stream().filter(l->l.getId().equals(fixed.getId())).findFirst().orElseThrow();
                        assertEquals(positionsOf(fixed),positionsOf(actual));
                    }
                    var measured=row(solved,selected,seed,mask,Duration.ofNanos(System.nanoTime()-start).toMillis(),"candidate");
                    measured.put("higherPriorityComparisonToAnchor",prefixComparison);
                    rows.add(measured);save();
                    LOG.info("CALIBRATION {} seed={} mask={} gap={} same={} consecutive={} evening={} squares={}",
                            name,seed,mask,measured.get("adjacentUnits"),measured.get("sameCoursePairs"),
                            measured.get("consecutivePairs"),measured.get("eveningUnits"),measured.get("classDailySquares"));
                }
            }
        }
        assertEquals(report.get("cloneDataBefore"),databaseHashes(),"calibration must not write any cloned table");
    }
    String positionsOf(com.icss.backend.modules.schedule.entity.Lesson lesson) {return lesson.getTimeslot().getDayOfWeek()+":"+lesson.getTimeslot().getPeriodNumber();}
    @AfterAll void cleanup() throws Exception {
        try(var c=java.sql.DriverManager.getConnection(TeacherCourseAdjacentDaysLiveTest.sourceUrl,
                TeacherCourseAdjacentDaysLiveTest.user,TeacherCourseAdjacentDaysLiveTest.password)) {
            var after=TeacherCourseAdjacentDaysLiveTest.digest(c);
            try {assertEquals(TeacherCourseAdjacentDaysLiveTest.sourceBefore,after);}
            finally {
                TeacherCourseAdjacentDaysLiveTest.dropClone();
                report.put("sourceUnchanged",Objects.equals(TeacherCourseAdjacentDaysLiveTest.sourceBefore,after));
                report.put("cloneRemoved",true);report.put("sourceTableCount",after.size());save();
            }
        }
    }
}
