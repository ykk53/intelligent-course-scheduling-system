package com.icss.backend.modules.agent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.service.AgentTraceService;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AgentTracePrivacyTest {
    @AfterEach void clear(){AuthContext.clear();}
    @Test void diagnosticParametersDoNotPersistBearerKeysOrJwtValues() {
        String jwt="eyJhbGciOiJIUzI1NiJ9.eyJ1aWQiOjF9.testSignature";
        var jdbc=mock(JdbcTemplate.class);var saved=new AtomicReference<String>();
        when(jdbc.update(anyString(),any(Object[].class))).thenAnswer(call->{saved.set(call.<String>getArgument(8));return 1;});
        var actor=new UserSession();actor.setUserId(1L);AuthContext.set(actor);
        var trace=new AgentTraceService(jdbc,new ObjectMapper());
        trace.run("chat","s","2038-2039-1",()->{
            var response=new AgentChatResponse();response.setStateUpdate(Map.of("task",Map.of("phase","completed","slots",Map.of("teacher_name","Bearer private-bearer","class_name","api_key=private-api-key","course_name",jwt))));return response;
        });
        assertNotNull(saved.get());assertFalse(saved.get().contains(jwt));assertFalse(saved.get().contains("private-bearer"));assertFalse(saved.get().contains("private-api-key"));assertTrue(saved.get().contains("[redacted]"));
    }
}
