package com.icss.backend.modules.agent.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.AgentActionRequest;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.dto.AgentConversationResetRequest;
import com.icss.backend.modules.agent.dto.AgentConversationResetResponse;
import com.icss.backend.modules.agent.dto.AgentProviderInfoVO;
import com.icss.backend.modules.agent.provider.AgentProviderClient;
import com.icss.backend.modules.agent.provider.AgentRuntimeRequest;
import com.icss.backend.modules.agent.service.AgentConversationMemoryService;
import com.icss.backend.modules.agent.service.AgentService;
import com.icss.backend.modules.agent.service.LessonChangeAssistantService;
import com.icss.backend.modules.agent.service.SwapPartnerService;
import com.icss.backend.modules.agent.service.AgentActionService;
import com.icss.backend.modules.agent.service.AgentTurnPolicy;
import com.icss.backend.modules.agent.service.AgentSchedulingCommandService;
import com.icss.backend.modules.agent.service.AgentCommandDispatcher;
import com.icss.backend.modules.agent.service.AgentTraceService;
import com.vladsch.flexmark.html.HtmlRenderer;
import com.vladsch.flexmark.parser.Parser;
import com.vladsch.flexmark.util.data.MutableDataSet;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class AgentServiceImpl implements AgentService {

    private static final Pattern SEMESTER_CODE_PATTERN = Pattern.compile("20\\d{2}-20\\d{2}-[12]");

    private final AgentProperties agentProperties;
    private final Map<String, AgentProviderClient> providerClientMap;
    private final Parser markdownParser;
    private final HtmlRenderer markdownRenderer;
    private final LessonChangeAssistantService lessonChangeAssistantService;
    private final SwapPartnerService swapPartnerService;
    private final AgentConversationMemoryService conversationMemoryService;
    private final AgentActionService actionService;
    private final AgentSchedulingCommandService schedulingCommands;
    private final AgentCommandDispatcher commandDispatcher;
    private final AgentTraceService traces;
    private final com.icss.backend.modules.agent.service.AgentReadOnlyRuntimeService readOnlyRuntime;

    public AgentServiceImpl(
            AgentProperties agentProperties,
            List<AgentProviderClient> providerClients,
            LessonChangeAssistantService lessonChangeAssistantService,
            SwapPartnerService swapPartnerService,
            AgentConversationMemoryService conversationMemoryService,
            AgentActionService actionService,
            AgentSchedulingCommandService schedulingCommands,
            AgentCommandDispatcher commandDispatcher,
            AgentTraceService traces,
            com.icss.backend.modules.agent.service.AgentReadOnlyRuntimeService readOnlyRuntime
    ) {
        this.agentProperties = agentProperties;
        this.providerClientMap = providerClients.stream()
                .collect(Collectors.toMap(AgentProviderClient::provider, client -> client));
        this.lessonChangeAssistantService = lessonChangeAssistantService;
        this.swapPartnerService = swapPartnerService;
        this.conversationMemoryService = conversationMemoryService;
        this.actionService = actionService;
        this.schedulingCommands = schedulingCommands;
        this.commandDispatcher = commandDispatcher;
        this.traces = traces;
        this.readOnlyRuntime = readOnlyRuntime;
        MutableDataSet mdOptions = new MutableDataSet();
        // Model and tool text is untrusted even when its business references are valid.
        mdOptions.set(HtmlRenderer.ESCAPE_HTML, true);
        mdOptions.set(HtmlRenderer.SUPPRESSED_LINKS, "(?i)^(?!(?:https?://|mailto:|/|#)).*");
        this.markdownParser = Parser.builder(mdOptions).build();
        this.markdownRenderer = HtmlRenderer.builder(mdOptions).build();
    }

    @Override
    public AgentChatResponse chat(AgentChatRequest request) {
        request.setSessionId(ensureSessionId(request.getSessionId()));
        String semester=readOnlyRuntime.enabled()
                ? com.icss.backend.modules.agent.service.AgentReadOnlyRuntimeService.pageSemester(request)
                : AgentActionService.semesterCode(request);
        java.util.function.Supplier<AgentChatResponse> turn=()->traces.run("chat",request.getSessionId(),semester,()->conversationMemoryService.execute(request.getSessionId(),semester,()->chatTurn(request)));
        return readOnlyRuntime.enabled()?conversationMemoryService.request(request,turn):turn.get();
    }

    private AgentChatResponse chatTurn(AgentChatRequest request) {
        if (!agentProperties.isEnabled()) {
            throw new BusinessException(4100, "agent service is disabled");
        }
        if (readOnlyRuntime.enabled()) {
            AgentChatResponse response = readOnlyRuntime.chat(request);
            conversationMemoryService.beforeCommit(() -> {
                conversationMemoryService.updateState(request.getSessionId(), response.getStateUpdate());
                conversationMemoryService.appendExchange(request.getSessionId(), request.getPrompt(), response.getAnswer());
                renderMarkdown(response);
            });
            return response;
        }
        if (conversationMemoryService.state(request.getSessionId()).containsKey("runtime_meta"))
            throw new BusinessException(4002, "此会话使用新版助手，请新建会话以使用旧版运行时");
        String sessionId = ensureSessionId(request.getSessionId());
        request.setSessionId(sessionId);
        if(StringUtils.hasText(conversationMemoryService.semester())) {
            Map<String,Object> selected=new LinkedHashMap<>(request.getInputs()==null?Map.of():request.getInputs());
            selected.put("semesterCode",conversationMemoryService.semester());request.setInputs(selected);
        }
        String originalPrompt = request.getPrompt();
        if (AgentTurnPolicy.explicitStart(originalPrompt)) {
            var actor = com.icss.backend.common.security.AuthContext.get();
            if (actor == null || !actor.getRoles().contains("ADMIN")) throw new BusinessException(4030, "没有启动排课的权限");
        }
        boolean cancelled = AgentTurnPolicy.cancellation(originalPrompt);
        String revisedPrompt = AgentTurnPolicy.effectivePrompt(originalPrompt);
        conversationMemoryService.guarded(()->{actionService.invalidate(sessionId);if(conversationMemoryService.scopeChanged())lessonChangeAssistantService.clearSession(sessionId);return null;});
        if (cancelled || AgentTurnPolicy.taskSwitch(originalPrompt)) {
            lessonChangeAssistantService.clearSession(sessionId);
            Map<String,Object> cleared = new LinkedHashMap<>();
            cleared.put("pending_intent", ""); cleared.put("pending_slots", "{}"); cleared.put("last_agent_question", "");
            if (cancelled && !Pattern.compile("(?:改|调|换)(?:到|成)?(?:周|星期)|改到|调到|换到|移到|挪到|交换|互换|换课").matcher(revisedPrompt).find()) cleared.put("task", null);
            conversationMemoryService.updateState(sessionId, cleared);
        }
        if (cancelled) {
            String effective = revisedPrompt;
            request.setPrompt(effective);
            if (effective.isBlank() || !AgentTurnPolicy.taskSwitch(effective) && !AgentTurnPolicy.explicitStart(effective)
                    && !Pattern.compile("(?:改|调|换)(?:到|成)?(?:周|星期)|改到|调到|换到|移到|挪到|交换|互换|换课").matcher(effective).find()) {
                AgentChatResponse stopped = new AgentChatResponse();
                stopped.setProvider("local");
                stopped.setModel("rules");
                stopped.setCreatedAt(Instant.now().toEpochMilli());
                stopped.setSessionId(sessionId);
                stopped.setAnswer("已取消待处理操作，没有启动排课或修改课表。");
                conversationMemoryService.forgetTaskContext(sessionId);
                stopped.setStateUpdate(conversationMemoryService.state(sessionId));
                conversationMemoryService.appendExchange(sessionId, originalPrompt, stopped.getAnswer());
                renderMarkdown(stopped);
                return stopped;
            }
        }
        else if (!originalPrompt.equals(revisedPrompt)) request.setPrompt(revisedPrompt);
        AgentChatResponse localResponse = AgentTurnPolicy.explicitStart(request.getPrompt())
                ? conversationMemoryService.guarded(()->AgentTraceService.span("start_schedule",()->schedulingCommands.start(request))) : null;
        if (localResponse != null) {
            if (!StringUtils.hasText(localResponse.getSessionId())) {
                localResponse.setSessionId(sessionId);
            }
            conversationMemoryService.updateState(sessionId, localResponse.getStateUpdate());
            conversationMemoryService.appendExchange(sessionId, request.getPrompt(), localResponse.getAnswer());
            renderMarkdown(localResponse);
            return localResponse;
        }
        AgentProviderClient providerClient = currentProviderClient();

        AgentRuntimeRequest runtimeRequest = new AgentRuntimeRequest();
        runtimeRequest.setPrompt(request.getPrompt());
        runtimeRequest.setSystemPrompt(request.getSystemPrompt());
        runtimeRequest.setSessionId(request.getSessionId());
        runtimeRequest.setModel(request.getModel());
        runtimeRequest.setTemperature(request.getTemperature());
        runtimeRequest.setInputs(buildRuntimeInputs(request, sessionId));
        runtimeRequest.setProviderConversationId(conversationMemoryService.providerConversationId(sessionId));
        AgentChatResponse interpreted = AgentTraceService.span("python_runtime",()->providerClient.chat(runtimeRequest));
        request.setPrompt(originalPrompt);
        // Only a validated domain command can create a server-owned preview.
        AgentChatResponse response = conversationMemoryService.guarded(()->AgentTraceService.span("business_validation",()->commandDispatcher.dispatch(request, interpreted)));
        if (StringUtils.hasText(response.getProviderConversationId())) {
            conversationMemoryService.updateProviderConversationId(sessionId, response.getProviderConversationId());
        }
        response.setSessionId(sessionId);
        conversationMemoryService.updateProviderState(sessionId, response.getStateUpdate());
        conversationMemoryService.appendExchange(sessionId, request.getPrompt(), response.getAnswer());
        renderMarkdown(response);
        return response;
    }

    @Override
    public AgentChatResponse confirmAction(AgentActionRequest request) {
        if(readOnlyRuntime.enabled())return structuredAction(request,true);
        return traces.run("confirm",request.getSessionId(),request.getSemesterCode(),()->confirmActionTurn(request));
    }
    private AgentChatResponse confirmActionTurn(AgentActionRequest request) {
        if (!agentProperties.isEnabled()) {
            throw new BusinessException(4100, "agent service is disabled");
        }
        AgentChatResponse response = actionService.confirm(request);
        finishActionState(request,response,"completed");
        renderMarkdown(response);
        return response;
    }

    @Override
    public AgentChatResponse cancelAction(AgentActionRequest request) {
        if(readOnlyRuntime.enabled())return structuredAction(request,false);
        return traces.run("cancel",request.getSessionId(),request.getSemesterCode(),()->cancelActionTurn(request));
    }
    private AgentChatResponse cancelActionTurn(AgentActionRequest request) {
        AgentChatResponse response = actionService.cancel(request);
        finishActionState(request,response,"cancelled");
        renderMarkdown(response);
        return response;
    }

    private AgentChatResponse structuredAction(AgentActionRequest request,boolean confirm) {
        if(!agentProperties.isEnabled())throw new BusinessException(4100,"agent service is disabled");
        return traces.run(confirm?"confirm":"cancel",request.getSessionId(),request.getSemesterCode(),
                ()->conversationMemoryService.execute(request.getSessionId(),request.getSemesterCode(),()->{
                    AgentChatResponse response=new AgentChatResponse();
                    conversationMemoryService.beforeCommit(()->{
                        AgentChatResponse applied=confirm?actionService.confirm(request):actionService.cancel(request);
                        org.springframework.beans.BeanUtils.copyProperties(applied,response);
                        response.setRuntimeStatus("answer");
                        conversationMemoryService.updateState(request.getSessionId(),Map.of("action_context",Map.of("status",confirm?"completed":"cancelled")));
                        conversationMemoryService.appendExchange(request.getSessionId(),confirm?"确认调课":"取消调课",response.getAnswer());
                        renderMarkdown(response);
                    });
                    return response;
                }));
    }

    @Override
    public AgentConversationResetResponse resetConversation(AgentConversationResetRequest request) {
        if (!agentProperties.isEnabled()) {
            throw new BusinessException(4100, "agent service is disabled");
        }
        AgentProviderClient providerClient = currentProviderClient();
        if (request != null && StringUtils.hasText(request.getSessionId())) {
            conversationMemoryService.reset(request.getSessionId(),()->{
                lessonChangeAssistantService.clearSession(request.getSessionId());actionService.invalidateIncludingOptimizations(request.getSessionId());
            });
        }
        AgentConversationResetResponse response = new AgentConversationResetResponse();
        response.setProvider(providerClient.provider());
        response.setSessionId(newLocalSessionId());
        response.setCreatedAt(Instant.now().toEpochMilli());
        return response;
    }

    @Override
    public AgentProviderInfoVO providerInfo() {
        AgentProviderInfoVO info = new AgentProviderInfoVO();
        info.setEnabled(agentProperties.isEnabled());
        info.setRuntimeProtocol(agentProperties.getLangchain().getRuntimeProtocol());
        info.setRequestControlSupported(readOnlyRuntime.enabled());
        info.setChatChoicesSupported(info.isRequestControlSupported());
        info.setCurrentProvider(agentProperties.getProvider());
        info.setAvailableProviders(providerClientMap.keySet().stream().sorted().toList());
        return info;
    }

    private AgentProviderClient currentProviderClient() {
        String provider = agentProperties.getProvider();
        if (!StringUtils.hasText(provider)) {
            throw new BusinessException(4105, "agent provider is not configured");
        }
        AgentProviderClient client = providerClientMap.get(provider);
        if (client == null) {
            throw new BusinessException(4106, "unsupported agent provider: " + provider);
        }
        return client;
    }

    private String markdownToHtml(String markdown) {
        var document = markdownParser.parse(markdown);
        var images = new java.util.ArrayList<com.vladsch.flexmark.util.ast.Node>();
        for (var node : document.getDescendants()) {
            if (node instanceof com.vladsch.flexmark.ast.Image || node instanceof com.vladsch.flexmark.ast.ImageRef) images.add(node);
        }
        // Untrusted answers must not initiate image requests carrying business data.
        images.forEach(com.vladsch.flexmark.util.ast.Node::unlink);
        return markdownRenderer.render(document);
    }

    private String ensureSessionId(String sessionId) {
        return StringUtils.hasText(sessionId) ? sessionId : newLocalSessionId();
    }

    private String newLocalSessionId() {
        return "icss-" + UUID.randomUUID();
    }

    private Map<String, Object> buildRuntimeInputs(AgentChatRequest request, String sessionId) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (request.getInputs() != null) {
            inputs.putAll(request.getInputs());
        }
        String explicitSemester = extractSemesterCode(request.getPrompt());
        String selectedSemester = StringUtils.hasText(explicitSemester)
                ? explicitSemester
                : firstInputText(request.getInputs(), "semesterCode", "semester_code");
        if (StringUtils.hasText(explicitSemester)) {
            inputs.put("semesterCode", explicitSemester);
            inputs.put("semester_code", explicitSemester);
        }
        if (StringUtils.hasText(selectedSemester)) {
            Map<String, Object> stateUpdate = new LinkedHashMap<>();
            stateUpdate.put("semester_code", selectedSemester);
            conversationMemoryService.updateState(sessionId, stateUpdate);
        }
        inputs.put("trace_id",AgentTraceService.id());
        inputs.put("session_id", sessionId);
        inputs.put("sessionId", sessionId);
        inputs.put("chat_history_text", conversationMemoryService.chatHistoryText(sessionId));
        inputs.put("state_json", conversationMemoryService.stateJson(sessionId));
        return inputs;
    }

    private String firstInputText(Map<String, Object> inputs, String... keys) {
        if (inputs == null) {
            return "";
        }
        for (String key : keys) {
            Object value = inputs.get(key);
            if (value != null && StringUtils.hasText(String.valueOf(value))) {
                return String.valueOf(value).trim();
            }
        }
        return "";
    }

    private String extractSemesterCode(String text) {
        Matcher matcher = SEMESTER_CODE_PATTERN.matcher(text == null ? "" : text);
        return matcher.find() ? matcher.group() : "";
    }

    private void renderMarkdown(AgentChatResponse response) {
        if (response != null && StringUtils.hasText(response.getAnswer())) {
            response.setAnswerHtml(markdownToHtml(response.getAnswer()));
            if(StringUtils.hasText(response.getAnswerDetails()))response.setAnswerDetailsHtml(markdownToHtml(response.getAnswerDetails()));
        }
    }

    private void finishActionState(AgentActionRequest request,AgentChatResponse response,String phase) {
        String id=request.getActionId();
        if(id==null && request.getAction()!=null && request.getAction().get("actionId")!=null) id=String.valueOf(request.getAction().get("actionId"));
        conversationMemoryService.finishAction(response.getSessionId(),id,phase,response.getVerification());
    }
}
