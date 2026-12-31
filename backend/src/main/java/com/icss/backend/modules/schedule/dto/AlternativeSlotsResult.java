package com.icss.backend.modules.schedule.dto;

import java.util.ArrayList;
import java.util.List;

public class AlternativeSlotsResult {

    private boolean targetValid;
    private List<String> violations = new ArrayList<>();
    private List<AlternativeSlotDTO> alternatives = new ArrayList<>();
    private String message;

    public boolean isTargetValid() {
        return targetValid;
    }

    public void setTargetValid(boolean targetValid) {
        this.targetValid = targetValid;
    }

    public List<String> getViolations() {
        return violations;
    }

    public void setViolations(List<String> violations) {
        this.violations = violations;
    }

    public List<AlternativeSlotDTO> getAlternatives() {
        return alternatives;
    }

    public void setAlternatives(List<AlternativeSlotDTO> alternatives) {
        this.alternatives = alternatives;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
