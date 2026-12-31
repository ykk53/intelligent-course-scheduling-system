package com.icss.backend.modules.agent.provider;

import com.icss.backend.modules.agent.dto.AgentChatResponse;

public interface AgentProviderClient {

    String provider();

    AgentChatResponse chat(AgentRuntimeRequest request);
}

