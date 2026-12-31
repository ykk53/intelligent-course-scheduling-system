package com.icss.backend.modules.system;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.AuthInterceptor;
import com.icss.backend.common.security.JwtTokenService;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.system.controller.SystemSettingsController;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.system.service.SystemSettingsService;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SystemSettingsControllerTest {
    private final SystemSettingsService service = mock(SystemSettingsService.class);
    private MockMvc mvc;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach void setup() {
        JwtTokenService tokens = mock(JwtTokenService.class);
        when(tokens.parseToken("admin-test-token")).thenReturn(session("ADMIN"));
        when(tokens.parseToken("user-test-token")).thenReturn(session("USER"));
        mvc = MockMvcBuilders.standaloneSetup(new SystemSettingsController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).addInterceptors(new AuthInterceptor(tokens)).build();
    }
    @AfterEach void cleanup() { AuthContext.clear(); }
    private UserSession session(String role) {
        UserSession user = new UserSession(); user.setUserId(7L); user.setUsername("settings-test"); user.setRoles(Set.of(role)); return user;
    }
    @Test void getSettings_withoutToken_shouldRequireAuthentication() throws Exception {
        mvc.perform(get("/api/system/settings")).andExpect(jsonPath("$.code").value(4010));
        verifyNoInteractions(service);
    }
    @Test void getSettings_normalUser_shouldRead() throws Exception {
        when(service.getSettings()).thenReturn(ScheduleRules.defaults());
        mvc.perform(get("/api/system/settings").header("Authorization", "Bearer user-test-token"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.periodCounts.morning").value(4));
    }
    @Test void updateSettings_normalUser_shouldReject() throws Exception {
        mvc.perform(put("/api/system/settings").header("Authorization", "Bearer user-test-token")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(ScheduleRules.defaults())))
                .andExpect(jsonPath("$.code").value(4030));
        verifyNoInteractions(service);
    }
    @Test void updateSettings_admin_shouldUseValidatedPayload() throws Exception {
        when(service.updateSettings(any())).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(6, 6, 6), true, true, 2L));
        mvc.perform(put("/api/system/settings").header("Authorization", "Bearer admin-test-token")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(ScheduleRules.defaults())))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.version").value(2));
    }
    @Test void updateSettings_invalidCounts_shouldRejectBeforeService() throws Exception {
        mvc.perform(put("/api/system/settings").header("Authorization", "Bearer admin-test-token")
                .contentType(MediaType.APPLICATION_JSON).content("{\"periodCounts\":{\"morning\":7,\"afternoon\":4,\"evening\":4},\"allowCourseOverlap\":false,\"allowCrossPeriod\":false,\"version\":0}"))
                .andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(service);
    }
    @Test void updateSettings_missingFields_shouldReject() throws Exception {
        mvc.perform(put("/api/system/settings").header("Authorization", "Bearer admin-test-token")
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(service);
    }
    @Test void updateSettings_invalidTimeLimit_shouldRejectBeforeService() throws Exception {
        for (String value : new String[]{"0", "11", "-1", "2.5", "true", "\"5\"", "\"bad\""}) {
            String body = mapper.writeValueAsString(ScheduleRules.defaults()).replace("\"solveTimeLimitMinutes\":null", "\"solveTimeLimitMinutes\":" + value);
            mvc.perform(put("/api/system/settings").header("Authorization", "Bearer admin-test-token")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(jsonPath("$.code").value(4001));
        }
        verifyNoInteractions(service);
    }
    @Test void updateSettings_conflict_shouldReturnBusinessFailure() throws Exception {
        when(service.updateSettings(any())).thenThrow(new BusinessException(4002, "设置已被修改"));
        mvc.perform(put("/api/system/settings").header("Authorization", "Bearer admin-test-token")
                .contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(ScheduleRules.defaults())))
                .andExpect(jsonPath("$.code").value(4002));
    }
}
