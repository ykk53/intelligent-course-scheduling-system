package com.icss.backend.modules.agent.dto;

import jakarta.validation.constraints.Size;

public class AgentConversationResetRequest {

    @Size(max = 128)
    private String sessionId;

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }
}
