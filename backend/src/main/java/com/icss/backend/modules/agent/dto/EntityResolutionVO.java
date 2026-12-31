package com.icss.backend.modules.agent.dto;

import java.util.ArrayList;
import java.util.List;

public class EntityResolutionVO {

    private String status;
    private String type;
    private String query;
    private String canonicalName;
    private List<EntityCandidateVO> candidates = new ArrayList<>();
    private String note;

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getType() {
        return type;
    }

    public void setType(String type) {
        this.type = type;
    }

    public String getQuery() {
        return query;
    }

    public void setQuery(String query) {
        this.query = query;
    }

    public String getCanonicalName() {
        return canonicalName;
    }

    public void setCanonicalName(String canonicalName) {
        this.canonicalName = canonicalName;
    }

    public List<EntityCandidateVO> getCandidates() {
        return candidates;
    }

    public void setCandidates(List<EntityCandidateVO> candidates) {
        this.candidates = candidates;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }
}
