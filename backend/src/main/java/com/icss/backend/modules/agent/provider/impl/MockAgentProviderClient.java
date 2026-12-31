package com.icss.backend.modules.agent.provider.impl;

import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.provider.AgentProviderClient;
import com.icss.backend.modules.agent.provider.AgentRuntimeRequest;
import org.springframework.stereotype.Component;

import java.time.Instant;

@Component
public class MockAgentProviderClient implements AgentProviderClient {

    @Override
    public String provider() {
        return "mock";
    }

    @Override
    public AgentChatResponse chat(AgentRuntimeRequest request) {
        AgentChatResponse response = new AgentChatResponse();
        response.setProvider(provider());
        response.setModel("mock-model");
        response.setSessionId(request.getSessionId());
        response.setCreatedAt(Instant.now().toEpochMilli());
        response.setAnswer("Mock response: " + request.getPrompt());
        return response;
    }
}

