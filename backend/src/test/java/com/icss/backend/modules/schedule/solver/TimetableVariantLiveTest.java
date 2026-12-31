package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.solver.*;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/** Known-feasible real input variants; no settings or business records are written. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_FULL_MATRIX",matches="true")
class TimetableVariantLiveTest extends RealSemesterAuditSupport {
    @Test void realVariants_shouldRetainFeasibilityCompactnessAndSourceData() throws Exception {
        Path output=Path.of(System.getProperty("icss.variants.output","../.codex/local-acceptance/weight-tuning-round2-20261024/variants"));
        Files.createDirectories(output);var before=databaseHashes();
        var witness=json.readTree(Files.readString(Path.of(System.getProperty("icss.variants.witness",
            "../.codex/local-acceptance/weight-tuning-round2-20261024/seeded-baseline/results.json")))).path("scenarios").get(0).path("placements");
        var report=new LinkedHashMap<String,Object>();report.put("databaseBefore",before);var rows=new ArrayList<Map<String,Object>>();report.put("scenarios",rows);
        String profile=System.getProperty("icss.variants.profile","defaults");report.put("profile",profile);
        String[] variants=System.getProperty("icss.variants.cases","reference-543,expanded-666,strict-no-overlap,cross-period,forbidden,pins-10,pins-50,pinned-night,positive-prefs,all-pinned").split(",");
        int[] masks=Arrays.stream(System.getProperty("icss.variants.masks","0,31").split(",")).mapToInt(Integer::parseInt).toArray();
        try {
            var factory=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig().withRandomSeed(20260521L));
            try(var manager=SolverManager.<TimetableSolution,Long>create(factory)) {
                for(String variant:variants) for(int mask:masks) {
                    var problem=load("2025-2026-2",mask);problem.setConstraintWeightOverrides(WeightCalibrationLiveTest.overrides(profile));
                    int m=variant.equals("reference-543")?5:variant.equals("expanded-666")?6:4;
                    int a=variant.equals("expanded-666")?6:4,e=variant.equals("reference-543")?3:variant.equals("expanded-666")?6:4;
                    var rule=new ScheduleRules(new ScheduleRules.PeriodCounts(m,a,e),!variant.equals("strict-no-overlap"),variant.equals("cross-period"),100L);
                    var times=new ArrayList<Timeslot>();
                    for(int day=1;day<=5;day++) for(int p=1;p<=rule.totalPeriods();p++) {
                        var slot=new Timeslot();slot.setId((long)times.size()+1);slot.setDayOfWeek(day);slot.setPeriodNumber(p);times.add(slot);
                    }
                    problem.setTimeslots(times);ScheduleRuleSupport.attach(problem.getLessons(),times,rule);
                    var byId=new HashMap<Long,com.fasterxml.jackson.databind.JsonNode>();witness.forEach(n->byId.put(n.path("id").asLong(),n));
                    var positions=new HashMap<Long,Timeslot>();
                    for(var lesson:problem.getLessons()) {
                        var previous=byId.get(lesson.getId());assertNotNull(previous);assertEquals(lesson.getSpanUnits(),previous.path("span").asInt());
                        int day=previous.path("day").asInt(),p=previous.path("start").asInt();if(p>=5) p+=m-4;
                        int start=p;positions.put(lesson.getId(),times.stream().filter(t->t.getDayOfWeek()==day && t.getPeriodNumber()==start).findFirst().orElseThrow());
                    }
                    int pinCount=variant.equals("pins-10")?32:variant.equals("pins-50")?159:variant.equals("all-pinned")?318:variant.equals("pinned-night")?1:0;
                    var pinned=new TreeMap<Long,Long>();int fixedEvening=0;
                    for(int i=0;i<pinCount;i++) {
                        var lesson=problem.getLessons().get(i);var slot=positions.get(lesson.getId());
                        if(variant.equals("pinned-night")) {slot=times.get(8);fixedEvening=lesson.getSpanUnits();}
                        lesson.setTimeslot(slot);lesson.setPinned(true);pinned.put(lesson.getId(),slot.getId());
                    }
                    if(variant.equals("forbidden")) {
                        var added=new ArrayList<>(problem.getTeacherPreferences());int count=0;
                        for(var teacher:problem.getTeachers()) {
                            var own=problem.getLessons().stream().filter(l->Objects.equals(l.getTeacherId(),teacher.getId())).toList();if(own.isEmpty()) continue;
                            boolean found=false;
                            for(int day=1;day<=5 && !found;day++) {
                                int d=day;
                                if(own.stream().noneMatch(l->positions.get(l.getId()).getDayOfWeek()==d && positions.get(l.getId()).getPeriodNumber()<5)) {
                                    var pref=new TeacherPreference();pref.setTeacher(teacher);pref.setDayOfWeek(d);pref.setPeriodLabel("1-4");pref.setPreferenceLevel(-1);
                                    added.add(pref);count++;found=true;
                                }
                            }
                            if(count==15) break;
                        }
                        assertEquals(15,count);problem.setTeacherPreferences(added);
                    }
                    if(variant.equals("positive-prefs")) {
                        var pref=new TeacherPreference();pref.setTeacher(problem.getLessons().get(0).getTeachingTask().getTeacher());pref.setDayOfWeek(5);pref.setPeriodLabel("5-8");pref.setPreferenceLevel(10000);
                        var prefs=new ArrayList<>(problem.getTeacherPreferences());prefs.add(pref);problem.setTeacherPreferences(prefs);
                    }
                    var source=problem.getLessons().stream().collect(java.util.stream.Collectors.toMap(Lesson::getId,l->List.of(l.getSpanUnits(),l.getTeacherId(),l.getClassGroupIds())));
                    long start=System.nanoTime();var solved=new PrioritizedTimetableSolver(manager,scores).solve(9400000+rows.size(),problem,best->{});
                    var score=scores.updateScore(solved);var row=TimetableQualityMetrics.measure(solved);rows.add(row);
                    row.put("variant",variant);row.put("mask",mask);row.put("rules",rule);row.put("score",score.toString());row.put("seed",20260521L);
                    row.put("expectedEvening",fixedEvening);row.put("pins",pinned);row.put("seconds",Duration.ofNanos(System.nanoTime()-start).toMillis()/1000.0);
                    row.put("teacherPreferences",problem.getTeacherPreferences().stream().map(p->Map.of("teacherId",p.getTeacher().getId(),"day",p.getDayOfWeek(),"period",p.getPeriodLabel(),"level",p.getPreferenceLevel())).toList());
                    Files.writeString(output.resolve("results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report));
                    assertEquals(0,score.initScore());assertEquals(0,score.hardScore(0));assertEquals(0,score.softScore(TimetableScorePolicy.OVERLAP));
                    assertTrue(((Number)row.get("eveningUnits")).longValue()>=fixedEvening,"fixed evening lessons remain unchanged");
                    assertEquals(-((Number)row.get("eveningUnits")).longValue(),score.softScore(TimetableScorePolicy.EVENING));
                    assertEquals(318,row.get("assigned"));assertEquals(0L,row.get("teacherConflictPairs"));assertEquals(0L,row.get("overlapPairs"));
                    int[] days=(int[])row.get("dailyUnits");assertTrue(Arrays.stream(days).max().orElse(0)<=Arrays.stream(days).sum()*.30,"global concentration");
                    if(!variant.equals("all-pinned")) {
                        long gaps=((Number)row.get("withinPartGaps")).longValue();int classes=((Number)row.get("classCount")).intValue();
                        assertTrue(gaps<=Math.ceil(classes*((mask&15)==0?.15:.45)),"compactness gate for "+variant+" mask="+mask+" gaps="+gaps);
                    }
                    for(var l:solved.getLessons()) {
                        assertTrue(rule.isLegalStart(l.getTimeslot().getPeriodNumber(),l.getSpanUnits()));assertEquals(source.get(l.getId()),List.of(l.getSpanUnits(),l.getTeacherId(),l.getClassGroupIds()));
                        if(pinned.containsKey(l.getId())) assertEquals(pinned.get(l.getId()),l.getTimeslot().getId());
                    }
                }
            }
        } finally {
            var after=databaseHashes();report.put("databaseAfter",after);report.put("databaseUnchanged",before.equals(after));
            Files.writeString(output.resolve("results.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(report));assertEquals(before,after);
        }
    }
}
