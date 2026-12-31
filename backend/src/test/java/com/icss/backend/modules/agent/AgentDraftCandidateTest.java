package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentDraftCandidateTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    final ScheduleDraftService drafts=mock(ScheduleDraftService.class);
    AgentReadTools readers;
    DraftLessonMoveService nativeMoves;
    AgentDraftCandidateService candidates;
    List<PlacementDTO> placements;
    long version=1;
    @BeforeEach void setup() {
        fixture.setup();fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow().setNeedsSchedule(1);
        var course=fixture.courses.findBySemesterIdAndIsActive(1L,1).get(0);
        course.setSemesterId(1L);course.setIsActive(1);
        placements=new ArrayList<>(List.of(fixture.row(101,1)));
        when(drafts.detail(AgentRuntimeV3Test.CODE,1)).thenAnswer(call->new ScheduleDraftVO(1,"草稿",version,null,1,true,null,
                placements,ScheduleRules.defaults(),null,99L,List.of(10L),List.of(),null));
        readers=new AgentReadTools(fixture.semesters,fixture.courses,fixture.schedules,fixture.analysis,fixture.entities,fixture.mapper,drafts);
        nativeMoves=spy(new DraftLessonMoveService(drafts,fixture.semesters,fixture.courses,mock(ScheduleRuleService.class)));
        candidates=new AgentDraftCandidateService(fixture.contexts,readers,nativeMoves,fixture.mapper);
    }
    @AfterEach void clear(){fixture.clear();}
    RuntimeToolResult read(AgentRuntimeContexts.Context context,Object... filters) {
        var query=fixture.args("source","draft","draft_slot",1);
        for(int i=0;i<filters.length;i+=2)((com.fasterxml.jackson.databind.node.ObjectNode)query).set((String)filters[i],fixture.mapper.valueToTree(filters[i+1]));
        return readers.execute(context,"read_timetable",query);
    }
    JsonNode selection(RuntimeToolResult result) {
        String ref=(String)((Map<?,?>)((List<?>)result.facts().get("placements")).get(0)).get("row_ref");
        return fixture.mapper.valueToTree(Map.of("source_ref",result.sourceRef(),"moves",List.of(Map.of("row_ref",ref,"target_day",2,"target_start",3))));
    }
    @Test void previouslyObservedDraftRowIsRevalidatedAndNativePlanRemainsReadOnly() throws Exception {
        var context=fixture.open("checked");var source=read(context);
        var checked=candidates.check(context,AgentRuntimeV3Test.CODE,selection(source));
        assertEquals(99L,checked.draftId());assertEquals(source.sourceVersion(),checked.sourceVersion());
        assertEquals(1,fixture.mapper.readTree(checked.nativePlanJson()).path("moves").size());
        assertEquals(1,placements.get(0).getStartUnit());
        verify(drafts,never()).savePlacements(anyString(),anyInt(),any(),anyLong(),anyList());
        assertThrows(UnsupportedOperationException.class,()->checked.moves().clear());
    }
    @Test void versionChangeInvalidatesObservedRowsBeforeNativePlanning() {
        var context=fixture.open("changed");var source=read(context);version++;
        assertThrows(BusinessException.class,()->candidates.check(context,AgentRuntimeV3Test.CODE,selection(source)));
        assertFalse(context.hasSource(source.sourceRef()));
        verify(nativeMoves,never()).previewExplicit(anyString(),anyInt(),any(),anyLong(),any(),anyList());
    }
    @Test void closedRequestCannotUseCandidateCheckerEvenWithPreviouslyValidRows() {
        var context=fixture.open("closed");var source=read(context);fixture.contexts.close(context);
        assertThrows(BusinessException.class,()->candidates.check(context,AgentRuntimeV3Test.CODE,selection(source)));
        verify(nativeMoves,never()).previewExplicit(anyString(),anyInt(),any(),anyLong(),any(),anyList());
    }
    @Test void partialCombinedClassReadCannotSilentlyWidenButCompleteObservedGroupCanBeChecked() throws Exception {
        fixture.courses.findBySemesterIdAndIsActive(1L,1).get(0).setClassGroup("地信221;地信222");
        var other=fixture.row(102,1);other.setClassName("地信222");placements.add(other);
        var context=fixture.open("combined");var partial=read(context,"class_name","地信221");
        assertThrows(BusinessException.class,()->candidates.check(context,AgentRuntimeV3Test.CODE,selection(partial)));
        var complete=read(context,"course_id",10L);
        var checked=candidates.check(context,AgentRuntimeV3Test.CODE,selection(complete));
        assertEquals(Set.of("地信221","地信222"),checked.moves().get(0).classNames());
        assertEquals(1,fixture.mapper.readTree(checked.nativePlanJson()).path("moves").size());
        assertEquals(2,placements.size());
    }
}
