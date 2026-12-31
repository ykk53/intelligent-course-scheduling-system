package com.icss.backend.modules.agent.provider.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.provider.AgentProviderClient;
import com.icss.backend.modules.agent.provider.AgentRuntimeRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class OpenAiAgentProviderClient implements AgentProviderClient {

    private final RestClient.Builder restClientBuilder;
    private final AgentProperties agentProperties;

    public OpenAiAgentProviderClient(RestClient.Builder restClientBuilder, AgentProperties agentProperties) {
        this.restClientBuilder = restClientBuilder;
        this.agentProperties = agentProperties;
    }

    @Override
    public String provider() {
        return "openai";
    }

    @Override
    public AgentChatResponse chat(AgentRuntimeRequest request) {
        AgentProperties.OpenAi openAi = agentProperties.getOpenai();
        if (!StringUtils.hasText(openAi.getApiKey())) {
            throw new BusinessException(4101, "agent openai api key is missing");
        }

        String model = StringUtils.hasText(request.getModel()) ? request.getModel() : openAi.getModel();
        Map<String, Object> body = buildRequestBody(request, model);

        try {
            SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
            requestFactory.setConnectTimeout(agentProperties.getTimeoutMs());
            requestFactory.setReadTimeout(agentProperties.getTimeoutMs());

            JsonNode responseNode = restClientBuilder
                    .baseUrl(openAi.getBaseUrl())
                    .requestFactory(requestFactory)
                    .build()
                    .post()
                    .uri("/v1/responses")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + openAi.getApiKey())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);

            String answer = parseAnswer(responseNode);
            AgentChatResponse response = new AgentChatResponse();
            response.setProvider(provider());
            response.setModel(model);
            response.setSessionId(request.getSessionId());
            response.setCreatedAt(Instant.now().toEpochMilli());
            response.setAnswer(answer);
            return response;
        } catch (RestClientException e) {
            throw new BusinessException(4102, "agent provider call failed");
        }
    }

    private Map<String, Object> buildRequestBody(AgentRuntimeRequest request, String model) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model);

        List<Map<String, Object>> input = new ArrayList<>();
        if (StringUtils.hasText(request.getSystemPrompt())) {
            input.add(buildMessage("system", request.getSystemPrompt()));
        }
        input.add(buildMessage("user", request.getPrompt()));
        body.put("input", input);

        if (request.getTemperature() != null) {
            body.put("temperature", request.getTemperature());
        }
        return body;
    }

    private Map<String, Object> buildMessage(String role, String text) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", role);

        List<Map<String, Object>> content = new ArrayList<>();
        Map<String, Object> contentItem = new LinkedHashMap<>();
        contentItem.put("type", "input_text");
        contentItem.put("text", text);
        content.add(contentItem);

        message.put("content", content);
        return message;
    }

    private String parseAnswer(JsonNode root) {
        if (root == null) {
            throw new BusinessException(4103, "agent provider response is empty");
        }

        JsonNode outputTextNode = root.get("output_text");
        if (outputTextNode != null && StringUtils.hasText(outputTextNode.asText())) {
            return outputTextNode.asText();
        }

        JsonNode output = root.get("output");
        if (output != null && output.isArray()) {
            StringBuilder sb = new StringBuilder();
            for (JsonNode item : output) {
                JsonNode content = item.get("content");
                if (content == null || !content.isArray()) {
                    continue;
                }
                for (JsonNode contentItem : content) {
                    JsonNode textNode = contentItem.get("text");
                    if (textNode != null && StringUtils.hasText(textNode.asText())) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(textNode.asText());
                    }
                }
            }
            if (sb.length() > 0) {
                return sb.toString();
            }
        }

        throw new BusinessException(4104, "agent provider response format is unsupported");
    }
}
