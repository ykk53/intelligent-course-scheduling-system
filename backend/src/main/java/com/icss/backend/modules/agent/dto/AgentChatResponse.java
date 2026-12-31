package com.icss.backend.modules.agent.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.util.Map;

public class AgentChatResponse {
    private Map<String,Object> choice;
    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public Map<String,Object> getChoice() { return choice; }
    public void setChoice(Map<String,Object> value) { choice = value; }
    private String runtimeStatus;
    private java.util.List<Map<String,Object>> evidence;
    private java.util.List<String> warnings;
    public String getRuntimeStatus() { return runtimeStatus; }
    public void setRuntimeStatus(String value) { runtimeStatus = value; }
    public java.util.List<Map<String,Object>> getEvidence() { return evidence; }
    public void setEvidence(java.util.List<Map<String,Object>> value) { evidence = value; }
    public java.util.List<String> getWarnings() { return warnings; }
    public void setWarnings(java.util.List<String> value) { warnings = value; }
    private String traceId;
    private Map<String,Object> runtimeTrace;
    private Map<String,Object> workflow;
    private Map<String,Object> verification;
    public String getTraceId(){return traceId;}
    public void setTraceId(String value){traceId=value;}
    @JsonIgnore public Map<String,Object> getRuntimeTrace(){return runtimeTrace;}
    public void setRuntimeTrace(Map<String,Object> value){runtimeTrace=value;}
    @JsonIgnore public Map<String,Object> getWorkflow(){return workflow;}
    public void setWorkflow(Map<String,Object> value){workflow=value;}
    public Map<String,Object> getVerification(){return verification;}
    public void setVerification(Map<String,Object> value){verification=value;}

    private String provider;
    private String model;
    private String sessionId;
    private String providerConversationId;
    private String answer;
    private String answerHtml;
    private String answerDetails;
    private String answerDetailsHtml;
    public String getAnswerDetails(){return answerDetails;}
    public void setAnswerDetails(String value){answerDetails=value;}
    public String getAnswerDetailsHtml(){return answerDetailsHtml;}
    public void setAnswerDetailsHtml(String value){answerDetailsHtml=value;}
    private Long createdAt;
    private Map<String, Object> pendingAction;
    private Map<String, Object> stateUpdate;
    private AgentBackendCommand backendCommand;
    private Map<String, Object> routing;
    private String nextAction;
    private java.util.List<String> missingSlots;

    @JsonIgnore
    public AgentBackendCommand getBackendCommand() { return backendCommand; }
    public void setBackendCommand(AgentBackendCommand value) { backendCommand = value; }
    public Map<String,Object> getRouting() { return routing; }
    public void setRouting(Map<String,Object> value) { routing = value; }
    public String getNextAction() { return nextAction; }
    public void setNextAction(String value) { nextAction = value; }
    public java.util.List<String> getMissingSlots() { return missingSlots; }
    public void setMissingSlots(java.util.List<String> value) { missingSlots = value; }

    public String getProvider() {
        return provider;
    }

    public void setProvider(String provider) {
        this.provider = provider;
    }

    public String getModel() {
        return model;
    }

    public void setModel(String model) {
        this.model = model;
    }

    public String getSessionId() {
        return sessionId;
    }

    public void setSessionId(String sessionId) {
        this.sessionId = sessionId;
    }

    @JsonIgnore
    public String getProviderConversationId() {
        return providerConversationId;
    }

    public void setProviderConversationId(String providerConversationId) {
        this.providerConversationId = providerConversationId;
    }

    public String getAnswer() {
        return answer;
    }

    public void setAnswer(String answer) {
        this.answer = answer;
    }

    public String getAnswerHtml() {
        return answerHtml;
    }

    public void setAnswerHtml(String answerHtml) {
        this.answerHtml = answerHtml;
    }

    public Long getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt) {
        this.createdAt = createdAt;
    }

    public Map<String, Object> getPendingAction() {
        return pendingAction;
    }

    public void setPendingAction(Map<String, Object> pendingAction) {
        this.pendingAction = pendingAction;
    }

    public Map<String, Object> getStateUpdate() {
        return stateUpdate;
    }

    public void setStateUpdate(Map<String, Object> stateUpdate) {
        this.stateUpdate = stateUpdate;
    }
}
