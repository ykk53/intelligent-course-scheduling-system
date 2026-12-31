package com.icss.backend.modules.agent.dto;
import java.util.Map;
public record AgentTraceVO(String traceId,String operation,String outcome,long durationMs,Map<String,Object> details) { }
