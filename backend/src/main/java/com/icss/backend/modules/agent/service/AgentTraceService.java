package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.dto.AgentTraceVO;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.slf4j.LoggerFactory;
import java.util.*;
import java.util.function.Supplier;

/** Whitelisted diagnostics, without raw messages, answers, credentials or exception text. */
@Service
public class AgentTraceService {
    private static final ThreadLocal<Trace> CURRENT=new ThreadLocal<>();
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public AgentTraceService(JdbcTemplate jdbc,ObjectMapper mapper){this.jdbc=jdbc;this.mapper=mapper;}
    public static String id(){return CURRENT.get()==null?null:CURRENT.get().id;}
    public static <T> T span(String name,Supplier<T> action) {
        long started=System.nanoTime();String outcome="ok";
        try{return action.get();}catch(RuntimeException error){outcome="failed";throw error;}
        finally{if(CURRENT.get()!=null)CURRENT.get().stages.add(Map.of("stage",name,"status",outcome,"duration_ms",(System.nanoTime()-started)/1_000_000));}
    }
    public <T> T run(String operation,String session,String semester,Supplier<T> action) {
        Trace trace=new Trace();CURRENT.set(trace);String outcome="completed";Map<String,Object> details=new LinkedHashMap<>();
        try {
            T result=action.get();
            if(result instanceof AgentChatResponse response) {
                if(response.getTraceId()==null && !"confirm".equals(operation))response.setTraceId(trace.id);
                if(response.getRouting()!=null)details.put("routing",response.getRouting());
                if(response.getRuntimeTrace()!=null)details.put("python",response.getRuntimeTrace());
                if(response.getRuntimeStatus()!=null) {
                    details.put("runtime_status",response.getRuntimeStatus());
                    if("failed".equals(response.getRuntimeStatus()))outcome="failed";
                }
                if(response.getStateUpdate()!=null && response.getStateUpdate().get("task") instanceof Map<?,?> task) {
                    details.put("phase",Objects.toString(task.get("phase"),""));
                    if(task.get("slots") instanceof Map<?,?> slots) {
                        Map<String,Object> parameters=new LinkedHashMap<>();
                        for(String key:List.of("semester_code","teacher_name","class_name","course_name","day","period","part","source_day","source_period","entity_kind","wants_free","draft_slot","alternative_index")) {
                            Object value=slots.get(key);
                            if(value instanceof String text)value=text.replaceAll("(?i)(?:Bearer\\s+|sk-)[A-Za-z0-9_.-]+|(?:password|api[_-]?key|token)\\s*[:=]\\s*\\S+|eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+","[redacted]");
                            if(value!=null)parameters.put(key,value);
                        }
                        details.put("parameters",parameters);
                    }
                    if("failed".equals(task.get("phase")))outcome="failed";
                }
                if(response.getVerification()!=null)details.put("verification",response.getVerification());
                if(response.getTraceId()!=null)details.put("result_trace_id",response.getTraceId());
            }
            return result;
        }catch(RuntimeException error){outcome="failed";details.put("error_type",error.getClass().getSimpleName());if(error instanceof BusinessException business)details.put("error_code",business.getCode());throw error;}
        finally {
            details.put("stages",trace.stages);
            try {
                var actor=AuthContext.get();
                if(actor!=null)jdbc.update("INSERT INTO agent_trace(trace_id,actor_id,session_id,semester_code,operation,outcome,duration_ms,details_json) VALUES(?,?,?,?,?,?,?,?)",trace.id,actor.getUserId(),session,semester==null?"":semester,operation,outcome,(System.nanoTime()-trace.started)/1_000_000,mapper.writeValueAsString(details));
            }catch(Exception error){LoggerFactory.getLogger(getClass()).warn("Agent diagnostic persistence unavailable; traceId={}",trace.id);}
            CURRENT.remove();
        }
    }
    public AgentTraceVO find(String traceId) {
        var actor=AuthContext.get();if(actor==null)throw new BusinessException(4010,"请先登录");
        var found=jdbc.queryForList("SELECT trace_id,operation,outcome,duration_ms,details_json FROM agent_trace WHERE trace_id=? AND actor_id=?",traceId,actor.getUserId());
        if(found.isEmpty())throw new BusinessException(4004,"诊断记录不存在或不属于当前用户");
        var row=found.get(0);
        try {return new AgentTraceVO(traceId,String.valueOf(row.get("operation")),String.valueOf(row.get("outcome")),((Number)row.get("duration_ms")).longValue(),mapper.readValue(String.valueOf(row.get("details_json")),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){}));}
        catch(Exception error){throw new BusinessException(5000,"诊断记录无法读取");}
    }
    private static class Trace {final String id=UUID.randomUUID().toString();final long started=System.nanoTime();final List<Map<String,Object>> stages=new ArrayList<>();}
}
