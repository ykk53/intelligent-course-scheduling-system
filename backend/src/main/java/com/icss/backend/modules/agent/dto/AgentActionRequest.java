package com.icss.backend.modules.agent.dto;

import jakarta.validation.constraints.Size;

import java.util.Map;

public class AgentActionRequest {

    private Long optimizationRevision;
    @Size(max=64) private String candidateHash;
    @jakarta.validation.Valid private com.icss.backend.modules.schedule.dto.ScheduleSaveRequest workbench;
    public Long getOptimizationRevision(){return optimizationRevision;}
    public void setOptimizationRevision(Long value){optimizationRevision=value;}
    public String getCandidateHash(){return candidateHash;}
    public void setCandidateHash(String value){candidateHash=value;}
    public com.icss.backend.modules.schedule.dto.ScheduleSaveRequest getWorkbench(){return workbench;}
    public void setWorkbench(com.icss.backend.modules.schedule.dto.ScheduleSaveRequest value){workbench=value;}

    private Map<String, Object> action;
    @Size(max = 36)
    private String actionId;
    @Size(max = 64)
    private String sessionId;
    @Size(max = 20)
    private String semesterCode;

    public String getActionId() { return actionId; }
    public void setActionId(String value) { actionId = value; }
    public String getSessionId() { return sessionId; }
    public void setSessionId(String value) { sessionId = value; }
    public String getSemesterCode() { return semesterCode; }
    public void setSemesterCode(String value) { semesterCode = value; }

    public Map<String, Object> getAction() {
        return action;
    }

    public void setAction(Map<String, Object> action) {
        this.action = action;
    }
}
