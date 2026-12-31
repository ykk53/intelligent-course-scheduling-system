package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentChangeSelectionTest {
    final AgentRuntimeV3Test fixture = new AgentRuntimeV3Test();
    @BeforeEach void setup() { fixture.setup(); }
    @AfterEach void clear() { fixture.clear(); }
    JsonNode input(String source, String row, Object day, Object start, Object... extras) {
        var move = new LinkedHashMap<String,Object>(Map.of("row_ref", row, "target_day", day, "target_start", start));
        for (int i=0;i<extras.length;i+=2) move.put((String)extras[i],extras[i+1]);
        return fixture.mapper.valueToTree(Map.of("source_ref", source, "moves", List.of(move)));
    }
    @Test void actualRowLengthAndRulesAreUsedWithoutTreatingPlacementIdAsLessonId() {
        var context = fixture.open("rules");
        var scope = Map.<String,Object>of("semester_code",AgentRuntimeV3Test.CODE,"source","saved");
        String source = context.source(AgentRuntimeV3Test.CODE+":saved","scope","v1",null);
        var row=fixture.row(987,1); row.setSpan(2);
        var rules=new ScheduleRules(new ScheduleRules.PeriodCounts(5,4,3),false,false,7L);
        String ref=context.registerRow(source,scope,row,rules);
        var parsed=AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input(source,ref,2,4));
        assertEquals(987L,parsed.moves().get(0).original().placementId());
        assertEquals(2,parsed.moves().get(0).original().periodCount());
        assertEquals(rules,parsed.moves().get(0).original().rules());
        assertThrows(UnsupportedOperationException.class,()->parsed.moves().clear());
        // Period 5 is legal under the default crossing policy only for a one-period lesson.
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input(source,ref,2,5)));
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input(source,ref,2,Integer.MAX_VALUE)));
    }
    @Test void modelCannotSupplyAuthorityOrReplaceObservedDurationAndIdentity() {
        var context=fixture.open("authority");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String ref=(String)((Map<?,?>)((List<?>)read.facts().get("placements")).get(0)).get("row_ref");
        for (String key:List.of("action_id","confirmed","lesson_id","course_id","target_span","semester_code"))
            assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input(read.sourceRef(),ref,2,3,key,1)));
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input(read.sourceRef(),"1",2,3)));
    }
    @Test void crossSemesterStaleAndForeignRequestReferencesCannotBecomeSelections() {
        var context=fixture.open("scope");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String ref=(String)((Map<?,?>)((List<?>)read.facts().get("placements")).get(0)).get("row_ref");
        var input=input(read.sourceRef(),ref,2,3);
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,"other-semester",input));
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(fixture.open("foreign"),AgentRuntimeV3Test.CODE,input));
        context.invalidateDomain(AgentRuntimeV3Test.CODE+":saved");
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input));
    }
    @Test void repeatedCourseRowsAreNotSilentlyCollapsedIntoAWholeCourseMove() {
        var context=fixture.open("duplicate");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        var rows=(List<?>)read.facts().get("placements");
        var moves=rows.stream().map(row->Map.of("row_ref",((Map<?,?>)row).get("row_ref"),"target_day",2,"target_start",3)).toList();
        var input=fixture.mapper.valueToTree(Map.of("source_ref",read.sourceRef(),"moves",moves));
        assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input));
    }
    @Test void fractionalWeekendAndNoOpTargetsAreRejected() {
        var context=fixture.open("targets");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String ref=(String)((Map<?,?>)((List<?>)read.facts().get("placements")).get(0)).get("row_ref");
        for (var pair:List.of(List.of(2,3.0),List.of(6,3),List.of(1,1)))
            assertThrows(BusinessException.class,()->AgentChangeSelection.parse(context,AgentRuntimeV3Test.CODE,input(read.sourceRef(),ref,pair.get(0),pair.get(1))));
    }
}
