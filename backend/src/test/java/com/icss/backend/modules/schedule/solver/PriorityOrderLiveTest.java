package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/** Uses current production domains and theory/lab binding without saving any placements. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_PRIORITY_ORDER",matches="true")
class PriorityOrderLiveTest extends RealSemesterAuditSupport {
    @Test void structuralSeeds_shouldRemainIndependentAndExposeTheirMeasuredQuality() throws Exception {
        Path output=Path.of(System.getProperty("icss.priority.output","../.codex/local-acceptance/gap-pair-priority-20261027"));
        Files.createDirectories(output);
        var results=new ArrayList<Map<String,Object>>();
        for(int mask:List.of(0,31)) {
            var p=loadBound("2025-2026-2",mask);
            var seed=new UnboundTheoryLabSeeder().seed(p,Duration.ofSeconds(2));
            if(seed==null) {results.add(Map.of("mask",mask,"built",false));continue;}
            var score=scores.updateScore(seed);assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));
            assertEquals(p.getLessons().size(),seed.getLessons().size());
            var parts=TheoryLabLessonSupport.expand(seed.getLessons(),seed.getTimeslots());
            var row=TimetableQualityMetrics.measure(new TimetableSolution(seed.getTimeslots(),seed.getTeachers(),seed.getTeacherPreferences(),
                    seed.getHistoricalPreferences(),seed.getSolveOptions(),parts));
            row.put("mask",mask);row.put("built",true);row.put("score",score.toString());results.add(row);
        }
        Files.writeString(output.resolve("structural-seeds.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(results));
    }

    @Test void currentSemester_shouldRespectNewPrioritiesAndRetainAllOriginalData() throws Exception {
        Path output=Path.of(System.getProperty("icss.priority.output","../.codex/local-acceptance/gap-pair-priority-20261027"));
        Files.createDirectories(output);
        var report=new LinkedHashMap<String,Object>();var before=databaseHashes();
        report.put("databaseBefore",before);report.put("scoreVersion",TimetableScorePolicy.VERSION);
        report.put("priority",TimetableScorePolicy.LEVEL_NAMES);
        var rows=new ArrayList<Map<String,Object>>();report.put("scenarios",rows);
        try {
            for(String scenario:List.of("default","all-selected","teacher-evening","fixed-lessons")) {
                var p=loadBound("2025-2026-2",scenario.equals("default")?0:31);
                var expanded=TheoryLabLessonSupport.expand(p.getLessons(),p.getTimeslots());
                var pairedCourseIds=p.getUnboundTheoryLabPreferences().stream()
                        .flatMap(pair -> java.util.stream.Stream.of(pair.theoryCourseId(),pair.labCourseId())).collect(Collectors.toSet());
                var original=expanded.stream().collect(Collectors.toMap(Lesson::getId,l->List.of(l.getSpanUnits(),l.getTeacherId(),l.getClassGroupIds())));
                var pins=new LinkedHashMap<Long,Long>();
                if(scenario.equals("teacher-evening")) {
                    var l=p.getLessons().stream().filter(v->v.getBoundLab()==null && v.getSpanUnits()<=3
                            && !pairedCourseIds.contains(v.getTeachingTask().getCourse().getId())).findFirst().orElseThrow();
                    var pref=new TeacherPreference();pref.setId(-101L);pref.setTeacher(l.getTeachingTask().getTeacher());
                    pref.setDayOfWeek(1);pref.setPeriodLabel("10-12");pref.setPreferenceLevel(100);
                    var added=new ArrayList<>(p.getTeacherPreferences());added.add(pref);p.setTeacherPreferences(added);
                    report.put("inMemoryPreferredTeacher",l.getTeacherId());
                }
                if(scenario.equals("fixed-lessons")) {
                    var previous=rows.get(1);
                    @SuppressWarnings("unchecked")
                    var placements=(List<Map<String,Object>>)previous.get("atomicPlacements");
                    var byId=placements.stream().collect(Collectors.toMap(r->((Number)r.get("id")).longValue(),r->r));
                    for(var l:p.getLessons().stream().limit(10).toList()) {
                        var row=byId.get(l.getId());
                        var position=p.getTimeslots().stream().filter(t->t.getDayOfWeek().equals(row.get("day")) && t.getPeriodNumber().equals(row.get("start"))).findFirst().orElseThrow();
                        l.setTimeslot(position);l.setPinned(true);pins.put(l.getId(),position.getId());
                    }
                }
                long start=System.nanoTime();
                var solved=solver.solve(9800000L+rows.size(),p,best->{});
                var score=scores.updateScore(solved);
                assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));assertEquals(0,score.softScore(TimetableScorePolicy.OVERLAP));
                assertEquals(p.getLessons().size(),solved.getLessons().size());
                var parts=TheoryLabLessonSupport.expand(solved.getLessons(),solved.getTimeslots());
                assertEquals(original.size(),parts.size());
                for(var l:parts) {
                    assertNotNull(l.getTimeslot());
                    assertEquals(original.get(l.getId()),List.of(l.getSpanUnits(),l.getTeacherId(),l.getClassGroupIds()));
                    assertTrue(l.getScheduleRules().isLegalStart(l.getTimeslot().getPeriodNumber(),l.getSpanUnits()));
                    assertFalse(TeacherPreferencePeriods.forbidden(l,l.getTimeslot(),p.getTeacherPreferences()));
                }
                for(var l:solved.getLessons()) {
                    assertTrue(l.getTimeslotRange().contains(l.getTimeslot()));
                    if(l.getBoundLab()!=null) assertTrue(TheoryLabLessonSupport.legalStart(l,l.getTimeslot(),p.getTimeslots(),l.getScheduleRules()));
                    if(pins.containsKey(l.getId())) assertEquals(pins.get(l.getId()),l.getTimeslot().getId());
                }
                var measurement=new TimetableSolution(solved.getTimeslots(),solved.getTeachers(),solved.getTeacherPreferences(),
                        solved.getHistoricalPreferences(),solved.getSolveOptions(),parts);
                var row=TimetableQualityMetrics.measure(measurement);
                row.put("name",scenario);row.put("score",TimetableScorePolicy.snapshotSolution(solved));
                row.put("seconds",Duration.ofNanos(System.nanoTime()-start).toMillis()/1000.0);
                row.put("rules",solved.getLessons().get(0).getScheduleRules());row.put("pinned",pins.size());
                row.put("boundBlocks",solved.getLessons().stream().filter(l->l.getBoundLab()!=null).count());
                assertEquals(p.getUnboundTheoryLabPreferences(),solved.getUnboundTheoryLabPreferences());
                assertEquals(-((Number)row.get("singlePeriodGaps")).longValue(),score.softScore(TimetableScorePolicy.SINGLE_PERIOD_GAP));
                assertEquals(((Number)row.get("unboundConsecutivePairs")).longValue(),score.softScore(TimetableScorePolicy.UNBOUND_CONSECUTIVE));
                assertEquals(((Number)row.get("unboundSameDayPairs")).longValue(),score.softScore(TimetableScorePolicy.UNBOUND_SAME_DAY));
                assertEquals(0L,row.get("singlePeriodGaps"),"current real input has enough capacity to avoid single-period holes");
                var movableByCourse=p.getLessons().stream().collect(Collectors.toMap(l->l.getTeachingTask().getCourse().getId(),l->l));
                long adjacentUpperBound=p.getUnboundTheoryLabPreferences().stream().filter(pair -> {
                    var theory=movableByCourse.get(pair.theoryCourseId());var lab=movableByCourse.get(pair.labCourseId());
                    return theory.getTimeslotRange().stream().anyMatch(a -> lab.getTimeslotRange().stream().anyMatch(b ->
                            a.getDayOfWeek().equals(b.getDayOfWeek())
                            && (a.getPeriodNumber()+theory.getSpanUnits()==b.getPeriodNumber() || b.getPeriodNumber()+lab.getSpanUnits()==a.getPeriodNumber())
                            && theory.getScheduleRules().partOf(Math.min(a.getPeriodNumber(),b.getPeriodNumber()))
                                    ==theory.getScheduleRules().partOf(Math.max(a.getPeriodNumber()+theory.getSpanUnits()-1,b.getPeriodNumber()+lab.getSpanUnits()-1))));
                }).count();
                row.put("unboundConsecutiveDomainUpperBound",adjacentUpperBound);
                if(!scenario.equals("fixed-lessons")) {
                    assertEquals(adjacentUpperBound,((Number)row.get("unboundConsecutivePairs")).longValue(),
                            "default, selected options and positive preferences must retain the attainable higher-priority pairing target");
                }
                row.put("atomicPlacements",solved.getLessons().stream().map(l->Map.<String,Object>of("id",l.getId(),"day",l.getTimeslot().getDayOfWeek(),"start",l.getTimeslot().getPeriodNumber(),"span",l.getSpanUnits())).toList());
                row.put("breakdown",scores.explain(solved).getConstraintMatchTotalMap().values().stream()
                        .collect(Collectors.toMap(t->t.getConstraintName(),t->Map.of("score",t.getScore().toString(),"matches",t.getConstraintMatchCount()),(a,b)->a,TreeMap::new)));
                assertEquals(0L,row.get("teacherConflictPairs"));assertEquals(0L,row.get("overlapPairs"));
                if(scenario.equals("teacher-evening")) assertTrue(score.softScore(TimetableScorePolicy.TEACHER_PREFERENCE)>0,"in-memory evening preference must be honored");
                else assertEquals(0,score.softScore(TimetableScorePolicy.TEACHER_PREFERENCE),"real input has no positive preferences");
                rows.add(row);
                Files.writeString(output.resolve("real-semester-results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report));
            }
        } finally {
            var after=databaseHashes();report.put("databaseAfter",after);report.put("databaseUnchanged",before.equals(after));
            Files.writeString(output.resolve("real-semester-results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report));
            assertEquals(before,after,"all original tables must be unchanged");
        }
    }
}

