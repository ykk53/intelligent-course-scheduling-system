package com.icss.backend.modules.agent.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.agent.service.AgentRunRegistry;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/agent/requests")
public class AgentRequestController {
    private final AgentRunRegistry runs;
    public AgentRequestController(AgentRunRegistry runs){this.runs=runs;}
    public record CancelRequest(@NotBlank @Size(max=64) String sessionId) { }
    @GetMapping("/{requestId}")
    public ApiResponse<AgentRunRegistry.Status> status(@PathVariable String requestId,@RequestParam String sessionId,jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return ApiResponse.success(runs.status(requestId,sessionId));
    }
    @PostMapping("/{requestId}/cancel")
    @RequireRole({"ADMIN","USER"})
    public ApiResponse<AgentRunRegistry.Status> cancel(@PathVariable String requestId,@RequestBody @Valid CancelRequest request,jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        return ApiResponse.success(runs.cancel(requestId,request.sessionId()));
    }
}
