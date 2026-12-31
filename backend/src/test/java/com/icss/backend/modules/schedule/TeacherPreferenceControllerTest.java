package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.schedule.controller.TeacherPreferenceController;
import com.icss.backend.modules.schedule.dto.TeacherPreferenceSettings;
import com.icss.backend.modules.schedule.service.TeacherPreferenceService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TeacherPreferenceControllerTest {
    final TeacherPreferenceService service = mock(TeacherPreferenceService.class);
    MockMvc mvc;
    @BeforeEach void setup() {
        var tokens = mock(JwtTokenService.class);
        for (String role : List.of("ADMIN", "USER")) {
            var session = new UserSession(); session.setUserId(1L); session.setUsername("preference-test"); session.setRoles(Set.of(role));
            when(tokens.parseToken(role)).thenReturn(session);
        }
        mvc = MockMvcBuilders.standaloneSetup(new TeacherPreferenceController(service))
                .setControllerAdvice(new GlobalExceptionHandler()).addInterceptors(new AuthInterceptor(tokens)).build();
        var snapshot = new TeacherPreferenceSettings("term", new TeacherPreferenceSettings.TeacherOption(11L, "教师甲"),
                List.of(), ScheduleRules.defaults(), "version", true, 0);
        when(service.listTeachers("term")).thenReturn(List.of(snapshot.teacher()));
        when(service.getSettings("term", 11L)).thenReturn(snapshot);
        when(service.saveSettings(any())).thenReturn(snapshot);
    }
    @AfterEach void clear() { AuthContext.clear(); }
    @Test void authenticatedReadAndAdminOnlyWrite() throws Exception {
        mvc.perform(get("/api/teachers?semester=term")).andExpect(jsonPath("$.code").value(4010));
        mvc.perform(get("/api/teachers?semester=term").header("Authorization", "Bearer USER"))
                .andExpect(jsonPath("$.data[0].id").value(11));
        mvc.perform(get("/api/teachers/preference?semester=term&teacherId=11").header("Authorization", "Bearer USER"))
                .andExpect(jsonPath("$.data.teacher.id").value(11));
        mvc.perform(post("/api/teachers/preference").header("Authorization", "Bearer USER").contentType(MediaType.APPLICATION_JSON)
                .content("{\"semester\":\"term\",\"teacherId\":11,\"version\":\"v\",\"slots\":[]}"))
                .andExpect(jsonPath("$.code").value(4030));
        verify(service, never()).saveSettings(any());
    }
    @Test void malformedAndOldPayloadsCannotBecomeSuccess() throws Exception {
        for (String body : List.of("{}", "{\"teacher\":\"教师甲\",\"grids\":{}}",
                "{\"semester\":\"term\",\"teacherId\":-1,\"version\":\"v\",\"slots\":[]}",
                "{\"semester\":\"term\",\"teacherId\":11,\"version\":\"v\",\"slots\":[null]}",
                "{\"semester\":\"term\",\"teacherId\":11,\"version\":\"v\",\"slots\":[{\"dayOfWeek\":1,\"period\":1,\"preference\":2}]}")) {
            mvc.perform(post("/api/teachers/preference").header("Authorization", "Bearer ADMIN")
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(jsonPath("$.code").value(4001));
        }
        verify(service, never()).saveSettings(any());
    }
    @Test void adminCanPersistAndReadExplicitScope() throws Exception {
        mvc.perform(post("/api/teachers/preference").header("Authorization", "Bearer ADMIN").contentType(MediaType.APPLICATION_JSON)
                .content("{\"semester\":\"term\",\"teacherId\":11,\"version\":\"v\",\"slots\":[{\"dayOfWeek\":1,\"period\":1,\"preference\":-1}]}"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.semester").value("term"));
        verify(service).saveSettings(argThat(r -> r.teacherId() == 11L && r.slots().get(0).preference() == -1));
    }
}
