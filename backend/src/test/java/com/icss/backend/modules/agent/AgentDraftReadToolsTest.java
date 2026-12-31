package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.ScheduleDraftService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentDraftReadToolsTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    final ScheduleDraftService drafts=mock(ScheduleDraftService.class);
    AgentReadTools tools;
    @BeforeEach void setup() {
        fixture.setup();fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow().setNeedsSchedule(1);
        tools=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts);
        when(drafts.detail(AgentRuntimeV3Test.CODE,1)).thenReturn(draft(1,11L,1,List.of(fixture.row(101,2))));
        when(drafts.detail(AgentRuntimeV3Test.CODE,2)).thenReturn(draft(2,12L,1,List.of(fixture.row(102,5))));
    }
    @AfterEach void clear(){fixture.clear();}
    ScheduleDraftVO draft(int slot,long id,long version,List<PlacementDTO> rows) {
        return new ScheduleDraftVO(slot,"方案"+slot,version,null,1,true,null,rows,ScheduleRules.defaults(),null,id,List.of(10L),List.of(),null);
    }
    @Test void listOnlyReturnsServerSavedSourcesWithStableIdentityAndValidity() {
        when(drafts.list(AgentRuntimeV3Test.CODE)).thenReturn(List.of(draft(1,11,1,List.of()),new ScheduleDraftVO(2,null,0,null,0,true,null,null,null,null,null,null,null,null)));
        var result=tools.execute(fixture.open("catalog"),"list_timetable_sources",fixture.args());
        assertNull(result.sourceRef(),"A catalog reference cannot be passed as a timetable source");
        var sources=(List<?>)result.facts().get("sources");assertEquals(2,sources.size());
        assertEquals(11L,((Map<?,?>)sources.get(1)).get("draft_id"));assertEquals(false,result.facts().get("unsaved_workbench_available"));
    }
    @Test void exclusionCountsCoverTheWholeSnapshotWhenTheListIsPaginated() {
        var exclusions=mock(com.icss.backend.modules.schedule.service.ScheduleExclusionService.class);
        when(exclusions.snapshot(anyList())).thenReturn(new ScheduleExclusionSettings(List.of(
                new ScheduleExclusionSettings.ExcludedCourse(10L,"A","自动","教师","班级","",true,true),
                new ScheduleExclusionSettings.ExcludedCourse(11L,"B","手动","教师","班级","",true,false)),"v1"));
        var reader=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts,exclusions);
        var result=reader.execute(fixture.open("exclusion-counts"),"read_rules_and_exclusions",fixture.args("limit",1));
        assertTrue(result.truncated());assertEquals(2,result.facts().get("total_excluded"));
        assertEquals(1L,result.facts().get("automatic_excluded_count"));assertEquals(1L,result.facts().get("manual_only_excluded_count"));
    }
    @Test void changedDraftCannotReuseOldCatalogEvidenceInEitherOrder() {
        when(drafts.list(AgentRuntimeV3Test.CODE)).thenReturn(List.of(draft(1,11,1,List.of())));
        var context=fixture.open("catalog-stale");var catalog=tools.execute(context,"list_timetable_sources",fixture.args());
        when(drafts.detail(AgentRuntimeV3Test.CODE,1)).thenReturn(draft(1,99,1,List.of(fixture.row(101,2))));
        assertEquals("stale",tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1)).status());
        assertFalse(context.hasEvidence(catalog.evidenceRefs().get(0)));
        var fresh=tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1));
        when(drafts.list(AgentRuntimeV3Test.CODE)).thenReturn(List.of(draft(1,99,2,List.of())));
        assertEquals("stale",tools.execute(context,"list_timetable_sources",fixture.args()).status());
        assertFalse(context.hasEvidence(fresh.evidenceRefs().get(0)));
    }
    @Test void savedAndTwoDraftsUseSeparateSourcesAndSnapshotMetrics() {
        var context=fixture.open("separate");
        var saved=tools.execute(context,"read_timetable",fixture.args());
        var first=tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1));
        var second=tools.execute(context,"analyze_timetable",fixture.args("source","draft","draft_slot",2,"limit",1));
        assertEquals(3,Set.of(saved.sourceRef(),first.sourceRef(),second.sourceRef()).size());
        assertEquals("saved",saved.scope().get("source"));assertEquals("draft",first.scope().get("source"));
        assertEquals(12L,second.scope().get("draft_id"));
        assertEquals(1,first.facts().get("total_matching"));assertEquals(2,saved.facts().get("total_matching"));
        assertTrue(second.facts().containsKey("analysis"));verify(drafts,never()).save(anyString(),anyInt(),any());
    }
    @Test void versionChangeInvalidatesDraftEvidenceWhileKeepingSavedEvidence() {
        var context=fixture.open("draft-stale");var saved=tools.execute(context,"read_timetable",fixture.args());
        var old=tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1));
        when(drafts.detail(AgentRuntimeV3Test.CODE,1)).thenReturn(draft(1,11,2,List.of(fixture.row(103,3))));
        var stale=tools.execute(context,"analyze_timetable",fixture.args("source","draft","draft_slot",1,"source_ref",old.sourceRef()));
        assertEquals("stale",stale.status());assertFalse(context.hasEvidence(old.evidenceRefs().get(0)));
        assertTrue(context.hasEvidence(saved.evidenceRefs().get(0)));
        var fresh=tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1));assertEquals("ok",fresh.status());
    }
    @Test void replacingDraftInSameSlotIsStaleEvenWhenVersionRestartsAtOne() {
        var context=fixture.open("replacement");var old=tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1));
        when(drafts.detail(AgentRuntimeV3Test.CODE,1)).thenReturn(draft(1,99,1,List.of(fixture.row(101,2))));
        assertEquals("stale",tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1,"source_ref",old.sourceRef())).status());
    }
    @Test void missingOrInvalidDraftNeverFallsBackToSavedTimetableAndRevokesPriorEvidence() {
        var context=fixture.open("missing");var old=tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1));
        when(drafts.detail(AgentRuntimeV3Test.CODE,1)).thenThrow(new BusinessException(4004,"missing"));
        assertEquals("stale",tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1)).status());
        assertFalse(context.hasEvidence(old.evidenceRefs().get(0)));
        assertEquals("empty",tools.execute(fixture.open("first-missing"),"read_timetable",fixture.args("source","draft","draft_slot",1)).status());
        doThrow(new BusinessException(4002,"invalid")).when(drafts).detail(AgentRuntimeV3Test.CODE,1);
        assertEquals("stale",tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1)).status());
        verifyNoInteractions(fixture.schedules);
    }
    @Test void rulesAndExclusionsPaginateWithoutChangingTotalsOrConfusingSnapshotWithPolicy() {
        var exclusions=mock(com.icss.backend.modules.schedule.service.ScheduleExclusionService.class);
        var settings=new ScheduleExclusionSettings(List.of(
                new ScheduleExclusionSettings.ExcludedCourse(10L,"a","专业实习","张三","地信221","a",true,true),
                new ScheduleExclusionSettings.ExcludedCourse(11L,"b","教育见习","张三","地信221","b",true,false)),"v1");
        when(exclusions.snapshot(anyList())).thenReturn(settings);
        var reader=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts,exclusions);
        var context=fixture.open("rules");var first=reader.execute(context,"read_rules_and_exclusions",fixture.args("limit",1));
        assertEquals(2,first.facts().get("total_excluded"));assertTrue(first.truncated());assertEquals(1,first.nextCursor());
        assertEquals("current_task_settings",first.facts().get("exclusions_source"));
        assertEquals(ScheduleRules.defaults(),first.facts().get("saved_rules"));
        var second=reader.execute(context,"read_rules_and_exclusions",fixture.args("limit",1,"cursor",1,"source_ref",first.sourceRef()));
        assertEquals(first.sourceRef(),second.sourceRef());assertFalse(second.truncated());
        var row=(ScheduleExclusionSettings.ExcludedCourse)((List<?>)second.facts().get("excluded_courses")).get(0);
        assertEquals("教育见习",row.courseName());assertFalse(row.automatic());
        verify(exclusions,never()).updateSettings(anyString(),any());
    }
    @Test void ruleAndTimetableReadsCannotCombineDifferentSnapshotsInEitherOrder() {
        var exclusions=mock(com.icss.backend.modules.schedule.service.ScheduleExclusionService.class);
        when(exclusions.snapshot(anyList())).thenReturn(new ScheduleExclusionSettings(List.of(),"v1"));
        var reader=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts,exclusions);
        var context=fixture.open("cross-tool");var timetable=reader.execute(context,"read_timetable",fixture.args());
        var changed=new ScheduleResultVO();changed.setRules(ScheduleRules.legacy());changed.setPlacements(List.of());
        when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(changed);
        assertEquals("stale",reader.execute(context,"read_rules_and_exclusions",fixture.args()).status());
        assertFalse(context.hasEvidence(timetable.evidenceRefs().get(0)));
        var rules=reader.execute(context,"read_rules_and_exclusions",fixture.args());
        changed.setRules(ScheduleRules.defaults());
        assertEquals("stale",reader.execute(context,"read_timetable",fixture.args()).status());
        assertFalse(context.hasEvidence(rules.evidenceRefs().get(0)));
    }
    @Test void ruleChangeRevokesOldRuleEvidence() {
        var exclusions=mock(com.icss.backend.modules.schedule.service.ScheduleExclusionService.class);
        when(exclusions.snapshot(anyList())).thenReturn(new ScheduleExclusionSettings(List.of(),"v1"));
        var reader=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts,exclusions);
        var context=fixture.open("rules-stale");var old=reader.execute(context,"read_rules_and_exclusions",fixture.args());
        var changed=new ScheduleResultVO();changed.setRules(ScheduleRules.legacy());changed.setPlacements(List.of());when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(changed);
        assertEquals("stale",reader.execute(context,"read_rules_and_exclusions",fixture.args("source_ref",old.sourceRef())).status());
        assertFalse(context.hasEvidence(old.evidenceRefs().get(0)));
    }
    @Test void nextTurnReceivesOnlyServerCreatedSourceDescriptionsAndMustReadAgain() {
        var semesterService=mock(com.icss.backend.modules.report.service.SemesterService.class);
        when(semesterService.list()).thenReturn(new com.icss.backend.modules.report.dto.SemesterSettings(1,AgentRuntimeV3Test.CODE,List.of(
                new com.icss.backend.modules.report.dto.SemesterSettings.Item(1L,AgentRuntimeV3Test.CODE,"验收",null,null,true,false,true))));
        var provider=mock(com.icss.backend.modules.agent.provider.impl.LangchainAgentProviderClient.class);
        var facade=new AgentReadOnlyRuntimeService(fixture.properties,semesterService,fixture.memory,fixture.contexts,provider,mock(AgentActionService.class),fixture.mapper);
        var request=new com.icss.backend.modules.agent.dto.AgentChatRequest();request.setPrompt("比较方案");request.setSessionId("cross-turn");
        var calls=new java.util.concurrent.atomic.AtomicInteger();var refs=new HashSet<String>();
        when(provider.invokeV3(anyMap())).thenAnswer(call->{
            Map<String,Object> body=call.getArgument(0);
            if(calls.incrementAndGet()==2) {
                var previous=fixture.mapper.valueToTree(body.get("runtime_context")).path("previous_sources");
                assertEquals(1,previous.size());assertEquals(1,previous.get(0).path("scope").path("draft_slot").asInt());
                assertTrue(previous.get(0).path("requires_reread").asBoolean());
                assertFalse(previous.toString().contains("source:"));assertFalse(previous.toString().contains("ev:"));
            }
            var context=fixture.contexts.require((String)body.get("tool_context_ref"));
            var read=tools.execute(context,"analyze_timetable",fixture.args("source","draft","draft_slot",1));
            assertTrue(refs.add(read.sourceRef()),"Each turn must acquire a new source reference");
            Map<String,Object> result=new LinkedHashMap<>();
            for(String key:List.of("protocol_version","request_id","trace_id","runtime_build"))result.put(key,body.get(key));
            result.put("status","answer");result.put("answer","已读取方案");result.put("evidence_refs",read.evidenceRefs());result.put("action_proposal",null);
            result.put("state_patch",Map.of("goal","比较方案","focus_refs",List.of(read.sourceRef()),"preferences",List.of(),"open_questions",List.of()));
            result.put("warnings",List.of());result.put("model","test");result.put("usage",Map.of("model_calls",1,"tool_calls",1,"input_tokens",1,"output_tokens",1));
            return fixture.mapper.valueToTree(result);
        });
        var traces=new AgentTraceService(mock(org.springframework.jdbc.core.JdbcTemplate.class),fixture.mapper);
        for(int turn=0;turn<2;turn++)traces.run("chat","cross-turn",AgentRuntimeV3Test.CODE,()->fixture.memory.execute("cross-turn",AgentRuntimeV3Test.CODE,()->{
            var response=facade.chat(request);fixture.memory.updateState("cross-turn",response.getStateUpdate());return response;
        }));
        verify(drafts,times(2)).detail(AgentRuntimeV3Test.CODE,1);
    }
    @Test void slotAndSourceMustAgreeAndHistoricalSemesterCannotReadDrafts() {
        var context=fixture.open("validation");
        assertThrows(BusinessException.class,()->tools.execute(context,"read_timetable",fixture.args("source","draft")));
        assertThrows(BusinessException.class,()->tools.execute(context,"read_timetable",fixture.args("draft_slot",1)));
        fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow().setNeedsSchedule(0);
        assertEquals("unavailable",tools.execute(context,"read_timetable",fixture.args("source","draft","draft_slot",1)).status());
        verifyNoInteractions(drafts);
    }
}
