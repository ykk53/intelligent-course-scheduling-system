package com.icss.backend.modules.agent;

import com.icss.backend.modules.agent.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentConversationContextTest {
    final AgentRuntimeV3Test f=new AgentRuntimeV3Test();
    final Map<String,Object> scope=Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","draft_slot",0,"class_name","地信221","course_name","算法");
    @BeforeEach void setup(){f.setup();}
    @AfterEach void clear(){f.clear();}
    Map<String,Object> memory(){return Map.of("version",1,"turn_count",3,"active_task",Map.of("original_request","把算法移到晚上","goal","把算法理论课移到晚上","scope",scope,"task_type","theory","phase","choose_slot","pending_question","选择哪个时段？","offered_option_count",3,"time_preferences",Map.of("required_part","evening"),"preference_revision",1));}
    Map<String,Object> saved(Map<String,Object> query,String phase){return Map.of("query_task",query,"pending_request","把算法移到晚上","task_selection",Map.of("scope",AgentTaskContinuation.scope(scope),"task_type","theory"),"response_context",Map.of("next_step",phase,"slot_choices",List.of(Map.of("index",1),Map.of("index",2))));}
    Map<?,?> active(Map<String,Object> memory){return (Map<?,?>)memory.get("active_task");}
    @Test void explanationKeepsTheTaskAndQuestionEvenWhenTheModelSummarisesOnlyTheExplanation(){
        var result=f.mapper.valueToTree(Map.of("response_kind","conversation","status","answer","state_patch",Map.of("goal","解释理论与实验的区别","preferences",List.of())));
        var out=AgentConversationContext.capture(f.open("explain-memory"),memory(),saved(scope,"choose_slot"),result,"先解释一下","一般概念解释",null);
        assertEquals("把算法理论课移到晚上",active(out).get("goal"));assertEquals("theory",active(out).get("task_type"));assertEquals("选择哪个时段？",active(out).get("pending_question"));assertEquals(4,out.get("turn_count"));
    }
    @Test void anUnrelatedReadChangesQueryFocusWithoutDiscardingTheUnfinishedMove(){
        var other=Map.<String,Object>of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","teacher_name","张三");
        var result=f.mapper.valueToTree(Map.of("response_kind","business","status","answer","state_patch",Map.of("goal","查张三教师")));
        var out=AgentConversationContext.capture(f.open("lookup-memory"),memory(),saved(other,"none"),result,"顺便看看张三老师","实际查询结果",null);
        assertEquals(other,out.get("last_query"));assertEquals(scope,active(out).get("scope"));assertEquals("theory",AgentConversationContext.selection(out,scope).get("task_type"));
        assertTrue(AgentConversationContext.selection(out,other).isEmpty());assertEquals("choose_slot",active(out).get("phase"));
    }
    @Test void aNativeAfternoonSearchRevisesEffectivePreferenceWhileRetainingOriginalIntent(){
        var c=f.open("correct-memory");var read=f.tools.execute(c,"read_timetable",f.args("class_name","地信221","course_name","算法"));c.remember("find_available_slots",f.args(),f.mapper.valueToTree(Map.of("status","ok","source_ref",read.sourceRef(),"scope",scope,"facts",Map.of("required_part","afternoon","search_preferences",Map.of("preferred_day",2,"preferred_start",0,"avoid_friday_afternoon",true)))));
        var result=f.mapper.valueToTree(Map.of("response_kind","business","status","answer","state_patch",Map.of("goal","把算法理论课改到下午","preferences",List.of("下午"))));
        var out=AgentConversationContext.capture(c,memory(),saved(scope,"choose_slot"),result,"刚才那门课改下午","新的下午选项",null);
        assertEquals("把算法移到晚上",active(out).get("original_request"));assertEquals("把算法理论课改到下午",active(out).get("goal"));assertEquals("afternoon",((Map<?,?>)active(out).get("time_preferences")).get("required_part"));
        assertEquals(2,active(out).get("preference_revision"));assertEquals(2,active(out).get("offered_option_count"));assertEquals("theory",active(out).get("task_type"));
    }
    @Test void aNewNativeWorkflowReplacesTheOldScopeWithoutInheritingTypeOrTime(){
        var other=Map.<String,Object>of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","class_name","另一班","course_name","数据库");
        var save=new LinkedHashMap<>(saved(other,"choose_slot"));save.put("pending_request","把另一班数据库调到上午");save.put("task_selection",Map.of());
        var result=f.mapper.valueToTree(Map.of("response_kind","business","status","clarify","state_patch",Map.of()));
        var c=f.open("new-memory");String source=c.source(AgentRuntimeV3Test.CODE+":saved","other","v1",null);c.remember("find_available_slots",f.args(),f.mapper.valueToTree(Map.of("status","ok","source_ref",source,"scope",other,"facts",Map.of("required_part","morning"))));
        var out=AgentConversationContext.capture(c,memory(),save,result,"把另一班数据库调到上午","新的上午备选",null);
        assertEquals(other,active(out).get("scope"));assertFalse(active(out).containsKey("task_type"));assertEquals("morning",((Map<?,?>)active(out).get("time_preferences")).get("required_part"));assertEquals("把另一班数据库调到上午",active(out).get("original_request"));
        assertTrue(AgentConversationContext.replacesTask(memory(),other,false));assertFalse(AgentConversationContext.replacesTask(memory(),other,true));
    }
    @Test void anUnrelatedIdentityQuestionDoesNotReplaceTheExistingMoveTask(){
        var other=Map.<String,Object>of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","teacher_name","未知教师");
        var result=f.mapper.valueToTree(Map.of("response_kind","business","status","clarify","state_patch",Map.of("goal","查询未知教师")));
        var out=AgentConversationContext.capture(f.open("identity-detour"),memory(),saved(other,"confirm_identity"),result,"顺便查未知教师","请确认教师名",null);
        assertEquals(other,out.get("last_query"));assertEquals(scope,active(out).get("scope"));assertEquals("把算法理论课移到晚上",active(out).get("goal"));assertEquals("theory",active(out).get("task_type"));
        var preview=new LinkedHashMap<String,Object>((Map<String,Object>)active(memory()));preview.put("phase","review_preview");
        var existing=Map.<String,Object>of("version",1,"active_task",preview);
        var withOldPreview=AgentConversationContext.capture(f.open("identity-with-old-preview"),existing,saved(other,"confirm_identity"),result,"顺便查未知教师","请确认教师名",Map.of("actionId","existing-preview","summary","原任务的预览"));
        assertEquals(scope,active(withOldPreview).get("scope"));assertEquals("review_preview",active(withOldPreview).get("phase"));
    }
    @Test void failedCollectionAndAnExpiredPreviewCannotReviveOldAvailableOptions(){
        var c=f.open("failed-memory");c.rememberFailure("read_timetable",f.args(),"stale","source_changed");
        var result=f.mapper.valueToTree(Map.of("response_kind","business","status","partial","state_patch",Map.of()));
        var out=AgentConversationContext.capture(c,memory(),saved(scope,"none"),result,"继续","查询失效",null);
        assertEquals("needs_reread",active(out).get("phase"));assertEquals(0,active(out).get("offered_option_count"));assertEquals("theory",active(out).get("task_type"));
        var preview=new LinkedHashMap<>((Map<String,Object>)active(memory()));preview.put("phase","review_preview");
        var absent=AgentConversationContext.previewStatus(Map.of("version",1,"active_task",preview),false);assertEquals("needs_reread",active(absent).get("phase"));
    }
    @Test void cancellationAndUnsupportedMemoryVersionsDoNotKeepAnActiveTask(){
        var result=f.mapper.valueToTree(Map.of("query_control","cancel_query"));
        var out=AgentConversationContext.capture(f.open("cancel-memory"),memory(),Map.of(),result,"取消查询","取消",null);
        assertFalse(out.containsKey("active_task"));assertFalse(out.containsKey("last_query"));assertFalse(AgentConversationContext.restore(Map.of("version",99,"active_task",scope)).containsKey("active_task"));
    }
    @Test void structuredMemorySurvivesHistoryEvictionAndANewServiceInstanceButNotANewUserOrSession(){
        var memoryService=new AgentConversationMemoryService(f.mapper,f.repository);
        memoryService.execute("durable-context",AgentRuntimeV3Test.CODE,()->{memoryService.updateState("durable-context",Map.of("conversation_memory",memory()));for(int i=0;i<25;i++)memoryService.appendExchange("durable-context","解释"+i,"回答"+i);return null;});
        var fresh=new AgentConversationMemoryService(f.mapper,f.repository);var restored=AgentConversationContext.restore(fresh.state("durable-context").get("conversation_memory"));
        assertEquals("theory",active(restored).get("task_type"));assertEquals("evening",((Map<?,?>)active(restored).get("time_preferences")).get("required_part"));assertFalse(fresh.chatHistoryText("durable-context").contains("用户：解释0\n"));
        assertFalse(fresh.state("new-context").containsKey("conversation_memory"));
        var other=new com.icss.backend.common.security.UserSession();other.setUserId(99L);com.icss.backend.common.security.AuthContext.set(other);assertFalse(fresh.state("durable-context").containsKey("conversation_memory"));
    }
    @Test void ordinaryAvailabilityWordsCannotSelectAnUnrelatedDraftWithTheSameName(){
        var guide=Map.<String,Object>of("source_catalog",List.of(Map.of("semester_code",AgentRuntimeV3Test.CODE,"sources",List.of(Map.of("source","draft","draft_slot",1,"name","可用")))));
        for(String input:List.of("刚才那门课改到下午，先找可用时段","看看有没有可用的晚上")) {
            var c=f.open("ordinary-word-"+UUID.randomUUID());c.beginIdentityChecks(input,null);c.sourceGuide(guide);assertTrue(c.sourceAllowed(AgentRuntimeV3Test.CODE,"saved",0));
        }
        for(String input:List.of("看看可用","查看《可用》方案","使用可用方案")) {
            var c=f.open("named-draft-"+UUID.randomUUID());c.beginIdentityChecks(input,null);c.sourceGuide(guide);assertFalse(c.sourceAllowed(AgentRuntimeV3Test.CODE,"saved",0));assertTrue(c.sourceAllowed(AgentRuntimeV3Test.CODE,"draft",1));
        }
    }
    @Test void anAlreadyChosenNativeTypeDoesNotPublishAnotherQuestionAboutTheSameChoice(){
        var original=f.courses.findBySemesterIdAndIsActive(1L,1).get(0);original.setTeachingClass("算法-241");
        var lab=new com.icss.backend.modules.course.entity.Course();lab.setId(11L);lab.setCourseName("算法");lab.setClassGroup("地信221");lab.setTeachingClass("算法-241A");
        org.mockito.Mockito.when(f.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(original,lab));
        var second=f.row(2,4);second.setCourseId(11L);var saved=new com.icss.backend.modules.schedule.dto.ScheduleResultVO();saved.setRules(com.icss.backend.modules.system.dto.ScheduleRules.defaults());saved.setPlacements(List.of(f.row(1,1),second));org.mockito.Mockito.when(f.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var c=f.open("known-type-catalog");c.rememberTaskSelection(Map.of("scope",AgentTaskContinuation.scope(scope),"task_type","theory"));
        var read=f.tools.execute(c,"read_timetable",f.args("class_name","地信221","course_name","算法"));var projected=AgentReplyFacts.publish(c,"read_timetable",read,f.mapper);
        assertEquals("theory",projected.facts().get("confirmed_task_type"));assertFalse(projected.facts().toString().contains("你想调整理论课"));
        var changed=new LinkedHashMap<>(scope);changed.put("class_name","另一个班");c.rememberTaskSelection(Map.of("scope",AgentTaskContinuation.scope(changed),"task_type","theory"));
        assertTrue(AgentReplyFacts.publish(c,"read_timetable",read,f.mapper).facts().toString().contains("你想调整理论课"));
    }
    @Test void dialogueMayRecallIntentButCannotRebroadcastAnOldTimetableAsCurrentEvidence(){
        for(String input:List.of("你刚才选择了理论课，希望移到晚上。","理论课侧重概念，实验课侧重操作。接着处理原来的调课。"))assertFalse(AgentConversationContext.dialogueRestatesTimetable(input));
        for(String input:List.of("晚间备选是周一第10-11节。","已列出备选1：周二第十节。","理论课连续2节。"))assertTrue(AgentConversationContext.dialogueRestatesTimetable(input));
    }
}
