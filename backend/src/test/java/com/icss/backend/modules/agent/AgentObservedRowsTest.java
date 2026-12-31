package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import org.junit.jupiter.api.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentObservedRowsTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    @BeforeEach void setup(){fixture.setup();}
    @AfterEach void clear(){fixture.clear();}
    String ref(Map<String,Object> facts) {return (String)((Map<?,?>)((List<?>)facts.get("placements")).get(0)).get("row_ref");}
    @Test void onlyReadPageRowsGainImmutableReferencesAndNumericIdsCannotBeSubstituted() {
        var context=fixture.open("pages");
        var first=fixture.tools.execute(context,"read_timetable",fixture.args("limit",1));
        String firstRef=ref(first.facts());var row=context.requireRow(first.sourceRef(),firstRef);
        assertEquals(1L,row.placementId());assertEquals(10L,row.courseId());assertEquals(1,row.startPeriod());
        assertThrows(BusinessException.class,()->context.requireRow(first.sourceRef(),"2"));
        assertThrows(UnsupportedOperationException.class,()->row.scope().put("source","draft"));
        var next=fixture.tools.execute(context,"read_timetable",fixture.args("limit",1,"cursor",1,"source_ref",first.sourceRef()));
        String nextRef=ref(next.facts());assertNotEquals(firstRef,nextRef);
        assertEquals(2L,context.requireRow(next.sourceRef(),nextRef).placementId());
        assertEquals(firstRef,ref(fixture.tools.execute(context,"read_timetable",fixture.args("limit",1)).facts()));
    }
    @Test void otherRequestOrChangedSourceCannotUseRowReferences() {
        var context=fixture.open("owner");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String rowRef=ref(read.facts());
        assertThrows(BusinessException.class,()->fixture.open("other").requireRow(read.sourceRef(),rowRef));
        context.invalidateDomain(AgentRuntimeV3Test.CODE+":saved");
        assertThrows(BusinessException.class,()->context.requireRow(read.sourceRef(),rowRef));
    }
    @Test void descriptionIsDefensiveAndCatalogRulesSourcesCannotMintRowReferences() {
        var context=fixture.open("description");var scope=new LinkedHashMap<String,Object>(Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved"));
        String source=context.source(AgentRuntimeV3Test.CODE+":saved","scope","v1",null);
        var original=fixture.row(7,3);String ref=context.registerRow(source,scope,original,ScheduleRules.defaults());
        original.setStartUnit(9);scope.put("source","draft");
        assertEquals(3,context.requireRow(source,ref).startPeriod());assertEquals("saved",context.requireRow(source,ref).scope().get("source"));
        String rules=context.source(AgentRuntimeV3Test.CODE+":rules","rules","v1",null);
        assertThrows(BusinessException.class,()->context.registerRow(rules,Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved"),original,ScheduleRules.defaults()));
        assertThrows(BusinessException.class,()->context.requireRow(rules,ref));
    }
    @Test void rowReferenceCapacityIsBoundedAndInvalidFieldsAreNotRegistered() {
        var context=fixture.open("bounded");var scope=Map.<String,Object>of("semester_code",AgentRuntimeV3Test.CODE,"source","saved");
        String source=context.source(AgentRuntimeV3Test.CODE+":saved","scope","v1",null);
        var invalid=fixture.row(1,1);invalid.setDay("未知日期");assertNull(context.registerRow(source,scope,invalid,ScheduleRules.defaults()));
        invalid.setDay("周一");invalid.setSpan(0);assertNull(context.registerRow(source,scope,invalid,ScheduleRules.defaults()));
        for(int i=0;i<800;i++)assertNotNull(context.registerRow(source,scope,fixture.row(i+1,1),ScheduleRules.defaults()));
        assertThrows(BusinessException.class,()->context.registerRow(source,scope,fixture.row(801,1),ScheduleRules.defaults()));
    }
}
