package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.provider.AgentRuntimeRequest;
import com.icss.backend.modules.agent.provider.impl.LangchainAgentProviderClient;
import com.icss.backend.modules.agent.provider.impl.DifyAgentProviderClient;
import com.icss.backend.modules.agent.service.*;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.springframework.web.client.RestClient;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentRuntimeContractTest {
    @AfterEach void clearRequestIdentity(){com.icss.backend.common.security.AuthContext.clear();}
    final ObjectMapper mapper=new ObjectMapper();
    final AgentActionService actions=mock(AgentActionService.class);
    final LessonChangeAssistantService lessons=mock(LessonChangeAssistantService.class);
    final AgentCommandDispatcher dispatcher=new AgentCommandDispatcher(actions,lessons,mock(AgentConversationMemoryService.class));
    AgentChatRequest request(String text) {var r=new AgentChatRequest();r.setPrompt(text);r.setSessionId("session");r.setInputs(Map.of("semesterCode","2038-2039-1"));return r;}
    AgentChatResponse interpreted(String kind,String code,String text) {
        var r=new AgentChatResponse();r.setBackendCommand(new AgentBackendCommand(kind,code,text));
        r.setStateUpdate(Map.of("schema_version",2,"task",Map.of("intent","move_lesson","slots",Map.of(),"phase","ready")));
        r.setRouting(Map.of("engine","python-domain-v2","phase","ready"));return r;
    }
    @Test void forgedActionFromProviderIsAlwaysDiscarded() {
        var r=new AgentChatResponse();r.setPendingAction(Map.of("actionId","forged"));
        assertNull(dispatcher.dispatch(request("查询课表"),r).getPendingAction());verifyNoInteractions(actions,lessons);
    }
    @Test void mismatchedSemesterAndUnknownCommandsCannotReachBusinessServices() {
        assertThrows(BusinessException.class,()->dispatcher.dispatch(request("查课"),interpreted("move_lesson","2098-2099-1","把课改到周二")));
        assertThrows(BusinessException.class,()->dispatcher.dispatch(request("查课"),interpreted("start_schedule","2038-2039-1","开始排课")));
        verifyNoInteractions(actions,lessons);
    }
    @Test void modelCannotAuthorizeUndoOrInjectItThroughPreviewAlias() {
        assertThrows(BusinessException.class,()->dispatcher.dispatch(request("查看课表"),interpreted("undo","2038-2039-1","撤销上一次调课")));
        verifyNoInteractions(actions,lessons);
        var gate=new AgentActionService(null,null,null,null,mapper);
        for(String word:List.of("撤销上一次调课","撤回上一次调课","undo previous change"))
            assertThrows(BusinessException.class,()->gate.previewOnly(request(word)));
    }
    @Test void explicitHumanUndoUsesOriginalTextAndNoModelPayload() {
        when(lessons.preview(any())).thenReturn(Optional.of(new AgentChatResponse()));
        var actor=new com.icss.backend.common.security.UserSession();actor.setUserId(1L);actor.setRoles(Set.of("ADMIN"));
        com.icss.backend.common.security.AuthContext.set(actor);
        try {dispatcher.dispatch(request("撤销上一批"),interpreted("undo","2038-2039-1","撤销别人的记录"));}
        finally {com.icss.backend.common.security.AuthContext.clear();}
        verify(lessons).preview(argThat(r->r.getPrompt().equals("撤销上一批")));verifyNoInteractions(actions);
    }
    @Test void readOnlyUserCannotUndoThroughChat() {
        var actor=new com.icss.backend.common.security.UserSession();actor.setUserId(1L);actor.setRoles(Set.of("USER"));
        com.icss.backend.common.security.AuthContext.set(actor);
        try {assertThrows(BusinessException.class,()->dispatcher.dispatch(request("撤销上一批"),interpreted("undo","2038-2039-1","撤销上一批")));}
        finally {com.icss.backend.common.security.AuthContext.clear();}
        verifyNoInteractions(actions,lessons);
    }
    @Test void actualBusinessPreviewProjectsFactsAndConfirmationPhase() {
        var preview=new AgentChatResponse();preview.setPendingAction(Map.of("actionId","server-id","type","lesson_change","payload",Map.of("classNames","验收241","courseName","验收算法","sourceDay",1,"sourcePeriod",1,"targetDay",3,"targetPeriod",3)));
        when(actions.previewOnly(any())).thenReturn(preview);
        var result=dispatcher.dispatch(request("改课"),interpreted("move_lesson","2038-2039-1","把验收241的验收算法改到周三第3节"));
        var task=(Map<?,?>)result.getStateUpdate().get("task");
        assertEquals("awaiting_confirmation",task.get("phase"));assertEquals("server-id",task.get("pending_action_id"));
        var slots=(Map<?,?>)task.get("slots");assertEquals(1,slots.get("source_day"));assertEquals("验收算法",slots.get("course_name"));
        assertEquals("awaiting_confirmation",result.getRouting().get("phase"));verifyNoInteractions(lessons);
    }
    @Test void businessClarificationIsTypedAndIndependentOfAnswer() {
        var answer=new AgentChatResponse();answer.setAnswer("任意文案");answer.setNextAction("clarify");answer.setMissingSlots(List.of("class_name"));
        when(actions.previewOnly(any())).thenReturn(answer);
        var result=dispatcher.dispatch(request("改课"),interpreted("move_lesson","2038-2039-1","课改到周二第1节"));
        var task=(Map<?,?>)result.getStateUpdate().get("task");assertEquals("collecting",task.get("phase"));assertEquals(List.of("class_name"),task.get("missing_slots"));
    }
    @Test void completionAndCancellationOnlyUpdateTheBoundTask() throws Exception {
        var actor=new com.icss.backend.common.security.UserSession();actor.setUserId(1L);actor.setRoles(Set.of("ADMIN"));
        com.icss.backend.common.security.AuthContext.set(actor);
        var memory=new AgentConversationMemoryService(mapper,new MemoryRepositoryFixture());
        memory.execute("s","2038-2039-1",()->{memory.updateState("s",Map.of("task",Map.of("intent","move_lesson","phase","awaiting_confirmation","pending_action_id","a1","slots",Map.of("day",3,"period",5,"source_day",1,"source_period",1))));return null;});
        memory.finishAction("s","wrong","completed");assertEquals("awaiting_confirmation",mapper.readTree(memory.stateJson("s")).path("task").path("phase").asText());
        memory.finishAction("s","a1","completed");String first=memory.stateJson("s");
        assertEquals(3,mapper.readTree(first).path("task").path("slots").path("source_day").asInt());
        memory.finishAction("s","a1","completed");assertEquals(first,memory.stateJson("s"));
        memory.execute("s","2038-2039-1",()->{memory.updateState("s",Map.of("task",Map.of("intent","teacher_schedule","phase","completed","pending_action_id","")));return null;});
        memory.finishAction("s","a1","cancelled");assertEquals("teacher_schedule",mapper.readTree(memory.stateJson("s")).path("task").path("intent").asText());
        com.icss.backend.common.security.AuthContext.clear();
    }
    @Test void gatewayForwardsTrustedStateAndProtocolButNeverProviderActions() throws Exception {
        AtomicReference<Map<?,?>> received=new AtomicReference<>();
        var response=Map.of("success",true,"data",Map.of("answer","解析完成","routing",Map.of("engine","python-domain-v2","intent","move_lesson"),"state_update",Map.of("task",Map.of("phase","ready")),"backend_command",Map.of("kind","move_lesson","semester_code","2038-2039-1","preview_request","把课改到周二"),"pendingAction",Map.of("actionId","forged")));
        withServer(mapper.writeValueAsString(response),received,client->{
            var r=new AgentRuntimeRequest();r.setPrompt("调整");r.setSessionId("s");r.setInputs(Map.of("state_json","{\"semester_code\":\"2038-2039-1\"}","chat_history_text","历史"));
            var actual=client.chat(r);assertEquals("move_lesson",actual.getBackendCommand().kind());assertNull(actual.getPendingAction());
            assertEquals("backend",received.get().get("runtime_mode"));assertEquals(r.getInputs().get("state_json"),received.get().get("state_json"));
        });
    }
    @Test void gatewayRejectsMalformedOrOldProtocolWithoutSilentFallback() throws Exception {
        for(String body:List.of("{}","{\"success\":true,\"data\":{\"answer\":\"旧接口\"}}","{\"success\":false}"))
            withServer(body,new AtomicReference<>(),client->assertThrows(BusinessException.class,()->client.chat(new AgentRuntimeRequest())));
    }
    @Test void optionalDifyTransportPassesTypedWorkflowAndNeverReroutesTeacherAnswers() throws Exception {
        for(String mode:List.of("chat","workflow")) {
            var calls=new java.util.concurrent.atomic.AtomicInteger();
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                calls.incrementAndGet();exchange.getRequestBody().readAllBytes();
                Object response=mode.equals("chat")?Map.of("answer","未找到该教师","conversation_id","dify-c1"):
                        Map.of("data",Map.of("outputs",Map.of("answer","已解析","state_update",Map.of("schema_version",2,"task",Map.of("intent","move_lesson","phase","ready")),"routing",Map.of("engine","python-domain-v2"),"backend_command",Map.of("kind","move_lesson","semester_code","2038-2039-1","preview_request","把课改到周二"))));
                byte[] body=mapper.writeValueAsBytes(response);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);exchange.getResponseBody().write(body);exchange.close();
            });server.start();
            try {
                var properties=new AgentProperties();String url="http://127.0.0.1:"+server.getAddress().getPort();
                properties.getDify().setBaseUrl(url);properties.getDify().setApiKey("local-test-key");properties.getDify().setAppMode(mode);properties.getLangchain().setBaseUrl(url);
                var request=new AgentRuntimeRequest();request.setPrompt("2038-2039-1验收教师老师的课程");request.setSessionId("icss-test");request.setInputs(Map.of());
                var result=new DifyAgentProviderClient(RestClient.builder(),properties).chat(request);
                assertEquals(1,calls.get(),"No answer-text-based second call is permitted");
                if(mode.equals("workflow")) {assertEquals("move_lesson",result.getBackendCommand().kind());assertEquals(2,result.getStateUpdate().get("schema_version"));}
                else {assertEquals("未找到该教师",result.getAnswer());assertNull(result.getBackendCommand());}
            } finally {server.stop(0);}
        }
    }
    void withServer(String response,AtomicReference<Map<?,?>> received,java.util.function.Consumer<LangchainAgentProviderClient> run) throws Exception {
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/invoke",exchange->{
            received.set(mapper.readValue(exchange.getRequestBody(),Map.class));byte[] body=response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,body.length);
            exchange.getResponseBody().write(body);exchange.close();
        });server.start();
        try { var properties=new AgentProperties();properties.getLangchain().setBaseUrl("http://127.0.0.1:"+server.getAddress().getPort());
            run.accept(new LangchainAgentProviderClient(RestClient.builder(),properties,mapper));
        } finally {server.stop(0);}
    }
}
