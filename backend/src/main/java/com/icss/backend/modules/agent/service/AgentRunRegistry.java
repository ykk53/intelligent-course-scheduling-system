package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.dto.AgentChatRequest;
import com.icss.backend.modules.agent.dto.AgentChatResponse;
import com.icss.backend.modules.agent.repository.AgentConversationRepository;
import com.icss.backend.modules.agent.repository.AgentConversationRepository.Snapshot;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

/** Single-instance request receipts, never business authority. Conversation leases fence cancellation. */
@Service
public class AgentRunRegistry {
    private final AgentConversationRepository repository;
    private final ObjectMapper mapper;
    private final Map<String,Run> runs = new HashMap<>();
    private final ThreadLocal<Run> current = new ThreadLocal<>();
    public AgentRunRegistry(AgentConversationRepository repository, ObjectMapper mapper) {
        this.repository=repository; this.mapper=mapper;
    }
    public record Status(String requestId, String sessionId, String status, boolean cancellable,
                         AgentChatResponse result) { }
    private static final class Run {
        final long actor;
        final String id, session, fingerprint;
        final Instant expires=Instant.now().plusSeconds(300);
        volatile String status="running";
        volatile Snapshot snapshot;
        volatile AgentChatResponse result;
        Run(long actor,String id,String session,String fingerprint) {
            this.actor=actor;this.id=id;this.session=session;this.fingerprint=fingerprint;
        }
    }
    public AgentChatResponse execute(AgentChatRequest request, Supplier<AgentChatResponse> operation) {
        String id=request.getRequestId();
        if(id==null || id.isBlank()) {id=UUID.randomUUID().toString();request.setRequestId(id);}
        validateId(id);
        long actor=actor(); String fingerprint=fingerprint(request); Run run;
        synchronized(runs) {
            runs.values().removeIf(item->item.expires.isBefore(Instant.now()));
            String key=actor+":"+id;
            Run old=runs.get(key);
            if(old!=null) {
                if(!old.session.equals(request.getSessionId()) || !old.fingerprint.equals(fingerprint))
                    throw new BusinessException(4002,"请求编号已用于另一条请求，请使用新编号");
                if(old.result!=null)return old.result;
                throw new BusinessException(4093,"请求已受理，请查询原请求状态");
            }
            if(runs.size()>=256)throw new BusinessException(4090,"助手请求记录已满，请稍后重试");
            run=new Run(actor,id,request.getSessionId(),fingerprint);runs.put(key,run);
        }
        current.set(run);
        try {
            AgentChatResponse response=operation.get();
            synchronized(run) {
                assertActive(run);
                run.result=response;
                run.status="failed".equals(response.getRuntimeStatus())?"failed":"completed";
            }
            return response;
        } catch(RuntimeException error) {
            synchronized(run) {
                assertActive(run);
                run.status=error instanceof BusinessException business && business.getCode()==4091?"expired":"failed";
            }
            throw error;
        } finally {current.remove();}
    }
    public void bind(Snapshot snapshot) {
        Run run=current.get();if(run==null)return;
        synchronized(run) {
            assertActive(run);
            run.snapshot=snapshot;
        }
    }
    /** Serialize reset with registration; reset receipts contain no recoverable old answer. */
    public void reset(long actor,String session,Runnable operation) {
        synchronized(runs) {
            for(Run run:runs.values())if(run.actor==actor && run.session.equals(session)) {
                synchronized(run) {run.status="expired";run.result=null;}
            }
            operation.run();
        }
    }
    public void assertCurrentActive() {Run run=current.get();if(run!=null)assertActive(run);}
    public void assertSnapshotActive(Snapshot snapshot) {
        synchronized(runs) {
            for(Run run:runs.values())if(run.snapshot!=null && run.snapshot.actor()==snapshot.actor()
                    && run.snapshot.session().equals(snapshot.session()) && Objects.equals(run.snapshot.token(),snapshot.token()))assertActive(run);
        }
    }
    private void assertActive(Run run) {
        if("cancelled".equals(run.status))throw cancelled();
        if("expired".equals(run.status))throw new BusinessException(4091,"会话已重置或请求已失效，旧结果已丢弃");
    }
    public Status status(String id,String session) {return view(find(id,session));}
    public Status cancel(String id,String session) {
        Run run=find(id,session); Snapshot snapshot;
        synchronized(run) {
            if(!"running".equals(run.status))return view(run);
            snapshot=run.snapshot;
            if(snapshot==null) {run.status="cancelled";return view(run);}
        }
        // No monitor is held across a DB lock. A committed response wins over cancellation.
        if(repository.cancel(snapshot)) {
            synchronized(run) {run.status="cancelled";run.result=null;}
        }
        return view(run);
    }
    private Run find(String id,String session) {
        validateId(id);
        if(session==null || session.isBlank() || session.length()>64)throw new BusinessException(4001,"会话编号无效");
        synchronized(runs) {
            Run run=runs.get(actor()+":"+id);
            if(run==null || !run.session.equals(session) || run.expires.isBefore(Instant.now()))
                throw new BusinessException(4004,"未找到本次请求，请勿将未知状态视为已完成");
            return run;
        }
    }
    private Status view(Run run) {
        synchronized(run) {return new Status(run.id,run.session,run.status,"running".equals(run.status),run.result);}
    }
    private String fingerprint(AgentChatRequest request) {
        try {
            Map<String,Object> payload=new TreeMap<>();
            payload.put("prompt",request.getPrompt());payload.put("systemPrompt",request.getSystemPrompt());
            payload.put("model",request.getModel());payload.put("temperature",request.getTemperature());
            payload.put("inputs",canonical(request.getInputs()));
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8)));
        }catch(Exception error){throw new BusinessException(4001,"请求内容无效");}
    }
    private Object canonical(Object value) {
        if(value instanceof Map<?,?> map) {Map<String,Object> sorted=new TreeMap<>();map.forEach((k,v)->sorted.put(String.valueOf(k),canonical(v)));return sorted;}
        if(value instanceof List<?> list)return list.stream().map(this::canonical).toList();
        return value;
    }
    private void validateId(String id) {
        try {if(id==null || !UUID.fromString(id).toString().equals(id))throw new IllegalArgumentException();}
        catch(IllegalArgumentException error){throw new BusinessException(4001,"请求编号必须是UUID");}
    }
    private long actor() {
        var actor=AuthContext.get();
        if(actor==null || actor.getUserId()==null)throw new BusinessException(4010,"请先登录");
        return actor.getUserId();
    }
    private BusinessException cancelled(){return new BusinessException(4092,"本轮请求已停止，迟到结果已丢弃");}
}
