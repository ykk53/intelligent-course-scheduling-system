package com.icss.backend.modules.schedule.dto;

import java.util.ArrayList;
import java.util.List;

public class SwapCheckResult {

    private boolean valid;
    private List<String> violations = new ArrayList<>();

    public boolean isValid() { return valid; }
    public void setValid(boolean valid) { this.valid = valid; }
    public List<String> getViolations() { return violations; }
    public void setViolations(List<String> violations) { this.violations = violations; }

    public static SwapCheckResult ok() {
        SwapCheckResult result = new SwapCheckResult();
        result.setValid(true);
        return result;
    }

    public static SwapCheckResult fail(List<String> violations) {
        SwapCheckResult result = new SwapCheckResult();
        result.setValid(false);
        result.setViolations(violations);
        return result;
    }
}
