package com.icss.backend.modules.agent;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentBusinessNarrativeTest {
    final AgentRuntimeV3Test f=new AgentRuntimeV3Test();
    @BeforeEach void setup(){f.setup();}
    @AfterEach void clear(){f.clear();}
    ObjectNode result(AgentRuntimeContexts.Context c,String ref,String text,String next){
        var r=f.mapper.createObjectNode();r.put("status","clarify");r.putNull("action_proposal");
        var reply=r.putObject("reply");reply.put("text",text);reply.put("next_step",next);reply.putArray("fact_refs").add(ref);
        var cited=r.putArray("evidence_refs");c.requireReplyFact(ref).evidenceRefs().forEach(cited::add);return r;
    }
    String publish(AgentRuntimeContexts.Context c){
        var read=f.tools.execute(c,"read_timetable",f.args());var out=AgentReplyFacts.publish(c,"read_timetable",read,f.mapper);
        return f.mapper.valueToTree(out.facts()).path("reply_facts").get(0).path("fact_ref").asText();
    }
    @Test void llmCanPhraseTheReplyWhileOnlyNativeClausesSupplyEntitiesTimesAndCounts(){
        var c=f.open("narrative");String ref=publish(c);
        var r=result(c,ref,"明白了。{{"+ref+"}}。我先帮你查晚间备选。","search_slots");
        String text=AgentBusinessNarrative.render(c,r,null);
        assertTrue(text.startsWith("明白了。"));assertTrue(text.contains("算法"));assertTrue(text.contains("周一"));assertFalse(text.contains("本轮事实"));
        assertFalse(text.contains("{{"));assertEquals("search_slots",AgentBusinessNarrative.continuation(r).get("next_step"));
    }
    @Test void explicitUngroundedNumbersNamesOrExecutionClaimsCannotRideWithAValidCitation(){
        var c=f.open("unbound");String ref=publish(c);
        for(String text:List.of("已经调整完成。","可以放在周五。","共99课时。","张三有空。","算法已经改好了。","肯定没有冲突。","调课已经生效。","教师时间完全兼容。","可以放心选这个安排。")){
            var r=result(c,ref,"{{"+ref+"}}。"+text,"search_slots");
            assertThrows(BusinessException.class,()->AgentBusinessNarrative.validate(c,r),text);
        }
    }
    @Test void anExactRegisteredNameSupportedByTheSelectedFactIsNotAnUnboundNumber(){
        var c=f.open("literal-registered-name");String ref=publish(c);
        var r=result(c,ref,"算法在地信221的记录是：{{"+ref+"}}。我来查晚间备选。","search_slots");
        assertDoesNotThrow(()->AgentBusinessNarrative.validate(c,r));
    }
    @Test void factsMustBeBothCitedAndBoundAndRemainValidAtCommit(){
        var c=f.open("bindings");String ref=publish(c);var r=result(c,ref,"{{"+ref+"}}。你想自己指定目标吗？","provide_target");
        assertDoesNotThrow(()->AgentBusinessNarrative.validate(c,r));
        r.withArray("evidence_refs").removeAll();assertThrows(BusinessException.class,()->AgentBusinessNarrative.validate(c,r));
        c.requireReplyFact(ref).evidenceRefs().forEach(r.withArray("evidence_refs")::add);
        r.with("reply").put("text","{{fact:00000000-0000-0000-0000-000000000000}}");assertThrows(BusinessException.class,()->AgentBusinessNarrative.validate(c,r));
        r.with("reply").put("text","{{"+ref+"}}");c.invalidateDomain(AgentRuntimeV3Test.CODE+":saved");
        assertThrows(BusinessException.class,()->AgentBusinessNarrative.validate(c,r));
    }
    @Test void identityQuestionDeduplicatesActualCandidatesAndCannotBecomeAnotherBusinessFact(){
        var c=f.open("guard-clause");c.unresolvedIdentity(AgentRuntimeV3Test.CODE,"course","算",List.of("算法","算法"));
        var facts=AgentReplyFacts.guards(c);assertEquals(1,facts.size());String ref=facts.get(0).get("fact_ref").toString();
        var r=result(c,ref,"我先确认一下：{{"+ref+"}}","confirm_identity");
        String answer=AgentBusinessNarrative.render(c,r,null);assertEquals(1,answer.split("《算法》",-1).length-1);assertTrue(answer.contains("取消查询"));
        r.with("reply").put("next_step","choose_slot");assertThrows(BusinessException.class,()->AgentBusinessNarrative.validate(c,r));
        c.cancelQuery();assertThrows(BusinessException.class,()->c.requireReplyFact(ref));
    }
    @Test void courseExpansionNeedsAnActuallyObservedMatchingTaskAndDoesNotRestoreAuthorityFromMemory(){
        var c=f.open("expand");c.resumeQuery(Map.of("semester_code",AgentRuntimeV3Test.CODE,"class_name","地信221"));
        var args=f.args("course_id",10,"class_name","");assertEquals("地信221",c.resumedArguments(args).path("class_name").asText());
        publish(c);assertEquals("",c.resumedArguments(args).path("class_name").asText());
        assertEquals("地信221",c.resumedArguments(f.args("course_id",999,"class_name","")).path("class_name").asText());
    }
    @Test void comparisonMetricRequiresTheScopeFromThatSameNativeComparison(){
        var c=f.open("comparison-clause");var nativeResult=f.tools.execute(c,"compare_timetables",f.mapper.valueToTree(Map.of("left",f.args("class_name","地信221"),"right",f.args("class_name","地信221"))));
        var out=AgentReplyFacts.publish(c,"compare_timetables",nativeResult,f.mapper);var facts=f.mapper.valueToTree(out.facts()).path("reply_facts");
        String scope=facts.get(0).path("fact_ref").asText(),metric=facts.get(1).path("fact_ref").asText();
        var r=result(c,metric,"{{"+metric+"}}。","none");assertThrows(BusinessException.class,()->AgentBusinessNarrative.validate(c,r));
        r.with("reply").withArray("fact_refs").add(scope);r.with("reply").put("text","{{"+scope+"}}。{{"+metric+"}}。");
        assertDoesNotThrow(()->AgentBusinessNarrative.validate(c,r));
    }
    @Test void previewNarrativeRequiresTheActualFinalPreviewAndMatchingSummary(){
        var c=f.open("preview-clause");c.register(Map.of("kind","runtime_context"));
        var facts=AgentReplyFacts.initial(c,Map.of("pending_preview",Map.of("summary","原生调整摘要")),f.mapper);
        String ref=facts.stream().filter(v->v.get("kind").equals("preview")).findFirst().orElseThrow().get("fact_ref").toString();
        var r=result(c,ref,"{{"+ref+"}} 请核对后确认。","review_preview");
        assertThrows(BusinessException.class,()->AgentBusinessNarrative.render(c,r,null));
        assertThrows(BusinessException.class,()->AgentBusinessNarrative.render(c,r,Map.of("actionId","actual","summary","不同摘要")));
        assertTrue(AgentBusinessNarrative.render(c,r,Map.of("actionId","actual","summary","原生调整摘要")).contains("尚未执行"));
    }
    @Test void identityEvidenceFromAnotherSemesterDoesNotProveThisGuard(){
        var c=f.open("guard-proof-semester");String wrong=c.register(Map.of("kind","entity_resolution","semester_code","2039-2040-1"));
        var nativeResult=f.mapper.valueToTree(Map.of("scope",Map.of("semester_code","2039-2040-1"),"evidence_refs",List.of(wrong),"facts",Map.of("resolution",Map.of("type","course","query","算","status","ambiguous"))));
        c.remember("resolve_entities",f.args(),nativeResult);String initial=c.register(Map.of("kind","runtime_context"));
        c.unresolvedIdentity(AgentRuntimeV3Test.CODE,"course","算",List.of("算法"));
        var fact=AgentReplyFacts.guards(c).get(0);assertEquals(List.of(initial),fact.get("evidence_refs"));
    }
    @Test void aBareAcknowledgementIsDifferentFromSupplyingAChoiceOrRequestingNewInformation(){
        for(String text:List.of("是的","好的！","可以","yes"))assertTrue(AgentQueryMemory.acknowledgementWithoutChoice(text));
        for(String text:List.of("是的，选周一第10节","选第二个","可以再查一下周三吗","不是","我想改到上午"))assertFalse(AgentQueryMemory.acknowledgementWithoutChoice(text));
    }
    @Test void oneConfirmedCourseNameCanStillRequireASeparateTheoryExperimentChoice(){
        var original=f.courses.findBySemesterIdAndIsActive(1L,1).get(0);original.setTeachingClass("算法-241");
        var lab=new com.icss.backend.modules.course.entity.Course();lab.setId(11L);lab.setCourseName("算法");lab.setClassGroup("地信221");lab.setTeachingClass("算法-241A");
        when(f.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(original,lab));
        var second=f.row(2,4);second.setCourseId(11L);var saved=new com.icss.backend.modules.schedule.dto.ScheduleResultVO();saved.setRules(com.icss.backend.modules.system.dto.ScheduleRules.defaults());saved.setPlacements(List.of(f.row(1,1),second));when(f.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var c=f.open("task-kind-choice");var read=f.tools.execute(c,"read_timetable",f.args("class_name","地信221","course_name","算法"));var projected=AgentReplyFacts.publish(c,"read_timetable",read,f.mapper);
        String ref=f.mapper.valueToTree(projected.facts()).path("reply_facts").findValuesAsText("fact_ref").stream().filter(id->c.requireReplyFact(id).kind().equals("task_choice")).findFirst().orElseThrow();
        var result=result(c,ref,"明白，课程名称已确认。{{"+ref+"}}","choose_task");
        assertDoesNotThrow(()->AgentBusinessNarrative.validate(c,result));assertTrue(AgentBusinessNarrative.render(c,result,null).contains("两部分一起"));assertTrue(c.identityGuards().isEmpty());
    }
}
