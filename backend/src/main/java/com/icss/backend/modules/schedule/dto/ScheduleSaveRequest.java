package com.icss.backend.modules.schedule.dto;

import java.util.List;

public class ScheduleSaveRequest {
    private List<Long> participatingCourseIds;
    private List<Long> confirmedParticipationCourseIds;
    private String exclusionsVersion;
    public List<Long> getParticipatingCourseIds() { return participatingCourseIds; }
    public void setParticipatingCourseIds(List<Long> value) { participatingCourseIds = value; }
    public List<Long> getConfirmedParticipationCourseIds() { return confirmedParticipationCourseIds; }
    public void setConfirmedParticipationCourseIds(List<Long> value) { confirmedParticipationCourseIds = value; }
    public String getExclusionsVersion() { return exclusionsVersion; }
    public void setExclusionsVersion(String value) { exclusionsVersion = value; }

    private Long sourceDraftId;
    public Long getSourceDraftId() { return sourceDraftId; }
    public void setSourceDraftId(Long value) { sourceDraftId = value; }

    private Integer sourceDraftSlot;
    private Long sourceDraftVersion;
    public Integer getSourceDraftSlot() { return sourceDraftSlot; }
    public void setSourceDraftSlot(Integer value) { sourceDraftSlot = value; }
    public Long getSourceDraftVersion() { return sourceDraftVersion; }
    public void setSourceDraftVersion(Long value) { sourceDraftVersion = value; }

    private String semester;
    private List<PlacementDTO> placements;

    private Long rulesVersion;
    public Long getRulesVersion() { return rulesVersion; }
    public void setRulesVersion(Long value) { rulesVersion = value; }
    private String sourceTaskId;
    public String getSourceTaskId() { return sourceTaskId; }
    public void setSourceTaskId(String value) { sourceTaskId = value; }

    public String getSemester() {
        return semester;
    }

    public void setSemester(String semester) {
        this.semester = semester;
    }

    public List<PlacementDTO> getPlacements() {
        return placements;
    }

    public void setPlacements(List<PlacementDTO> placements) {
        this.placements = placements;
    }
}
