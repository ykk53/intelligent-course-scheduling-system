package com.icss.backend.modules.schedule.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.schedule.requirements.RequirementContracts.*;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
public class RequirementParserClient {
    private final RestClient.Builder clients;
    private final AgentProperties properties;
    private final ObjectMapper mapper;
    public RequirementParserClient(RestClient.Builder clients,AgentProperties properties,ObjectMapper mapper){this.clients=clients;this.properties=properties;this.mapper=mapper;}
    public Parsed parse(ParseContext context) {
        var config=properties.getLangchain();
        if(!"v3".equals(config.getRuntimeProtocol()) || config.getServiceKey().length()<32)
            throw new BusinessException(4105,"特殊要求解析服务配置不完整");
        var factory=new SimpleClientHttpRequestFactory();factory.setConnectTimeout(5000);factory.setReadTimeout(90000);
        try {
            String raw=clients.clone().baseUrl(config.getBaseUrl()).requestFactory(factory).build().post()
                    .uri("/internal/schedules/requirements/parse").header("X-Agent-Service-Key",config.getServiceKey())
                    .contentType(MediaType.APPLICATION_JSON).body(context).retrieve().body(String.class);
            if(raw==null || raw.length()>64000)throw new IllegalArgumentException("Invalid parser result");
            return mapper.copy().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).readerFor(Parsed.class)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).with(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
                    .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).readValue(raw);
        }catch(Exception error){throw new BusinessException(4402,"特殊要求解析失败，输入和工作台已保留，请重试或手工录入支持的规则");}
    }
}
