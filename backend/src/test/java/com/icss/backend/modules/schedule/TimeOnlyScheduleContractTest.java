package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.AuthInterceptor;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.controller.ScheduleSolverController;
import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TimeOnlyScheduleContractTest {
    private final ScheduleSolverService service = mock(ScheduleSolverService.class);
    private MockMvc mvc;

    @BeforeEach void setup() {
        JwtTokenService tokens = mock(JwtTokenService.class);
        for (String role : new String[]{"ADMIN", "USER"}) {
            UserSession user = new UserSession(); user.setUserId(7L); user.setUsername("schedule-test");
            user.setRoles(Set.of(role)); when(tokens.parseToken(role)).thenReturn(user);
        }
        mvc = MockMvcBuilders.standaloneSetup(new ScheduleSolverController(service, mock(SemesterRepository.class),
                mock(com.icss.backend.modules.schedule.service.AlternativeSlotService.class)))
                .setControllerAdvice(new GlobalExceptionHandler()).addInterceptors(new AuthInterceptor(tokens)).build();
    }
    @AfterEach void cleanup() { AuthContext.clear(); }

    @Test void preview_lessonAndTimeOnly_shouldPassWithoutWriting() throws Exception {
        when(service.checkSwap(11L, 987L)).thenReturn(SwapCheckResult.ok());
        mvc.perform(post("/api/schedule/check-swap").header("Authorization", "Bearer ADMIN")
                .contentType(MediaType.APPLICATION_JSON).content("{\"lessonId\":11,\"targetTimeslotId\":987}"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.valid").value(true));
        verify(service).checkSwap(11L, 987L); verifyNoMoreInteractions(service);
    }
    @Test void update_timeOnly_shouldReturnNoRoomFields() throws Exception {
        LessonAssignmentVO result = new LessonAssignmentVO(); result.setLessonId(11L); result.setTimeslotId(987L);
        when(service.forceUpdateLesson(11L, 987L)).thenReturn(result);
        mvc.perform(put("/api/schedule/lessons/11").header("Authorization", "Bearer ADMIN")
                .contentType(MediaType.APPLICATION_JSON).content("{\"timeslotId\":987}"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.timeslotId").value(987))
                .andExpect(jsonPath("$.data.roomId").doesNotExist()).andExpect(jsonPath("$.data.roomName").doesNotExist());
        verify(service).forceUpdateLesson(11L, 987L);
    }
    @Test void update_missingTime_shouldStillReject() throws Exception {
        mvc.perform(put("/api/schedule/lessons/11").header("Authorization", "Bearer ADMIN")
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(4002));
        verifyNoInteractions(service);
    }
    @Test void update_ordinaryUser_shouldStillReject() throws Exception {
        mvc.perform(put("/api/schedule/lessons/11").header("Authorization", "Bearer USER")
                .contentType(MediaType.APPLICATION_JSON).content("{\"timeslotId\":987}"))
                .andExpect(jsonPath("$.code").value(4030));
        verifyNoInteractions(service);
    }
    @Test void update_withoutLogin_shouldStillReject() throws Exception {
        mvc.perform(put("/api/schedule/lessons/11").contentType(MediaType.APPLICATION_JSON)
                .content("{\"timeslotId\":987}"))
                .andExpect(jsonPath("$.code").value(4010));
        verifyNoInteractions(service);
    }
    @Test void oldJobSnapshot_withRoomFields_shouldRemainReadableWithoutReturningThem() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        LessonAssignmentVO lesson = mapper.readValue("{\"lessonId\":11,\"timeslotId\":987,\"roomId\":4,\"roomName\":\"旧教室\"}", LessonAssignmentVO.class);
        assertEquals(987L, lesson.getTimeslotId());
        assertFalse(mapper.writeValueAsString(lesson).contains("room"));
    }
    @Test void oldPendingRoomAction_shouldRequireNewPreviewWithoutCallingSolver() {
        var assistant = assistant();
        var action = java.util.Map.<String, Object>of("type", "lesson_change", "status", "awaiting_confirmation",
                "payload", java.util.Map.of("lessonId", 11L, "targetTimeslotId", 987L, "targetRoomId", 4L));
        assertThrows(com.icss.backend.common.exception.BusinessException.class, () -> assistant.confirm(action));
        verifyNoInteractions(service);
    }
    @Test void roomOnlyRequest_shouldNeverCreateTimeChangeAction() {
        var request = new com.icss.backend.modules.agent.dto.AgentChatRequest();
        request.setPrompt("把这节课换教室");
        var response = assistant().preview(request).orElseThrow();
        assertTrue(response.getAnswer().contains("暂不支持"));
        assertNull(response.getPendingAction());
        verifyNoInteractions(service);
    }
    private com.icss.backend.modules.agent.service.LessonChangeAssistantService assistant() {
        return new com.icss.backend.modules.agent.service.LessonChangeAssistantService(
                mock(SemesterRepository.class),
                mock(com.icss.backend.modules.schedule.repository.LessonRepository.class),
                mock(com.icss.backend.modules.schedule.repository.ClassGroupRepository.class),
                mock(com.icss.backend.modules.schedule.repository.TimeslotRepository.class), service,
                mock(com.icss.backend.modules.schedule.service.ScheduleRuleService.class),
                mock(com.icss.backend.modules.schedule.service.AlternativeSlotService.class),
                mock(com.icss.backend.modules.schedule.service.BatchLessonMoveService.class),
                mock(com.icss.backend.modules.schedule.service.DraftLessonMoveService.class),
                mock(com.icss.backend.modules.schedule.service.ScheduleChangeLogService.class),
                mock(com.icss.backend.modules.agent.service.EntityResolutionService.class));
    }
}
