package com.icss.backend.modules.agent.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;
import java.util.Map;

public record RuntimeToolResult(String status, @JsonProperty("source_ref") String sourceRef,
        @JsonProperty("evidence_refs") List<String> evidenceRefs, Map<String,Object> scope,
        @JsonProperty("source_version") String sourceVersion, Map<String,Object> facts,
        @JsonProperty("missing_fields") List<String> missingFields, List<Map<String,Object>> candidates,
        boolean truncated, @JsonProperty("next_cursor") Integer nextCursor, Map<String,Object> error) {
    public static RuntimeToolResult failure(String status, String code) {
        return new RuntimeToolResult(status, null, List.of(), Map.of(), null, Map.of(), List.of(), List.of(), false, null, Map.of("code", code));
    }
}
