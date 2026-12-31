package com.icss.backend.modules.schedule.dto;

public class ScheduleDraftSaveRequest extends ScheduleSaveRequest {
    private Long expectedDraftId;
    public Long getExpectedDraftId() { return expectedDraftId; }
    public void setExpectedDraftId(Long value) { expectedDraftId = value; }
    private String name;
    private Long expectedVersion;
    public String getName() { return name; }
    public void setName(String value) { name = value; }
    public Long getExpectedVersion() { return expectedVersion; }
    public void setExpectedVersion(Long value) { expectedVersion = value; }
}
