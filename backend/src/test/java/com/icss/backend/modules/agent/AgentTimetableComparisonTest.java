package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.EntityResolutionVO;
import com.icss.backend.modules.agent.service.AgentReadTools;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.ScheduleDraftService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentTimetableComparisonTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    final ScheduleDraftService drafts=mock(ScheduleDraftService.class);
    AgentReadTools tools;
    @BeforeEach void setup() {
        fixture.setup();fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow().setNeedsSchedule(1);
        tools=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts);
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.legacy());
        saved.setPlacements(List.of(row(1,"周一",1),row(2,"周五",5),row(3,"周五",7)));
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        when(drafts.detail(AgentRuntimeV3Test.CODE,2)).thenReturn(draft(1));
    }
    @AfterEach void clear(){fixture.clear();}
    PlacementDTO row(long id,String day,int start){var row=fixture.row(id,start);row.setDay(day);row.setSpan(2);return row;}
    ScheduleDraftVO draft(long version) {return new ScheduleDraftVO(2,"连续三天",version,null,3,true,null,
            List.of(row(4,"周一",1),row(5,"周二",1),row(6,"周三",1)),ScheduleRules.legacy(),null,12L,List.of(10L),List.of(),null);}
    JsonNode pair(Object... both) {
        var left=fixture.args(both).deepCopy();var right=fixture.args(both).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode)right).put("source","draft").put("draft_slot",2);
        return fixture.mapper.valueToTree(Map.of("left",left,"right",right));
    }
    JsonNode metric(JsonNode facts,String name) {for(var value:facts.path("metric_comparisons"))if(name.equals(value.path("metric").asText()))return value;return null;}
    @Test void exactWeekdayAndWholeWeekDifferencesHaveOppositeDirectionsAndSeparateSources() {
        var context=fixture.open("compare");var result=tools.execute(context,"compare_timetables",pair("class_name","地信221"));
        assertEquals("ok",result.status());assertNull(result.sourceRef());assertEquals(3,result.evidenceRefs().size());
        var facts=fixture.mapper.valueToTree(result.facts());assertTrue(facts.path("comparison_available").asBoolean());
        var weekdays=metric(facts,"longest_free_weekday_run");assertEquals(3,weekdays.path("left").asInt());assertEquals(2,weekdays.path("right").asInt());
        assertEquals(-1,weekdays.path("right_minus_left").asInt());assertEquals("left_higher",weekdays.path("relation").asText());
        var week=metric(facts,"longest_free_week_run");assertEquals(3,week.path("left").asInt());assertEquals(4,week.path("right").asInt());assertEquals("right_higher",week.path("relation").asText());
        assertEquals(6,metric(facts,"class_periods").path("left").asInt());assertEquals(6,metric(facts,"class_periods").path("right").asInt());
        assertEquals("equal",metric(facts,"class_blocks").path("relation").asText());
        boolean summaryPaired=false;
        for(var line:facts.path("descriptive_metric_summary"))if(line.asText().contains("已保存课表（"+AgentRuntimeV3Test.CODE+"，整周，地信221）：本周最长连续空闲工作日3天")
                && line.asText().contains("连续三天") && line.asText().contains("最长连续空闲工作日2天"))summaryPaired=true;
        assertTrue(summaryPaired,"Canonical facts must bind each value to its actual source and scope");
        String left=facts.path("left").path("source_ref").asText(),right=facts.path("right").path("source_ref").asText();
        assertNotEquals(left,right);assertTrue(context.hasSource(left));assertTrue(context.hasSource(right));
        assertEquals("content_digest",facts.path("left").path("version_kind").asText());assertEquals("draft_revision",facts.path("right").path("version_kind").asText());
        assertFalse(facts.path("left").path("facts").path("analysis").has("status"));
        assertFalse(facts.path("score_comparison_available").asBoolean());assertFalse(facts.path("feasibility_checked").asBoolean());
    }
    @Test void oneDayComparisonDoesNotInventWholeWeekTeachingOrFreeDays() {
        var result=tools.execute(fixture.open("day"),"compare_timetables",pair("day",5));
        var facts=fixture.mapper.valueToTree(result.facts());assertTrue(facts.path("comparison_available").asBoolean());
        assertNull(metric(facts,"longest_free_weekday_run"));assertNull(metric(facts,"teaching_days"));
        assertEquals(4,metric(facts,"class_periods").path("left").asInt());assertEquals(0,metric(facts,"class_periods").path("right").asInt());
    }
    @Test void unresolvedSideDoesNotFallBackToWholeSemesterOrClaimComparisonSucceeded() {
        var unresolved=new EntityResolutionVO();unresolved.setStatus("ambiguous");
        when(fixture.entities.resolveWithinSemester("class","未知乙",AgentRuntimeV3Test.CODE)).thenReturn(unresolved);
        var query=pair();((com.fasterxml.jackson.databind.node.ObjectNode)query.path("left")).put("class_name","未知乙");
        var result=tools.execute(fixture.open("ambiguous"),"compare_timetables",query);
        assertEquals("ambiguous",result.status());var facts=fixture.mapper.valueToTree(result.facts());
        assertFalse(facts.path("comparison_available").asBoolean());assertFalse(facts.has("metric_comparisons"));
        assertTrue(facts.path("left").path("source_ref").isNull());assertFalse(facts.path("left").path("facts").has("analysis"));
        assertEquals("draft",facts.path("right").path("scope").path("source").asText());verifyNoInteractions(fixture.schedules);
    }
    @Test void changedDraftRevokesOldEvidenceAndComparisonIsOneBoundedLogicalRead() {
        var context=fixture.open("stale");var old=tools.execute(context,"compare_timetables",pair());
        when(drafts.detail(AgentRuntimeV3Test.CODE,2)).thenReturn(draft(2));
        assertEquals("stale",tools.execute(context,"compare_timetables",pair()).status());
        assertFalse(context.hasEvidence(old.evidenceRefs().get(1)));
        assertFalse(context.hasEvidence(old.evidenceRefs().get(2)),"A comparison depends on both source versions");
        assertEquals("ok",tools.execute(context,"compare_timetables",pair()).status());
        var bounded=fixture.open("bounded");for(int i=0;i<8;i++)assertEquals("ok",tools.execute(bounded,"compare_timetables",pair()).status());
        assertThrows(BusinessException.class,()->tools.execute(bounded,"compare_timetables",pair()));
    }
    @Test void bothOperandsUseExistingSemesterAndArgumentAuthorization() {
        var query=pair();((com.fasterxml.jackson.databind.node.ObjectNode)query.path("right")).put("semester_code","2098-2099-1");
        assertThrows(BusinessException.class,()->tools.execute(fixture.open("scope"),"compare_timetables",query));
        var injected=pair();((com.fasterxml.jackson.databind.node.ObjectNode)injected.path("left")).put("actor_id",9);
        assertThrows(BusinessException.class,()->tools.execute(fixture.open("injected"),"compare_timetables",injected));
        verify(drafts,never()).save(anyString(),anyInt(),any());
    }
    @Test void invalidRowsExcludedByAnalysisCannotBecomeAZeroLoadComparison() {
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.legacy());saved.setPlacements(List.of(row(8,"非法星期",1)));
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var result=tools.execute(fixture.open("invalid-row"),"compare_timetables",pair());
        assertEquals("unavailable",result.status());assertEquals(false,result.facts().get("comparison_available"));
        assertFalse(result.facts().containsKey("metric_comparisons"));
    }
}
