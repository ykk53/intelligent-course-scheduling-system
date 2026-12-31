package com.icss.backend.modules.schedule.dto;

import java.util.ArrayList;
import java.util.List;

public class DraftMovePlanVO {

    private int slot;
    private Long draftId;
    private String draftName;
    private long draftVersion;
    private List<DraftMoveVO> moves = new ArrayList<>();
    private List<String> failures = new ArrayList<>();
    private List<String> warnings = new ArrayList<>();
    private String message;

    public int getSlot() {
        return slot;
    }

    public void setSlot(int slot) {
        this.slot = slot;
    }

    public String getDraftName() {
        return draftName;
    }

    public void setDraftName(String draftName) {
        this.draftName = draftName;
    }

    public Long getDraftId() {
        return draftId;
    }

    public void setDraftId(Long draftId) {
        this.draftId = draftId;
    }

    public long getDraftVersion() {
        return draftVersion;
    }

    public void setDraftVersion(long draftVersion) {
        this.draftVersion = draftVersion;
    }

    public List<DraftMoveVO> getMoves() {
        return moves;
    }

    public void setMoves(List<DraftMoveVO> moves) {
        this.moves = moves;
    }

    public List<String> getFailures() {
        return failures;
    }

    public void setFailures(List<String> failures) {
        this.failures = failures;
    }

    public List<String> getWarnings() {
        return warnings;
    }

    public void setWarnings(List<String> warnings) {
        this.warnings = warnings;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }
}
