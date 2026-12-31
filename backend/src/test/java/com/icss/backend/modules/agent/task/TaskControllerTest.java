package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.GlobalExceptionHandler;
import com.icss.backend.common.security.*;
import org.junit.jupiter.api.*;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class TaskControllerTest {
    private final TaskService tasks=mock(TaskService.class);
    private final TaskController controller=new TaskController(tasks);
    private MockMvc mvc;
    private final UUID id=UUID.randomUUID();

    @BeforeEach void prepare() {
        var jwt=mock(JwtTokenService.class);
        var user=new UserSession();
        user.setUserId(77L);user.setUsername("test-reader");user.setRoles(Set.of("USER"));
        when(jwt.parseToken("reader")).thenReturn(user);
        mvc=MockMvcBuilders.standaloneSetup(controller)
                .addInterceptors(new AuthInterceptor(jwt))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }
    @AfterEach void close() {controller.close();AuthContext.clear();}
    @Test void anonymousCannotReadHistory() throws Exception {
        mvc.perform(get("/api/agent/tasks/{id}",id)).andExpect(jsonPath("$.code").value(4010));
        verifyNoInteractions(tasks);
    }
    @Test void readerCannotPublishEvenWithBodyRole() throws Exception {
        mvc.perform(post("/api/agent/tasks/{id}/approve",id)
                .header("Authorization","Bearer reader").contentType("application/json")
                .content("{\"roles\":[\"ADMIN\"]}")).andExpect(jsonPath("$.code").value(4030));
        verifyNoInteractions(tasks);
    }
    @Test void invalidCommandCannotReachRunner() throws Exception {
        mvc.perform(post("/api/agent/tasks/{id}/control",id)
                .header("Authorization","Bearer reader").contentType("application/json")
                .content("{\"action\":\"RESUME\"}")).andExpect(jsonPath("$.code").value(4001));
        verifyNoInteractions(tasks);
    }
    @Test void eventStreamResumesAtRequestedSequenceAndClearsThreadIdentity() throws Exception {
        when(tasks.events(id,8)).thenReturn(new TaskService.EventBatch(List.of(
                new TaskContracts.Event(9,3,"task.completed","checked",null)),true));
        var result=mvc.perform(get("/api/agent/tasks/{id}/events",id)
                .header("Authorization","Bearer reader").header("Last-Event-ID","8"))
                .andExpect(request().asyncStarted()).andReturn();
        Assertions.assertNull(AuthContext.get());
        result.getAsyncResult(5000L);
        Assertions.assertTrue(result.getResponse().getContentAsString().contains("id:9"));
        verify(tasks).checkpoints(id);
        verify(tasks).events(id,8);
    }
}
