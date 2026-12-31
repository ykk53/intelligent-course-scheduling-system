package com.icss.backend.modules.agent;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class AgentResponseComposerTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    AgentResponseComposer composer;
    @BeforeEach void setup(){fixture.setup();composer=new AgentResponseComposer(fixture.mapper);}
    @AfterEach void clear(){fixture.clear();}
    ObjectNode conversation(String text){
        var result=fixture.mapper.createObjectNode();result.put("response_kind","conversation");result.put("dialogue",text);result.putNull("action_proposal");
        result.putArray("fact_sections");result.putArray("fact_row_refs");result.putArray("advice");
        result.putObject("state_patch").putArray("focus_refs");return result;
    }
    @Test void naturalDialogueIsNotSelectedFromARegistryOfFixedReplies(){
        var context=fixture.open("natural-dialogue");
        for(String text:List.of("我是这个平台的排课助手，你可以直接告诉我想解决什么问题。","可以。我们先讨论思路，不读取你的课表。")){
            var result=conversation(text);AgentResponseComposer.validate(context,result,"answer","keep");
            assertEquals(text,composer.compose(context,Map.of(),result,"answer",null,Set.of()));
        }
    }
    @Test void failedOrInvalidatedToolAttemptsCannotBeHiddenAsConversation(){
        var context=fixture.open("attempt-guard");context.attemptedTool();
        assertThrows(BusinessException.class,()->AgentResponseComposer.validate(context,conversation("随便聊聊"),"answer","keep"));
        var read=fixture.open("invalidated-read");fixture.tools.execute(read,"read_timetable",fixture.args());read.invalidateDomain(AgentRuntimeV3Test.CODE+":saved");
        assertTrue(read.observations().isEmpty());
        assertThrows(BusinessException.class,()->AgentResponseComposer.validate(read,conversation("没有发生过查询"),"answer","keep"));
    }
    @Test void conversationCannotCarryFactsActionsOrChangePreview(){
        var context=fixture.open("conversation-contract");var result=conversation("说明");
        assertThrows(BusinessException.class,()->AgentResponseComposer.validate(context,result,"failed","keep"));
        assertThrows(BusinessException.class,()->AgentResponseComposer.validate(context,result,"answer","cancel"));
        result.withArray("fact_sections").add("capabilities");
        assertThrows(BusinessException.class,()->AgentResponseComposer.validate(context,result,"answer","keep"));
    }
    @Test void inheritedIdentityAndActualPreviewRemainServerOwnedDuringConversation(){
        var context=fixture.open("inherited-guard");context.unresolvedIdentity(AgentRuntimeV3Test.CODE,"teacher","完整未知姓名",List.of());
        var result=conversation("我是智能排课助手。");AgentResponseComposer.validate(context,result,"answer","keep");
        String answer=composer.compose(context,Map.of(),result,"answer",Map.of("actionId","owned"),Set.of());
        assertTrue(answer.startsWith("我是智能排课助手。"));assertTrue(answer.contains("对象仍待确认"));assertTrue(answer.contains("尚未执行"));assertEquals(1,context.identityGuards().size());
    }
    @Test void businessNeverDisplaysFreeDialogueAndContextIsOptIn(){
        var context=fixture.open("facts-composition");fixture.tools.execute(context,"read_timetable",fixture.args());
        var result=conversation("伪造已经调课99节");result.put("response_kind","business");
        String answer=composer.compose(context,Map.of("system_context",Map.of("current_scheduling_semester",AgentRuntimeV3Test.CODE)),result,"answer",null,Set.of());
        assertTrue(answer.contains("算法"));assertTrue(answer.contains(AgentRuntimeV3Test.CODE));assertFalse(answer.contains("伪造"));assertFalse(answer.contains("页面学期："));assertFalse(answer.contains("政策检索关闭"));
        result.withArray("fact_sections").add("context");
        assertTrue(composer.compose(context,Map.of(),result,"answer",null,Set.of()).contains("页面学期："));
    }
    @Test void runtimeContextStaysInternalUnlessExplicitlyRequested(){
        var context=fixture.open("internal-metadata");String ref=context.register(Map.of("kind","runtime_context"));var result=conversation("自然回答");
        assertTrue(AgentResponseComposer.publicEvidence(context,result).isEmpty());assertTrue(context.hasEvidence(ref));
        result.put("response_kind","business");assertTrue(AgentResponseComposer.publicEvidence(context,result).isEmpty());
        result.withArray("fact_sections").add("context");assertEquals(1,AgentResponseComposer.publicEvidence(context,result).size());
    }
    @Test void changeTargetQuestionUsesVerifiedRowsAndIsNotHiddenBySummary(){
        var context=fixture.open("change-target-question");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        var result=conversation("");result.put("response_kind","business");result.withArray("fact_sections").add("change_target");
        String row=fixture.mapper.valueToTree(read.facts()).path("placements").get(0).path("row_ref").asText();
        result.withArray("fact_row_refs").add(row);
        assertTrue(composer.compose(context,Map.of(),result,"clarify",null,Set.of(row)).startsWith("请指定目标星期"));
        assertFalse(composer.compose(context,Map.of(),result,"clarify",null,Set.of()).contains("请指定目标星期"));
        assertNull(composer.summary(context,result,"answer",null));
    }
}
