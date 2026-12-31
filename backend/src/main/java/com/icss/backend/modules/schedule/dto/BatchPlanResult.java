package com.icss.backend.modules.schedule.dto;

import java.util.ArrayList;
import java.util.List;

public class BatchPlanResult {

    private List<BatchMovePlanDTO> moves = new ArrayList<>();
    private List<String> failures = new ArrayList<>();
    private Integer matchedCount = 0;
    private String message;

    public List<BatchMovePlanDTO> getMoves() {
        return moves;
    }

    public void setMoves(List<BatchMovePlanDTO> moves) {
        this.moves = moves;
    }

    public List<String> getFailures() {
        return failures;
    }

    public void setFailures(List<String> failures) {
        this.failures = failures;
    }

    public Integer getMatchedCount() {
        return matchedCount;
    }

    public void setMatchedCount(Integer matchedCount) {
        this.matchedCount = matchedCount;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
