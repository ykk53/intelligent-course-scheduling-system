package com.icss.backend.modules.agent.provider.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.dto.AgentBackendCommand;
import com.icss.backend.modules.agent.provider.AgentProviderClient;
import com.icss.backend.modules.agent.provider.AgentRuntimeRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@Component
public class DifyAgentProviderClient implements AgentProviderClient {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final RestClient.Builder restClientBuilder;
    private final AgentProperties agentProperties;

    public DifyAgentProviderClient(RestClient.Builder restClientBuilder, AgentProperties agentProperties) {
        this.restClientBuilder = restClientBuilder;
        this.agentProperties = agentProperties;
    }

    @Override
    public String provider() {
        return "dify";
    }

    @Override
    public AgentChatResponse chat(AgentRuntimeRequest request) {
        AgentProperties.Dify dify = agentProperties.getDify();
        if (!StringUtils.hasText(dify.getApiKey())) {
            throw new BusinessException(4301, "agent dify api key is missing");
        }

        String mode = StringUtils.hasText(dify.getAppMode()) ? dify.getAppMode().trim().toLowerCase() : "chat";
        String responseMode = StringUtils.hasText(dify.getResponseMode()) ? dify.getResponseMode() : "blocking";
        String user = StringUtils.hasText(dify.getUser()) ? dify.getUser() : "icss-user";

        try {
            SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
            requestFactory.setConnectTimeout(agentProperties.getTimeoutMs());
            requestFactory.setReadTimeout(agentProperties.getTimeoutMs());

            RestClient client = restClientBuilder
                    .baseUrl(dify.getBaseUrl())
                    .requestFactory(requestFactory)
                    .build();

            JsonNode responseNode;
            String answer;
            Map<String, Object> stateUpdate = null;
            Map<String, Object> pendingAction = null;
            String sessionId = request.getSessionId();
            String difyConversationId = "";

            if ("workflow".equals(mode)) {
                Map<String, Object> body = buildWorkflowBody(request, dify, responseMode, user);
                responseNode = client.post()
                        .uri("/v1/workflows/run")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + dify.getApiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(JsonNode.class);
                WorkflowResult workflowResult = parseWorkflowResult(responseNode);
                answer = workflowResult.answer();
                stateUpdate = workflowResult.stateUpdate();
                pendingAction = workflowResult.pendingAction();
            } else {
                Map<String, Object> body = buildChatBody(request, responseMode, user);
                responseNode = client.post()
                        .uri("/v1/chat-messages")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + dify.getApiKey())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .body(JsonNode.class);
                answer = parseChatAnswer(responseNode);
                difyConversationId = parseConversationId(responseNode, "");
                if (StringUtils.hasText(difyConversationId)) {
                    sessionId = difyConversationId;
                }

            }

            AgentChatResponse response = new AgentChatResponse();
            response.setProvider(provider());
            response.setModel(StringUtils.hasText(request.getModel()) ? request.getModel() : "dify-agent");
            response.setProviderConversationId(difyConversationId);
            response.setSessionId(sessionId);
            response.setCreatedAt(Instant.now().toEpochMilli());
            response.setAnswer(answer);
            response.setStateUpdate(stateUpdate);
            response.setPendingAction(pendingAction);
            JsonNode outputs="workflow".equals(mode)?responseNode.path("data").path("outputs"):responseNode;
            Map<String,Object> routing=asMap(firstNode(outputs,"routing"));
            response.setRouting(routing);
            if(routing!=null && "python-domain-v2".equals(routing.get("engine"))) {
                Map<String,Object> command=asMap(firstNode(outputs,"backend_command","backendCommand"));
                if(command!=null)response.setBackendCommand(OBJECT_MAPPER.convertValue(command,AgentBackendCommand.class));
            }
            return response;
        } catch (RestClientException e) {
            throw new BusinessException(4302, "dify provider call failed: " + e.getMessage());
        } catch (IllegalArgumentException e) {
            throw new BusinessException(4304,"dify workflow structured output is invalid");
        }
    }

    private Map<String, Object> buildChatBody(AgentRuntimeRequest request, String responseMode, String user) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (request.getInputs() != null) {
            inputs.putAll(request.getInputs());
        }
        String question = agentProperties.getDify().isEmbedContext()
                ? conversationContextPrompt(request.getPrompt(), inputs)
                : request.getPrompt();
        if (StringUtils.hasText(request.getSystemPrompt())) {
            question = "[System]\n" + request.getSystemPrompt() + "\n\n[User]\n" + question;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("inputs", inputs);
        body.put("query", question);
        body.put("response_mode", responseMode);
        body.put("user", user);
        String providerConversationId = request.getProviderConversationId();
        if (StringUtils.hasText(providerConversationId)) {
            body.put("conversation_id", providerConversationId);
        } else if (StringUtils.hasText(request.getSessionId()) && !request.getSessionId().startsWith("icss-")) {
            body.put("conversation_id", request.getSessionId());
        }
        return body;
    }

    private Map<String, Object> buildWorkflowBody(
            AgentRuntimeRequest request,
            AgentProperties.Dify dify,
            String responseMode,
            String user
    ) {
        Map<String, Object> inputs = new LinkedHashMap<>();
        if (request.getInputs() != null) {
            inputs.putAll(request.getInputs());
        }
        String contextualPrompt = dify.isEmbedContext()
                ? conversationContextPrompt(request.getPrompt(), inputs)
                : request.getPrompt();
        String key = StringUtils.hasText(dify.getQueryInputKey()) ? dify.getQueryInputKey() : "text";
        if (!inputs.containsKey(key)) {
            inputs.put(key, contextualPrompt);
        }
        if (StringUtils.hasText(request.getSystemPrompt())) {
            inputs.put("system_prompt", request.getSystemPrompt());
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("inputs", inputs);
        body.put("response_mode", responseMode);
        body.put("user", user);
        return body;
    }

    private String withConversationContext(String prompt, Map<String, Object> inputs) {
        String history = textValue(inputs == null ? null : inputs.get("chat_history_text"));
        String state = textValue(inputs == null ? null : inputs.get("state_json"));
        if (!StringUtils.hasText(history) && !StringUtils.hasText(state)) {
            return prompt;
        }
        StringBuilder builder = new StringBuilder();
        builder.append("【会话上下文】\n");
        if (StringUtils.hasText(history)) {
            builder.append("近期对话:\n")
                    .append(limitText(history, 6000))
                    .append("\n");
        }
        if (StringUtils.hasText(state)) {
            builder.append("状态JSON:\n")
                    .append(limitText(state, 3000))
                    .append("\n");
        }
        builder.append("\n【当前用户输入】\n").append(prompt);
        return builder.toString();
    }

    private String conversationContextPrompt(String prompt, Map<String, Object> inputs) {
        String history = textValue(inputs == null ? null : inputs.get("chat_history_text"));
        String state = textValue(inputs == null ? null : inputs.get("state_json"));
        boolean hasState = hasMeaningfulState(state);
        if (!StringUtils.hasText(history) && !hasState) {
            return prompt;
        }
        StringBuilder builder = new StringBuilder();
        builder.append("\u3010\u4f1a\u8bdd\u4e0a\u4e0b\u6587\u3011\n");
        if (StringUtils.hasText(history)) {
            builder.append("\u8fd1\u671f\u5bf9\u8bdd:\n")
                    .append(history)
                    .append("\n");
        }
        if (hasState) {
            builder.append("\u72b6\u6001JSON:\n")
                    .append(limitText(state, 3000))
                    .append("\n");
        }
        builder.append("\n\u3010\u5f53\u524d\u7528\u6237\u8f93\u5165\u3011\n").append(prompt);
        return builder.toString();
    }

    private boolean hasMeaningfulState(String state) {
        if (!StringUtils.hasText(state)) {
            return false;
        }
        String text = state.trim();
        if ("{}".equals(text) || "[]".equals(text) || "null".equalsIgnoreCase(text)) {
            return false;
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(text);
            return hasTextField(root, "semester_code")
                    || hasTextField(root, "task_id")
                    || root.path("last_lesson_id").asLong(0) > 0
                    || hasTextField(root, "pending_intent")
                    || hasMeaningfulJsonField(root, "pending_slots")
                    || hasTextField(root, "last_agent_question")
                    || hasTextField(root, "context_summary")
                    || hasMeaningfulJsonField(root, "soft_constraint_state");
        } catch (Exception ignored) {
            return true;
        }
    }

    private boolean hasTextField(JsonNode root, String field) {
        return root != null && root.has(field) && StringUtils.hasText(root.path(field).asText());
    }

    private boolean hasMeaningfulJsonField(JsonNode root, String field) {
        if (root == null || !root.has(field)) {
            return false;
        }
        JsonNode value = root.path(field);
        if (value.isObject() || value.isArray()) {
            return value.size() > 0;
        }
        String text = value.asText("");
        return StringUtils.hasText(text)
                && !"{}".equals(text.trim())
                && !"[]".equals(text.trim())
                && !"null".equalsIgnoreCase(text.trim());
    }

    private String textValue(Object value) {
        if (value == null) {
            return "";
        }
        return value instanceof String text ? text : String.valueOf(value);
    }

    private String limitText(String text, int maxLength) {
        if (text == null || text.length() <= maxLength) {
            return text;
        }
        return text.substring(text.length() - maxLength);
    }

    private String parseChatAnswer(JsonNode root) {
        if (root == null) {
            throw new BusinessException(4303, "dify provider response is empty");
        }

        JsonNode answerNode = root.get("answer");
        if (answerNode != null && answerNode.isTextual() && StringUtils.hasText(answerNode.asText())) {
            return answerNode.asText();
        }

        throw new BusinessException(4304, "dify provider response format is unsupported");
    }

    private WorkflowResult parseWorkflowResult(JsonNode root) {
        if (root == null) {
            throw new BusinessException(4305, "dify workflow response is empty");
        }
        JsonNode dataNode = root.path("data");
        JsonNode outputsNode = dataNode.path("outputs");

        String answer = firstText(outputsNode, "text", "answer", "result", "output", "final_output");
        Map<String, Object> stateUpdate = parseStateUpdate(outputsNode);
        Map<String, Object> pendingAction = asMap(firstNode(outputsNode, "pendingAction", "pending_action"));
        if (StringUtils.hasText(answer)) {
            return new WorkflowResult(answer, stateUpdate, pendingAction);
        }
        if (!outputsNode.isMissingNode() && outputsNode.size() > 0) {
            return new WorkflowResult(outputsNode.toString(), stateUpdate, pendingAction);
        }

        throw new BusinessException(4306, "dify workflow outputs is empty");
    }

    private String parseConversationId(JsonNode root, String fallback) {
        if (root == null) {
            return fallback;
        }
        JsonNode conversationIdNode = root.get("conversation_id");
        if (conversationIdNode != null && conversationIdNode.isTextual() && StringUtils.hasText(conversationIdNode.asText())) {
            return conversationIdNode.asText();
        }
        return fallback;
    }

    private String firstText(JsonNode node, String... names) {
        if (node == null || node.isMissingNode()) {
            return "";
        }
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && value.isTextual() && StringUtils.hasText(value.asText())) {
                return value.asText();
            }
        }
        return "";
    }

    private JsonNode firstNode(JsonNode node, String... names) {
        if (node == null || node.isMissingNode()) {
            return null;
        }
        for (String name : names) {
            JsonNode value = node.get(name);
            if (value != null && !value.isNull() && !value.isMissingNode()) {
                return value;
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(JsonNode node) {
        if (node == null || node.isNull() || node.isMissingNode()) {
            return null;
        }
        if (node.isObject()) {
            return new com.fasterxml.jackson.databind.ObjectMapper().convertValue(node, Map.class);
        }
        if (node.isTextual() && StringUtils.hasText(node.asText())) {
            try {
                return new com.fasterxml.jackson.databind.ObjectMapper().readValue(node.asText(), Map.class);
            } catch (Exception ignored) {
                return null;
            }
        }
        return null;
    }

    private Map<String, Object> parseStateUpdate(JsonNode outputsNode) {
        Map<String, Object> stateUpdate = asMap(firstNode(outputsNode, "state_update", "state"));
        if (stateUpdate != null) {
            return stateUpdate;
        }
        Map<String, Object> flat = new LinkedHashMap<>();
        putIfPresent(flat, outputsNode, "semester_code");
        putIfPresent(flat, outputsNode, "task_id");
        putIfPresent(flat, outputsNode, "last_lesson_id");
        putIfPresent(flat, outputsNode, "pending_intent");
        putIfPresent(flat, outputsNode, "pending_slots");
        putIfPresent(flat, outputsNode, "last_agent_question");
        putIfPresent(flat, outputsNode, "context_summary");
        putIfPresent(flat, outputsNode, "soft_constraint_state");
        putIfPresent(flat, outputsNode, "schema_version");
        Map<String,Object> task=asMap(firstNode(outputsNode,"task"));
        if(task!=null)flat.put("task",task);
        return flat.isEmpty() ? null : flat;
    }

    private void putIfPresent(Map<String, Object> target, JsonNode source, String key) {
        JsonNode value = source == null ? null : source.get(key);
        if (value == null || value.isMissingNode() || value.isNull()) {
            return;
        }
        if (value.isTextual()) {
            target.put(key, value.asText());
        } else if (value.isInt() || value.isLong()) {
            target.put(key, value.asLong());
        } else {
            target.put(key, value.toString());
        }
    }

    private record WorkflowResult(
            String answer,
            Map<String, Object> stateUpdate,
            Map<String, Object> pendingAction
    ) {
    }
}
