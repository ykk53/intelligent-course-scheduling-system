package com.icss.backend.modules.schedule.solver;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.modules.schedule.entity.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

/** Replay a stored result and compare a candidate in memory; never solve or save against the source database. */
@SpringBootTest
@EnabledIfEnvironmentVariable(named="ICSS_VERIFY_THEORY_FIRST_LIVE",matches="true")
class UnboundTheoryFirstLiveTest extends RealSemesterAuditSupport {
    @Test void screenshotPairSwap_shouldImproveOrderWithEveryOtherScoreLayerUnchanged() throws Exception {
        var before=databaseHashes();
        try {
            String code=System.getProperty("icss.theoryFirst.semester","2027-2028-1");
            long semesterId=semesters.findByCode(code).orElseThrow().getId();
            long jobId=jdbc.queryForObject("SELECT MAX(id) FROM schedule_job WHERE semester_id=? AND status='completed'",Long.class,semesterId);
            var result=json.readTree(jdbc.queryForObject("SELECT result_summary_json FROM schedule_job WHERE id=?",String.class,jobId));
            var constraints=json.readTree(jdbc.queryForObject("SELECT constraints_json FROM schedule_job WHERE id=?",String.class,jobId));
            Set<String> selected=new HashSet<>();if(constraints!=null) constraints.forEach(c->selected.add(c.asText()));
            int mask=0;for(int i=0;i<ConstraintEffectivenessAuditTest.OPTIONS.size();i++) if(selected.contains(ConstraintEffectivenessAuditTest.OPTIONS.get(i))) mask|=1<<i;
            var p=load(code,mask);
            Map<Long,JsonNode> placements=new HashMap<>();result.path("placements").forEach(row->placements.put(row.path("courseId").asLong(),row));
            for(var lesson:p.getLessons()) {
                var row=placements.get(lesson.getTeachingTask().getCourse().getId());assertNotNull(row,"Current source differs from saved result");
                lesson.setTimeslot(slot(p,row.path("dayOfWeek").asInt(),row.path("startUnit").asInt()));
                assertEquals(lesson.getSpanUnits(),row.path("spanUnits").asInt());
            }
            var theory=p.getLessons().stream().filter(l->l.getTeachingTask().getCourse().getCourseName().equals("程序设计基础")
                    && l.getTeachingTask().getCourse().getClassGroup().equals("软工261")
                    && !l.getTeachingTask().getCourse().getTeachingClass().endsWith("A")).findFirst().orElseThrow();
            var pair=p.getUnboundTheoryLabPreferences().stream().filter(v->v.theoryCourseId().equals(theory.getTeachingTask().getCourse().getId())).findFirst().orElseThrow();
            var lab=p.getLessons().stream().filter(l->l.getTeachingTask().getCourse().getId().equals(pair.labCourseId())).findFirst().orElseThrow();
            assertEquals(2,theory.getSpanUnits());assertEquals(3,lab.getSpanUnits());
            assertEquals(5,theory.getTimeslot().getDayOfWeek());assertEquals(4,theory.getTimeslot().getPeriodNumber());
            assertEquals(5,lab.getTimeslot().getDayOfWeek());assertEquals(1,lab.getTimeslot().getPeriodNumber());
            var reverse=scores.updateScore(p);assertEquals(0,reverse.hardScore(0));
            theory.setTimeslot(slot(p,5,1));lab.setTimeslot(slot(p,5,3));
            var forward=scores.updateScore(p);assertEquals(0,forward.hardScore(0));
            for(int level=0;level<TimetableScorePolicy.SOFT_LEVELS;level++) {
                assertEquals(reverse.softScore(level)+(level==TimetableScorePolicy.UNBOUND_THEORY_FIRST?1:0),forward.softScore(level),"layer "+level);
            }
            assertTrue(forward.compareTo(reverse)>0);
            Path report=Path.of(System.getProperty("icss.theoryFirst.report","../.codex/local-acceptance/theory-first-20261029"));
            Files.createDirectories(report);
            Files.writeString(report.resolve("source-screenshot-replay.json"),json.writerWithDefaultPrettyPrinter().writeValueAsString(Map.of(
                    "jobId",jobId,"semester",code,"readOnly",true,"reverseScore",reverse.toString(),"forwardScore",forward.toString(),
                    "theoryStart",1,"practiceStart",3,"unchangedOtherScoreLayers",true)));
        } finally {
            assertEquals(before,databaseHashes(),"Read-only replay must preserve every source table");
        }
    }
    private Timeslot slot(TimetableSolution p,int day,int period) {
        return p.getTimeslots().stream().filter(t->t.getDayOfWeek()==day && t.getPeriodNumber()==period).findFirst().orElseThrow();
    }
}
