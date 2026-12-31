package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentSchedulingCommandServiceTest {
    SemesterRepository semesters;ScheduleSolverService solver;AgentSchedulingCommandService service;UserSession user;
    @BeforeEach void setup() {
        semesters=mock(SemesterRepository.class);solver=mock(ScheduleSolverService.class);service=new AgentSchedulingCommandService(semesters,solver);
        user=new UserSession();user.setUserId(47L);user.setRoles(Set.of("ADMIN"));AuthContext.set(user);
        Semester semester=new Semester();semester.setId(10L);semester.setNeedsSchedule(1);semester.setCode("2025-2026-2");
        when(semesters.findByCode("2025-2026-2")).thenReturn(Optional.of(semester));when(solver.startSolve(10L,47L)).thenReturn("job-1");
    }
    @AfterEach void cleanup() {AuthContext.clear();}
    AgentChatRequest request(String text) {var r=new AgentChatRequest();r.setPrompt(text);r.setSessionId("session");return r;}
    @Test void startsUsingAuthenticatedHumanRatherThanServiceAccount() {var result=service.start(request("开始排课，学期2025-2026-2"));assertTrue(result.getAnswer().contains("job-1"));verify(solver).startSolve(10L,47L);}
    @Test void missingSemesterCreatesPendingTaskWithoutStarting() {var result=service.start(request("开始排课"));assertEquals("start_auto_scheduling",result.getStateUpdate().get("pending_intent"));verifyNoInteractions(solver);}
    @Test void selectedSemesterIsResolvedWithoutInventingOne() {var r=request("开始排课");r.setInputs(Map.of("semesterCode","2025-2026-2"));service.start(r);verify(solver).startSolve(10L,47L);}
    @Test void deniesNormalUser() {user.setRoles(Set.of("USER"));assertThrows(BusinessException.class,()->service.start(request("开始排课，学期2025-2026-2")));verifyNoInteractions(solver);}
    @Test void deniesMissingIdentity() {AuthContext.clear();assertThrows(BusinessException.class,()->service.start(request("开始排课")));verifyNoInteractions(solver);}
    @Test void missingAndUnknownSemesterCannotStart() {when(semesters.findByCode(any())).thenReturn(Optional.empty());assertThrows(BusinessException.class,()->service.start(request("开始排课，学期2025-2026-2")));verifyNoInteractions(solver);}
    @Test void discussionNegationAndExamplesAreNotCommands() {
        for(String text:List.of("不要开始排课","怎么开始排课","可以开始排课吗","能开始排课吗","等我确认后再开始排课","明天开始排课","开始排课需要什么","开始排课？","开始排课按钮在哪","例如“开始排课”","学期2025-2026-2")) {
            assertFalse(AgentTurnPolicy.explicitStart(text),text);assertThrows(BusinessException.class,()->service.start(request(text)),text);
        }verifyNoInteractions(solver);
    }
    @Test void acceptsExplicitPresentCommandsWithPolitenessAndSemester() {
        for(String text:List.of("开始排课","创建排课","创建排课任务","现在可以开始排课了","请为2025-2026-2学期开始排课","请开始自动排课，学期2025-2026-2","重新排课"))assertTrue(AgentTurnPolicy.explicitStart(text),text);
    }
}
