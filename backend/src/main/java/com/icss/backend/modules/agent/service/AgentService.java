package com.icss.backend.modules.agent.service;

import com.icss.backend.modules.agent.dto.AgentActionRequest;
import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.dto.AgentConversationResetRequest;
import com.icss.backend.modules.agent.dto.AgentConversationResetResponse;
import com.icss.backend.modules.agent.dto.AgentProviderInfoVO;

public interface AgentService {

    AgentChatResponse chat(AgentChatRequest request);

    AgentChatResponse confirmAction(AgentActionRequest request);

    AgentChatResponse cancelAction(AgentActionRequest request);

    AgentConversationResetResponse resetConversation(AgentConversationResetRequest request);

    AgentProviderInfoVO providerInfo();
}
