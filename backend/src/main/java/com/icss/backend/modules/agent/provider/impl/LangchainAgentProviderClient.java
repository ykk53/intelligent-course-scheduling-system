package com.icss.backend.modules.agent.provider.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.provider.*;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import java.time.Instant;
import java.util.*;

/** Single domain runtime. No natural-language routing or model decisions are duplicated here. */
@Component
public class LangchainAgentProviderClient implements AgentProviderClient {
    private final RestClient.Builder clients;
    private final AgentProperties properties;
    private final ObjectMapper mapper;

    public LangchainAgentProviderClient(RestClient.Builder clients, AgentProperties properties, ObjectMapper mapper) {
        this.clients=clients; this.properties=properties; this.mapper=mapper;
    }

    @Override public String provider() { return "langchain"; }

    @Override public AgentChatResponse chat(AgentRuntimeRequest request) {
        if (!"v2".equals(properties.getLangchain().getRuntimeProtocol()))
            throw new BusinessException(4105, "当前运行协议不允许旧版调用");
        var factory=new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.min(properties.getTimeoutMs(),5000));
        factory.setReadTimeout(properties.getTimeoutMs());
        Map<String,Object> body=new LinkedHashMap<>();
        body.put("input",request.getPrompt()); body.put("session_id",request.getSessionId()); body.put("runtime_mode","backend");
        if(request.getInputs()!=null) {
            body.put("state_json",request.getInputs().get("state_json"));
            body.put("chat_history_text",request.getInputs().get("chat_history_text"));
            if(request.getInputs().get("trace_id")!=null)body.put("trace_id",request.getInputs().get("trace_id"));
        }
        try {
            JsonNode root=clients.clone().baseUrl(properties.getLangchain().getBaseUrl()).requestFactory(factory).build()
                    .post().uri("/invoke").contentType(MediaType.APPLICATION_JSON).body(body).retrieve().body(JsonNode.class);
            if(root==null || !root.path("success").asBoolean()) throw new IllegalStateException("Invalid runtime response");
            JsonNode data=root.path("data");
            if(!data.path("answer").isTextual() || data.path("answer").asText().isBlank()
                    || !"python-domain-v2".equals(data.path("routing").path("engine").asText())) throw new IllegalStateException("Runtime protocol mismatch");
            AgentChatResponse result=new AgentChatResponse();
            result.setProvider(provider()); result.setModel(data.path("model").asText("python-domain-v2")); result.setSessionId(request.getSessionId());
            result.setCreatedAt(Instant.now().toEpochMilli()); result.setAnswer(data.path("answer").asText());
            if(data.path("state_update").isObject()) result.setStateUpdate(mapper.convertValue(data.path("state_update"),new TypeReference<Map<String,Object>>() { }));
            result.setRouting(mapper.convertValue(data.path("routing"),new TypeReference<Map<String,Object>>() { }));
            if(data.path("trace").isObject()) {
                if(body.get("trace_id")!=null && !body.get("trace_id").equals(data.path("trace").path("trace_id").asText()))throw new IllegalStateException("Trace mismatch");
                result.setRuntimeTrace(mapper.convertValue(data.path("trace"),new TypeReference<Map<String,Object>>() { }));
            }
            if(data.path("backend_command").isObject()) result.setBackendCommand(mapper.treeToValue(data.path("backend_command"),AgentBackendCommand.class));
            return result;
        } catch(Exception error) {
            throw new BusinessException(4402,"语义服务暂时不可用，请稍后重试；本次没有执行操作");
        }
    }

    /** Explicit transport; business evidence and state are validated by the v3 facade. */
    public JsonNode invokeV3(Map<String,Object> request) {
        var config = properties.getLangchain();
        if (!"v3".equals(config.getRuntimeProtocol()) || config.getServiceKey().length() < 32)
            throw new BusinessException(4105, "v3运行配置不完整");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(5000); factory.setReadTimeout(100000);
        try {
            JsonNode result = clients.clone().baseUrl(config.getBaseUrl()).requestFactory(factory).build().post()
                    .uri("/internal/agent/v3/invoke").header("X-Agent-Service-Key", config.getServiceKey())
                    .contentType(MediaType.APPLICATION_JSON).body(request).retrieve().body(JsonNode.class);
            if (result == null || !result.isObject() || mapper.writeValueAsBytes(result).length > 96000)
                throw new IllegalStateException("Invalid runtime response");
            return result;
        } catch (Exception error) {throw new BusinessException(4402, "助手服务暂时不可用，本次未执行操作");}
    }
}
