package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.service.*;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class AgentRunRegistryTest {
    final ObjectMapper mapper=new ObjectMapper();
    final MemoryRepositoryFixture repository=new MemoryRepositoryFixture();
    final AgentRunRegistry runs=new AgentRunRegistry(repository,mapper);
    final AgentConversationMemoryService memory=new AgentConversationMemoryService(mapper,repository,runs);
    @BeforeEach void login(){actor(1);}
    @AfterEach void clear(){AuthContext.clear();}
    void actor(long id){var user=new UserSession();user.setUserId(id);user.setUsername("user"+id);user.setRoles(Set.of("USER"));AuthContext.set(user);}
    AgentChatRequest request(){var r=new AgentChatRequest();r.setRequestId(UUID.randomUUID().toString());r.setSessionId("session");r.setPrompt("查询课表");r.setInputs(Map.of("semesterCode","2026-2027-1"));return r;}
    AgentChatResponse answer(){var r=new AgentChatResponse();r.setAnswer("结果");r.setRuntimeStatus("answer");return r;}
    void code(int expected,Runnable operation){assertEquals(expected,assertThrows(BusinessException.class,operation::run).getCode());}
    void await(CountDownLatch latch){try {assertTrue(latch.await(5,TimeUnit.SECONDS));}catch(InterruptedException e){throw new RuntimeException(e);}}

    @Test void cancellationFencesToolsAndLateConversationCommitWithoutClearingEarlierHistory() throws Exception {
        memory.execute("session",null,()->{memory.appendExchange("session","旧问题","旧回答");return null;});
        String before=repository.find(1,"session").orElseThrow().messages();
        var request=request();var started=new CountDownLatch(1);var resume=new CountDownLatch(1);
        var executor=Executors.newSingleThreadExecutor();
        try {
            var future=executor.submit(()->{actor(1);try{return runs.execute(request,()->memory.execute("session",null,()->{
                var snapshot=memory.runtimeSnapshot();started.countDown();await(resume);
                code(4091,()->repository.assertActive(snapshot));memory.appendExchange("session","迟到问题","迟到回答");return answer();
            }));}finally{AuthContext.clear();}});
            await(started);
            assertTrue(runs.status(request.getRequestId(),"session").cancellable());
            assertEquals("cancelled",runs.cancel(request.getRequestId(),"session").status());
            memory.execute("session",null,()->{memory.appendExchange("session","下一轮问题","下一轮回答");return null;});
            String afterNextTurn=repository.find(1,"session").orElseThrow().messages();assertNotEquals(before,afterNextTurn);
            resume.countDown();
            var error=assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));
            assertEquals(4092,((BusinessException)error.getCause()).getCode());
            assertEquals(afterNextTurn,repository.find(1,"session").orElseThrow().messages());
            assertEquals("cancelled",runs.cancel(request.getRequestId(),"session").status());
        }finally{resume.countDown();executor.shutdownNow();}
    }
    @Test void cancellationBeforeLeaseBindingAbortsBeforeModelWork() throws Exception {
        var request=request();var started=new CountDownLatch(1);var resume=new CountDownLatch(1);var calls=new AtomicInteger();
        var executor=Executors.newSingleThreadExecutor();
        try {
            var future=executor.submit(()->{actor(1);try{return runs.execute(request,()->{
                started.countDown();await(resume);return memory.execute("session",null,()->{calls.incrementAndGet();return answer();});
            });}finally{AuthContext.clear();}});
            await(started);assertEquals("cancelled",runs.cancel(request.getRequestId(),"session").status());resume.countDown();
            assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));assertEquals(0,calls.get());
            assertNull(repository.find(1,"session").orElseThrow().token());
        }finally{resume.countDown();executor.shutdownNow();}
    }
    @Test void resetRemovesCompletedAnswerReceiptsAndRequiresANewRequestId() {
        var request=request();runs.execute(request,()->memory.execute("session",null,this::answer));
        assertNotNull(runs.status(request.getRequestId(),"session").result());
        memory.reset("session",()->{});
        var status=runs.status(request.getRequestId(),"session");assertEquals("expired",status.status());assertNull(status.result());
        code(4093,()->runs.execute(request,this::answer));
        request.setRequestId(UUID.randomUUID().toString());assertNotNull(runs.execute(request,()->memory.execute("session",null,this::answer)));
    }
    @Test void resetImmediatelyExpiresRunningReceiptAndToolAuthorityBeforeProviderReturns() throws Exception {
        var request=request();var started=new CountDownLatch(1);var resume=new CountDownLatch(1);
        var properties=new com.icss.backend.modules.agent.config.AgentProperties();properties.getLangchain().setServiceKey("test-key-00000000000000000000000000000");
        var contexts=new AgentRuntimeContexts(properties,repository,runs);
        var context=new java.util.concurrent.atomic.AtomicReference<AgentRuntimeContexts.Context>();
        var executor=Executors.newSingleThreadExecutor();
        try {
            var future=executor.submit(()->{actor(1);try{return runs.execute(request,()->memory.execute("session",null,()->{
                context.set(contexts.open(memory.runtimeSnapshot(),Set.of("2026-2027-1"),UUID.randomUUID().toString()));
                started.countDown();await(resume);memory.appendExchange("session","迟到问题","迟到回答");return answer();
            }));}finally{AuthContext.clear();}});
            await(started);memory.reset("session",()->{});
            assertEquals("expired",runs.status(request.getRequestId(),"session").status());
            code(4091,()->contexts.require(context.get().ref));resume.countDown();
            var error=assertThrows(ExecutionException.class,()->future.get(5,TimeUnit.SECONDS));assertEquals(4091,((BusinessException)error.getCause()).getCode());
            assertEquals("[]",repository.find(1,"session").orElseThrow().messages());
        }finally{resume.countDown();executor.shutdownNow();}
    }
    @Test void completedCommitWinsAndReceiptRecoversSameAnswerWithoutReexecuting() {
        var request=request();var calls=new AtomicInteger();
        var result=runs.execute(request,()->memory.execute("session",null,()->{calls.incrementAndGet();return answer();}));
        assertEquals("completed",runs.cancel(request.getRequestId(),"session").status());
        assertSame(result,runs.status(request.getRequestId(),"session").result());
        assertSame(result,runs.execute(request,()->{fail("Duplicate invoked model");return null;}));assertEquals(1,calls.get());
    }
    @Test void duplicateRunningRequestAndChangedPayloadNeverExecuteAgain() {
        var request=request();
        runs.execute(request,()->{
            code(4093,()->runs.execute(request,()->{fail("Duplicate invoked model");return null;}));
            request.setPrompt("另一问题");code(4002,()->runs.execute(request,()->answer()));request.setPrompt("查询课表");
            return answer();
        });
    }
    @Test void receiptIsBoundToRealActorAndSessionIncludingCancel() {
        var request=request();runs.execute(request,this::answer);
        code(4004,()->runs.status(request.getRequestId(),"other"));actor(2);
        code(4004,()->runs.status(request.getRequestId(),"session"));code(4004,()->runs.cancel(request.getRequestId(),"session"));
        assertEquals("结果",runs.execute(request,this::answer).getAnswer());
    }
    @Test void failedOrUnknownRequestsAreNeverReportedAsCompletedOrRetried() {
        var request=request();code(4100,()->runs.execute(request,()->{throw new BusinessException(4100,"模型不可用");}));
        assertEquals("failed",runs.status(request.getRequestId(),"session").status());
        code(4093,()->runs.execute(request,this::answer));
        code(4004,()->runs.status(UUID.randomUUID().toString(),"session"));
        request.setRequestId("invalid");code(4001,()->runs.execute(request,this::answer));
    }
    @Test void cancellingOldCompletedRunDoesNotRevokeNextLease() {
        var request=request();runs.execute(request,()->memory.execute("session",null,this::answer));
        var next=repository.acquire(1,"session");
        assertEquals("completed",runs.cancel(request.getRequestId(),"session").status());
        repository.assertActive(next);repository.release(next);
    }
    @Test void reorderedInputObjectKeysAreTheSameRequest() {
        var request=request();request.setInputs(new LinkedHashMap<>(Map.of("semesterCode","2026-2027-1","filters",Map.of("a",1,"b",2))));
        runs.execute(request,this::answer);
        var filters=new LinkedHashMap<String,Object>();filters.put("b",2);filters.put("a",1);
        request.setInputs(Map.of("filters",filters,"semesterCode","2026-2027-1"));
        assertNotNull(runs.execute(request,()->{fail("Equivalent request reexecuted");return null;}));
    }
}
