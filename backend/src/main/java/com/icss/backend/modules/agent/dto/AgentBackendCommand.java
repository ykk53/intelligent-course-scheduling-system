package com.icss.backend.modules.agent.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

/** A proposal can request business validation, never authorize execution. */
public record AgentBackendCommand(
        String kind,
        @JsonProperty("semester_code") String semesterCode,
        @JsonProperty("preview_request") String previewRequest
) { }
