package com.icss.backend.modules.schedule.dto;

import com.icss.backend.modules.system.dto.ScheduleRules;

import java.util.List;

public class ScheduleResultVO {
    private List<String> publicClassNames = List.of();
    public List<String> getPublicClassNames() { return publicClassNames; }
    public void setPublicClassNames(List<String> value) { publicClassNames = value; }

    @com.fasterxml.jackson.annotation.JsonProperty(access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
    public List<String> getSupportedConstraints() {
        return com.icss.backend.modules.schedule.solver.ScheduleSolveOptions.CONSTRAINT_NAMES;
    }

    private List<PlacementDTO> placements;

    private ScheduleRules rules;
    private String sourceTaskId;
    public ScheduleRules getRules() { return rules; }
    public void setRules(ScheduleRules value) { rules = value; }
    public String getSourceTaskId() { return sourceTaskId; }
    public void setSourceTaskId(String value) { sourceTaskId = value; }

    public List<PlacementDTO> getPlacements() {
        return placements;
    }

    public void setPlacements(List<PlacementDTO> placements) {
        this.placements = placements;
    }
}
