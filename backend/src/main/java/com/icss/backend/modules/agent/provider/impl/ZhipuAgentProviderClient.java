package com.icss.backend.modules.agent.provider.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class ZhipuAgentProviderClient implements AgentProviderClient {

    private final RestClient.Builder restClientBuilder;
    private final AgentProperties agentProperties;

    public ZhipuAgentProviderClient(RestClient.Builder restClientBuilder, AgentProperties agentProperties) {
        this.restClientBuilder = restClientBuilder;
        this.agentProperties = agentProperties;
    }

    @Override
    public String provider() {
        return "zhipu";
    }

    @Override
    public AgentChatResponse chat(AgentRuntimeRequest request) {
        AgentProperties.Zhipu zhipu = agentProperties.getZhipu();
        if (!StringUtils.hasText(zhipu.getApiKey())) {
            throw new BusinessException(4201, "agent zhipu api key is missing");
        }

        String model = StringUtils.hasText(request.getModel()) ? request.getModel() : zhipu.getModel();
        Map<String, Object> body = buildRequestBody(request, model);

        try {
            SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
            requestFactory.setConnectTimeout(agentProperties.getTimeoutMs());
            requestFactory.setReadTimeout(agentProperties.getTimeoutMs());

            JsonNode responseNode = restClientBuilder
                    .baseUrl(zhipu.getBaseUrl())
                    .requestFactory(requestFactory)
                    .build()
                    .post()
                    .uri("/chat/completions")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + zhipu.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            AgentChatResponse response = new AgentChatResponse();
            response.setProvider(provider());
            response.setModel(model);
            response.setSessionId(request.getSessionId());
            response.setCreatedAt(Instant.now().toEpochMilli());
            response.setAnswer(parseAnswer(responseNode));
            return response;
        } catch (RestClientException e) {
            throw new BusinessException(4202, "zhipu provider call failed");
        }
    }

    private Map<String, Object> buildRequestBody(AgentRuntimeRequest request, String model) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", buildMessages(request));
        if (request.getTemperature() != null) {
            body.put("temperature", request.getTemperature());
        }
        return body;
    }

    private List<Map<String, Object>> buildMessages(AgentRuntimeRequest request) {
        List<Map<String, Object>> messages = new ArrayList<>();
        if (StringUtils.hasText(request.getSystemPrompt())) {
            Map<String, Object> systemMessage = new LinkedHashMap<>();
            systemMessage.put("role", "system");
            systemMessage.put("content", request.getSystemPrompt());
            messages.add(systemMessage);
        }

        Map<String, Object> userMessage = new LinkedHashMap<>();
        userMessage.put("role", "user");
        userMessage.put("content", request.getPrompt());
        messages.add(userMessage);
        return messages;
    }

    private String parseAnswer(JsonNode root) {
        if (root == null) {
            throw new BusinessException(4203, "zhipu provider response is empty");
        }

        JsonNode choices = root.get("choices");
        if (choices == null || !choices.isArray() || choices.isEmpty()) {
            throw new BusinessException(4204, "zhipu provider response format is unsupported");
        }

        JsonNode contentNode = choices.get(0).path("message").path("content");
        if (contentNode.isTextual() && StringUtils.hasText(contentNode.asText())) {
            return contentNode.asText();
        }
        if (contentNode.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : contentNode) {
                JsonNode textNode = item.get("text");
                if (textNode != null && textNode.isTextual() && StringUtils.hasText(textNode.asText())) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(textNode.asText());
                }
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }

        throw new BusinessException(4205, "zhipu provider response text is empty");
    }
}

