package com.icss.backend.modules.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository.Pending;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import org.junit.jupiter.api.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentActionServiceTest {
    AgentPendingActionRepository repo;
    SemesterRepository semesters;
    LessonChangeAssistantService executor;
    AgentActionService service;
    Pending pending;
    AgentActionRequest request;
    UserSession user;
    @BeforeEach void setup() {
        repo=mock(AgentPendingActionRepository.class); semesters=mock(SemesterRepository.class);
        executor=mock(LessonChangeAssistantService.class);
        service=new AgentActionService(repo,semesters,executor,mock(SwapPartnerService.class),new ObjectMapper().findAndRegisterModules());
        user=new UserSession(); user.setUserId(1L); user.setRoles(Set.of("ADMIN")); AuthContext.set(user);
        Semester semester=new Semester(); semester.setId(10L); semester.setCode("2025-2026-2"); semester.setNeedsSchedule(1);
        when(semesters.findByIdForUpdate(10L)).thenReturn(Optional.of(semester));
        pending=new Pending("preview-id",1,"session",10,"{\"type\":\"lesson_change\",\"payload\":{\"lessonId\":99}}","hash","PENDING",LocalDateTime.now().plusMinutes(10),null);
        when(repo.find("preview-id",false)).thenAnswer(i -> Optional.of(pending));
        when(repo.find("preview-id",true)).thenAnswer(i -> Optional.of(pending));
        when(repo.snapshot(10)).thenReturn("hash");
        request=new AgentActionRequest(); request.setActionId("preview-id"); request.setSessionId("session"); request.setSemesterCode("2025-2026-2");
        AgentChatResponse response=new AgentChatResponse(); response.setAnswer("已执行"); when(executor.confirm(any())).thenReturn(response);
    }
    @AfterEach void cleanup() { AuthContext.clear(); }
    @Test void requiresAuthentication() { AuthContext.clear(); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void requiresExecutionRole() { user.setRoles(Set.of("USER")); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsOtherUser() { user.setUserId(2L); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsOtherSession() { request.setSessionId("other"); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsOtherSemester() { request.setSemesterCode("2025-2026-1"); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsLegacyPayloadWithoutPreview() { request.setActionId(null); request.setAction(Map.of("type","lesson_change","payload",Map.of("lessonId",99))); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void ignoresForgedClientPayloadAndExecutesStoredAction() { request.setAction(Map.of("payload",Map.of("lessonId",666))); service.confirm(request); verify(executor).confirm(argThat(a->((Map<?,?>)a.get("payload")).get("lessonId").equals(99))); verify(repo).finish(eq("preview-id"),eq("APPLIED"),any()); }
    @Test void rejectsExpiredPreview() { pending=new Pending(pending.id(),1,"session",10,pending.action(),"hash","PENDING",LocalDateTime.now().minusSeconds(1),null); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsChangedTimetable() { when(repo.snapshot(10)).thenReturn("changed"); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsChangesWhileSolverIsRunning() { when(repo.solving(10)).thenReturn(true); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void rejectsCancelledPreview() { pending=new Pending(pending.id(),1,"session",10,pending.action(),"hash","CANCELLED",pending.expires(),null); assertThrows(BusinessException.class,()->service.confirm(request)); verifyNoInteractions(executor); }
    @Test void repeatedConfirmationReturnsPersistedResultWithoutExecutingAgain() { pending=new Pending(pending.id(),1,"session",10,pending.action(),"hash","APPLIED",pending.expires(),"{\"answer\":\"原执行结果\"}"); assertEquals("原执行结果",service.confirm(request).getAnswer()); verifyNoInteractions(executor); }
    @Test void cancellationInvalidatesPreview() { service.cancel(request); verify(repo).finish(eq("preview-id"),eq("CANCELLED"),any()); verify(executor).clearSession("session"); }
    @Test void cannotCancelAppliedAction() { pending=new Pending(pending.id(),1,"session",10,pending.action(),"hash","APPLIED",pending.expires(),"{}"); assertThrows(BusinessException.class,()->service.cancel(request)); verify(repo,never()).finish(any(),any(),any()); }
    @Test void failureDoesNotRecordSuccess() { when(executor.confirm(any())).thenThrow(new BusinessException(4002,"conflict")); assertThrows(BusinessException.class,()->service.confirm(request)); verify(repo,never()).finish(any(),any(),any()); }
    private void runtime(String protocol,String actionBuild) {
        var properties=new com.icss.backend.modules.agent.config.AgentProperties();
        properties.getLangchain().setRuntimeProtocol(protocol);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"properties",properties);
        if(actionBuild!=null)pending=new Pending(pending.id(),pending.actor(),pending.session(),pending.semester(),
                "{\"type\":\"lesson_change\",\"runtimeBuild\":\""+actionBuild+"\",\"payload\":{\"lessonId\":99}}",
                pending.snapshot(),pending.status(),pending.expires(),pending.result());
    }
    @Test void v3RejectsUntaggedLegacyPendingPreview() {
        runtime("v3",null);assertThrows(BusinessException.class,()->service.confirm(request));verifyNoInteractions(executor);
        assertEquals("expired",service.inspect(request).status());
    }
    @Test void v3RejectsAnotherBuildsPendingPreview() {
        runtime("v3","old-build");assertThrows(BusinessException.class,()->service.confirm(request));verifyNoInteractions(executor);
    }
    @Test void v2RejectsPendingV3PreviewAfterProtocolSwitch() {
        runtime("v2",new com.icss.backend.modules.agent.config.AgentProperties().getLangchain().getRuntimeBuild());
        assertThrows(BusinessException.class,()->service.confirm(request));verifyNoInteractions(executor);
        assertEquals("expired",service.inspect(request).status());
    }
    @Test void v3AcceptsCurrentBuildsPendingPreview() {
        runtime("v3",new com.icss.backend.modules.agent.config.AgentProperties().getLangchain().getRuntimeBuild());
        service.confirm(request);verify(executor).confirm(any());
    }
    @Test void v2RetainsLegacyUntaggedPreviewBehavior() {
        runtime("v2",null);service.confirm(request);verify(executor).confirm(any());
    }
    @Test void protocolSwitchRetainsAlreadyAppliedResultWithoutExecution() {
        runtime("v2","old-v3-build");
        pending=new Pending(pending.id(),pending.actor(),pending.session(),pending.semester(),pending.action(),pending.snapshot(),
                "APPLIED",pending.expires(),"{\"answer\":\"原执行结果\"}");
        assertEquals("原执行结果",service.confirm(request).getAnswer());verifyNoInteractions(executor);
    }
    @Test void distinguishesRoomChangesFromDisclaimers() { assertTrue(AgentTurnPolicy.roomChange("帮我换教室")); assertFalse(AgentTurnPolicy.roomChange("不用换教室，只查询课表")); assertFalse(AgentTurnPolicy.roomChange("查课表，教室不用管")); }
    @Test void cancellationPreservesIndependentQuery() { assertEquals("查一下软工241的课表",AgentTurnPolicy.effectivePrompt("先不要开始排课，查一下软工241的课表")); }
    @Test void correctionPreservesNewTarget() { assertEquals("改到周二",AgentTurnPolicy.effectivePrompt("不要改到周一，改到周二")); }
}
