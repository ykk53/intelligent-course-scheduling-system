package com.icss.backend.modules.schedule.dto;

import java.util.List;

public class PlanScheduleVO {

    private Long planId;
    private String planName;
    private Integer versionNo;
    private String status;
    private Integer itemCount;
    private List<PlanPlacementDTO> placements;
    private String message;
    private com.icss.backend.modules.system.dto.ScheduleRules rules;
    public com.icss.backend.modules.system.dto.ScheduleRules getRules(){return rules;}
    public void setRules(com.icss.backend.modules.system.dto.ScheduleRules value){rules=value;}

    public Long getPlanId() {
        return planId;
    }

    public void setPlanId(Long planId) {
        this.planId = planId;
    }

    public String getPlanName() {
        return planName;
    }

    public void setPlanName(String planName) {
        this.planName = planName;
    }

    public Integer getVersionNo() {
        return versionNo;
    }

    public void setVersionNo(Integer versionNo) {
        this.versionNo = versionNo;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Integer getItemCount() {
        return itemCount;
    }

    public void setItemCount(Integer itemCount) {
        this.itemCount = itemCount;
    }

    public List<PlanPlacementDTO> getPlacements() {
        return placements;
    }

    public void setPlacements(List<PlanPlacementDTO> placements) {
        this.placements = placements;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
