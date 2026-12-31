package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.schedule.controller.TheoryLabBindingController;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.service.TheoryLabBindingService;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TheoryLabBindingControllerTest {
    TheoryLabBindingService service=mock(TheoryLabBindingService.class);MockMvc mvc;
    @BeforeEach void setup() {
        var tokens=mock(JwtTokenService.class);
        for(String role:List.of("ADMIN","USER")) {
            var session=new UserSession();session.setUserId(1L);session.setUsername("binding-test");session.setRoles(Set.of(role));when(tokens.parseToken(role)).thenReturn(session);
        }
        mvc=MockMvcBuilders.standaloneSetup(new TheoryLabBindingController(service)).setControllerAdvice(new GlobalExceptionHandler())
                .addInterceptors(new AuthInterceptor(tokens)).build();
        when(service.getSettings("test")).thenReturn(new TheoryLabBindingSettings(List.of(),"v1"));
    }
    @AfterEach void clear() { AuthContext.clear(); }
    @Test void authenticationAndRoleAreEnforced() throws Exception {
        mvc.perform(get("/api/schedules/theory-lab-bindings?semester=test")).andExpect(jsonPath("$.code").value(4010));
        mvc.perform(get("/api/schedules/theory-lab-bindings?semester=test").header("Authorization","Bearer USER")).andExpect(jsonPath("$.code").value(0));
        mvc.perform(put("/api/schedules/theory-lab-bindings?semester=test").header("Authorization","Bearer USER")
                .contentType(MediaType.APPLICATION_JSON).content("{\"theoryCourseIds\":[],\"version\":\"v1\"}")).andExpect(jsonPath("$.code").value(4030));
        verify(service,never()).updateSettings(anyString(),any());
    }
    @Test void malformedPayloadIsRejectedBeforeService() throws Exception {
        for(String json:List.of("{}","{\"theoryCourseIds\":[null],\"version\":\"v1\"}","{\"theoryCourseIds\":[-1],\"version\":\"v1\"}")) {
            mvc.perform(put("/api/schedules/theory-lab-bindings?semester=test").header("Authorization","Bearer ADMIN")
                    .contentType(MediaType.APPLICATION_JSON).content(json)).andExpect(jsonPath("$.code").value(4001));
        }
        verify(service,never()).updateSettings(anyString(),any());
    }
    @Test void adminCanSaveSelection() throws Exception {
        when(service.updateSettings(eq("test"),any())).thenReturn(new TheoryLabBindingSettings(List.of(),"v2"));
        mvc.perform(put("/api/schedules/theory-lab-bindings?semester=test").header("Authorization","Bearer ADMIN")
                .contentType(MediaType.APPLICATION_JSON).content("{\"theoryCourseIds\":[],\"version\":\"v1\"}"))
                .andExpect(jsonPath("$.code").value(0)).andExpect(jsonPath("$.data.version").value("v2"));
    }
}
