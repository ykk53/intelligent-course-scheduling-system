package com.icss.backend.modules.agent.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.modules.agent.dto.AgentActionRequest;
import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.dto.AgentConversationResetRequest;
import com.icss.backend.modules.agent.dto.AgentConversationResetResponse;
import com.icss.backend.modules.agent.dto.AgentProviderInfoVO;
import com.icss.backend.modules.agent.dto.EntityResolutionVO;
import com.icss.backend.modules.agent.service.AgentService;
import com.icss.backend.modules.agent.service.AgentActionService;
import com.icss.backend.modules.agent.service.EntityResolutionService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private final AgentService agentService;
    private final EntityResolutionService entityResolutionService;
    private final AgentActionService actionService;
    private final com.icss.backend.modules.agent.service.AgentTraceService traces;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.agent.config.AgentProperties properties;

    public AgentController(AgentService agentService, EntityResolutionService entityResolutionService, AgentActionService actionService,com.icss.backend.modules.agent.service.AgentTraceService traces) {
        this.agentService = agentService;
        this.entityResolutionService = entityResolutionService;
        this.actionService = actionService;
        this.traces=traces;
    }

    @GetMapping("/traces/{traceId}")
    public ApiResponse<com.icss.backend.modules.agent.dto.AgentTraceVO> trace(@org.springframework.web.bind.annotation.PathVariable String traceId) {
        return ApiResponse.success(traces.find(traceId));
    }

    @PostMapping("/actions/preview")
    public ApiResponse<AgentChatResponse> previewAction(@RequestBody @Valid AgentChatRequest request) {
        if(properties!=null && "v3".equals(properties.getLangchain().getRuntimeProtocol()))
            throw new com.icss.backend.common.exception.BusinessException(4030,"新版助手请使用聊天中的结构化候选预览");
        return ApiResponse.success(traces.run("preview",request.getSessionId(),AgentActionService.semesterCode(request),()->actionService.previewOnly(request)));
    }

    @GetMapping("/providers")
    public ApiResponse<AgentProviderInfoVO> providers() {
        return ApiResponse.success(agentService.providerInfo());
    }

    @GetMapping("/entities/resolve")
    public ApiResponse<EntityResolutionVO> resolveEntity(
            @RequestParam("type") String type,
            @RequestParam("name") String name,
            @RequestParam(value = "semester", required = false) String semesterCode
    ) {
        return ApiResponse.success(entityResolutionService.resolve(type, name, semesterCode));
    }

    @PostMapping("/chat")
    public ApiResponse<AgentChatResponse> chat(@RequestBody @Valid AgentChatRequest request) {
        return ApiResponse.success(agentService.chat(request));
    }

    @PostMapping("/actions/confirm")
    public ApiResponse<AgentChatResponse> confirmAction(@RequestBody @Valid AgentActionRequest request) {
        return ApiResponse.success(agentService.confirmAction(request));
    }

    @GetMapping("/actions/{actionId}")
    public ApiResponse<AgentActionService.ActionState> actionState(@org.springframework.web.bind.annotation.PathVariable String actionId,
            @RequestParam("sessionId") String sessionId,@RequestParam("semesterCode") String semesterCode,jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control","private, no-store");
        var request=new AgentActionRequest();request.setActionId(actionId);request.setSessionId(sessionId);request.setSemesterCode(semesterCode);
        return ApiResponse.success(actionService.inspect(request));
    }

    @PostMapping("/actions/cancel")
    public ApiResponse<AgentChatResponse> cancelAction(@RequestBody @Valid AgentActionRequest request) {
        return ApiResponse.success(agentService.cancelAction(request));
    }

    @PostMapping("/conversation/reset")
    public ApiResponse<AgentConversationResetResponse> resetConversation(
            @RequestBody(required = false) @Valid AgentConversationResetRequest request
    ) {
        return ApiResponse.success(agentService.resetConversation(request));
    }
}
