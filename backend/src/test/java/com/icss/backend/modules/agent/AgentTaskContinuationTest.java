package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.agent.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentTaskContinuationTest {
    final AgentRuntimeV3Test f=new AgentRuntimeV3Test();
    final Map<String,Object> task=Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","draft_slot",0,"class_name","地信221","course_name","算法");
    @BeforeEach void setup(){f.setup();f.courses.findBySemesterIdAndIsActive(1L,1).get(0).setTeachingClass("算法-241");}
    @AfterEach void clear(){f.clear();}
    List<Map<String,String>> history(String answer){return List.of(Map.of("role","assistant","content",answer));}
    Map<String,Object> state(String answer){return new LinkedHashMap<>(Map.of("query_task",task,"pending_request","把算法移到晚上","response_context",Map.of("next_step","choose_task","last_reply",answer)));}
    AgentRuntimeContexts.Context read(String session){var c=f.open(session);f.tools.execute(c,"read_timetable",f.args("class_name","地信221","course_name","算法"));return c;}
    @Test void explicitTheoryChoiceIsNativeCheckedAndPersistsAcrossTheFollowingOptionAnswer(){
        String answer="你想调整理论课、实验课，还是一起？";var prepared=AgentTaskContinuation.prepare(state(answer),history(answer),"理论课",false);
        var c=read("persist-type");var captured=AgentTaskContinuation.captureTask(c,task,prepared.get("task_selection"),"理论课","把算法移到晚上");
        assertEquals("theory",captured.get("task_type"));assertTrue(c.identityGuards().isEmpty());
        var next=state("请选择备选");next.put("task_selection",captured);next.put("response_context",Map.of("next_step","choose_slot","last_reply","请选择备选"));
        var continued=AgentTaskContinuation.prepare(next,history("请选择备选"),"备选一",false);
        assertEquals(captured,continued.get("task_selection"));assertEquals(true,continued.get("continuing"));assertEquals(true,continued.get("slot_selection_unavailable"));
    }
    @Test void availabilityScopeDoesNotEraseTheCourseFromQueryMemory(){
        var c=read("keep-course");c.remember("find_available_slots",f.args(),f.mapper.valueToTree(Map.of("scope",Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","class_name","地信221"))));
        assertEquals("算法",AgentQueryMemory.capture(c,task).get("course_name"));
    }
    @Test void onlyTheOptionsActuallyPresentedAreBoundAndNativeTargetsCannotBeReordered(){
        var c=read("shown-options");var first=c.observations().get(0).result();String source=first.path("source_ref").asText(),row=first.path("facts").path("placements").get(0).path("row_ref").asText();
        String proof=c.register(Map.of("kind","find_available_slots","source_ref",source));
        var nativeResult=new RuntimeToolResult("ok",source,List.of(proof),f.mapper.convertValue(first.path("scope"),Map.class),first.path("source_version").asText(),
                Map.of("row_ref",row,"validation_version","business-v1","options",List.of(Map.of("day",2,"start",10,"period_count",1,"label","周二 第10节","part","晚上"),Map.of("day",3,"start",10,"period_count",1,"label","周三 第10节","part","晚上"))),List.of(),List.of(),false,null,null);
        c.remember("find_available_slots",f.args(),f.mapper.valueToTree(nativeResult));var published=AgentReplyFacts.publish(c,"find_available_slots",nativeResult,f.mapper);
        String fact=f.mapper.valueToTree(published.facts()).path("reply_facts").get(0).path("fact_ref").asText();
        var result=f.mapper.valueToTree(Map.of("reply",Map.of("next_step","choose_slot","fact_refs",List.of(fact))));
        var options=AgentTaskContinuation.captureOptions(c,result,task);assertEquals(1,options.size());var selected=options.get(0);assertEquals(2,selected.get("target_day"));assertEquals(10,selected.get("target_start"));
        c.selectSlot(selected);var move=new AgentChangeSelection.Move(row,c.requireRow(source,row),2,10);assertDoesNotThrow(()->AgentTaskContinuation.validate(c,List.of(move)));
        assertThrows(BusinessException.class,()->AgentTaskContinuation.validate(c,List.of(new AgentChangeSelection.Move(row,move.original(),3,10))));
        assertDoesNotThrow(()->AgentTaskContinuation.validateBusinessVersion(c,"business-v1"));assertThrows(BusinessException.class,()->AgentTaskContinuation.validateBusinessVersion(c,"business-v2"));
        var stale=new LinkedHashMap<>(selected);stale.put("source_version","changed");c.selectSlot(stale);assertThrows(BusinessException.class,()->AgentTaskContinuation.validate(c,List.of(move)));
        assertTrue(selected.keySet().stream().noneMatch(key->key.endsWith("_ref") || key.equals("actionId")));
    }
    @Test void theObservedLegacyConversationCanRecoverTheoryAndAnExactTargetWithoutOldReferences(){
        String original="把算法移到晚上",question="明白，课程名称已确认。这门课在该班同时有理论课和实验/实践课。你想调整理论课、实验课，还是两部分一起调整？";
        String answer="地信221《算法》理论。备选1：周一 第10-11节（晚上，连续2节）、备选2：周一 第11-12节（晚上，连续2节）";
        var old=new LinkedHashMap<>(state(answer));old.put("query_task",Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","class_name","地信221"));
        old.put("pending_request",original);old.put("response_context",Map.of("next_step","choose_slot","last_reply",answer,"option_count",2));
        old.put("evidence_context",List.of(Map.of("kind","read_timetable","scope",task,"source_version","v1"),Map.of("kind","read_timetable","scope",Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","course_id",10),"source_version","v1")));
        var messages=List.of(Map.of("role","user","content",original),Map.of("role","assistant","content",question),Map.of("role","user","content","理论课"),Map.of("role","assistant","content",answer));
        var restored=AgentTaskContinuation.prepare(old,messages,"备选一",false);assertEquals("算法",((Map<?,?>)restored.get("query_task")).get("course_name"));
        var selected=(Map<?,?>)restored.get("selected_slot");assertNotNull(selected);assertEquals(1,selected.get("target_day"));assertEquals(10,selected.get("target_start"));assertEquals("theory",selected.get("task_type"));
        assertFalse(AgentTaskContinuation.prepare(old,messages,"备选一",true).containsKey("selected_slot"));
        assertFalse(AgentTaskContinuation.prepare(old,history("另外一个问题"),"备选一",false).containsKey("selected_slot"));
        assertFalse(AgentTaskContinuation.prepare(old,messages,"帮我调整另一个班的课",false).containsKey("selected_slot"));
    }
    @Test void changingTaskTypeOrScopeDoesNotReusePreviouslyOfferedSlots(){
        var old=state("选哪个");old.put("task_selection",Map.of("scope",AgentTaskContinuation.scope(task),"task_type","theory"));old.put("response_context",Map.of("next_step","choose_slot","last_reply","选哪个","slot_choices",List.of(Map.of("index",1,"scope",AgentTaskContinuation.scope(task),"target_day",2))));
        var changed=AgentTaskContinuation.prepare(old,history("选哪个"),"实验课",false);assertEquals("experimental_practical",((Map<?,?>)changed.get("task_selection")).get("task_type"));assertFalse(changed.containsKey("selected_slot"));
        var prior=Map.of("index",1,"scope",AgentTaskContinuation.scope(task),"task_type","theory","target_day",2);
        assertTrue(AgentTaskContinuation.retainedOptions(List.of(prior),changed.get("task_selection")).isEmpty());
        old.put("task_selection",changed.get("task_selection"));old.put("response_context",Map.of("next_step","choose_slot","last_reply","选哪个","slot_choices",List.of(prior)));
        var next=AgentTaskContinuation.prepare(old,history("选哪个"),"备选一",false);assertFalse(next.containsKey("selected_slot"));assertEquals(true,next.get("slot_selection_unavailable"));
        assertFalse(AgentTaskContinuation.prepare(old,history("选哪个"),"取消查询",false).containsKey("task_selection"));
        old.put("query_task",Map.of("semester_code","2039-2040-1","source","saved","class_name","地信221","course_name","算法"));
        assertFalse(AgentTaskContinuation.prepare(old,history("选哪个"),"备选一",false).containsKey("selected_slot"));
    }
    @Test void nativeTaskMismatchDoesNotPersistAUserSuppliedType(){
        var c=read("mismatched-lab");assertTrue(AgentTaskContinuation.captureTask(c,task,Map.of("scope",AgentTaskContinuation.scope(task),"task_type","experimental_practical"),"实验课","").isEmpty());
        assertEquals("theory",AgentTaskContinuation.captureTask(c,task,Map.of(),"把算法理论课移到晚上","").get("task_type"));
        for(String value:List.of("不是理论课","不要调整理论课","先选理论课再调实验课"))assertEquals("",AgentTaskContinuation.taskType(value));
    }
}
