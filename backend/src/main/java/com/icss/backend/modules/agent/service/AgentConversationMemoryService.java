package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.repository.AgentConversationRepository;
import com.icss.backend.modules.agent.repository.AgentConversationRepository.Snapshot;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import java.util.*;
import java.util.function.Supplier;

/** Durable owner-bound state. ThreadLocal holds only a request unit of work. */
@Service
public class AgentConversationMemoryService {
    private final ObjectMapper mapper;
    private final AgentConversationRepository repository;
    private final ThreadLocal<Work> current=new ThreadLocal<>();
    private final AgentRunRegistry runs;
    public AgentConversationMemoryService(ObjectMapper mapper,AgentConversationRepository repository){this(mapper,repository,null);}
    @org.springframework.beans.factory.annotation.Autowired
    public AgentConversationMemoryService(ObjectMapper mapper,AgentConversationRepository repository,AgentRunRegistry runs){this.mapper=mapper;this.repository=repository;this.runs=runs;}
    public com.icss.backend.modules.agent.dto.AgentChatResponse request(com.icss.backend.modules.agent.dto.AgentChatRequest request, Supplier<com.icss.backend.modules.agent.dto.AgentChatResponse> operation) {
        return runs==null?operation.get():runs.execute(request,operation);
    }
    public <T> T execute(String session,String selectedSemester,Supplier<T> operation) {
        if(current.get()!=null)throw new IllegalStateException("Nested conversation operation");
        Snapshot row=repository.acquire(actor(),session);
        try {
            if(runs!=null)runs.bind(row);
            Work work=read(row);
            if(StringUtils.hasText(selectedSemester)) {
                if(!selectedSemester.matches("20\\d{2}-20\\d{2}-[12]"))throw new BusinessException(4002,"学期编号无效");
                work.changed=StringUtils.hasText(row.semester()) && !selectedSemester.equals(row.semester());
                if(work.changed){work.state=defaults();work.messages.clear();work.provider="";}
                work.semester=selectedSemester;
            }
            if(StringUtils.hasText(work.semester))work.state.put("semester_code",work.semester);
            current.set(work);
            T result=operation.get();
            Supplier<Void> commit=()->{
                if(runs!=null)runs.assertCurrentActive();
                work.committing=true;
                for(Runnable callback:work.beforeCommit)callback.run();
                repository.save(row,work.semester,json(work.state),json(work.messages),work.provider);
                return null;
            };
            if(work.beforeCommit.isEmpty())repository.guarded(row,commit);
            else repository.guardedCommit(row,commit);
            return result;
        } finally {
            Work finished=current.get();
            try {if(finished!=null)for(Runnable cleanup:finished.afterCompletion)cleanup.run();}
            finally {current.remove();repository.release(row);}
        }
    }
    public <T> T guarded(Supplier<T> operation) {
        Work work=current.get();if(work==null)throw new IllegalStateException("Conversation lease required");
        return repository.guarded(work.row,()->{if(runs!=null)runs.assertCurrentActive();return operation.get();});
    }
    /** Local, bounded work in the final fenced transaction, before state save.
     * No model/network calls. A failure rolls back this transaction and prevents
     * the prepared response from being returned. Not an after-commit hook. */
    public void beforeCommit(Runnable callback) {
        Work work=current.get();if(work==null)throw new IllegalStateException("Conversation lease required");
        if(work.committing)throw new IllegalStateException("Commit callbacks cannot register more callbacks");
        if(work.beforeCommit.size()>=8)throw new BusinessException(4002,"本轮提交步骤过多");
        work.beforeCommit.add(Objects.requireNonNull(callback));
    }
    public void afterCompletion(Runnable callback) {
        Work work=current.get();if(work==null || work.committing)throw new IllegalStateException("Active conversation required");
        if(work.afterCompletion.size()>=8)throw new IllegalStateException("Too many cleanup callbacks");
        work.afterCompletion.add(Objects.requireNonNull(callback));
    }
    public boolean scopeChanged(){return current.get()!=null && current.get().changed;}
    public Snapshot runtimeSnapshot(){if(current.get()==null)throw new IllegalStateException("Conversation lease required");return current.get().row;}
    public List<Map<String,String>> recentMessages(String session) {
        List<Map<String,String>> messages = new ArrayList<>();
        int size = 0;
        var history = work(session).messages;
        // Keep complete exchanges, including when the history is truncated.
        for (int index = history.size() - 2; index >= 0; index -= 2) {
            int next = history.get(index).get("content").length() + history.get(index + 1).get("content").length();
            if (size + next > 16000) break;
            messages.add(0, Map.copyOf(history.get(index + 1)));
            messages.add(0, Map.copyOf(history.get(index)));
            size += next;
        }
        return List.copyOf(messages);
    }
    public String semester(){return current.get()==null?"":current.get().semester;}
    public String chatHistoryText(String session) {
        StringBuilder text=new StringBuilder();
        for(Map<String,String> message:work(session).messages) {
            if(!text.isEmpty())text.append('\n');
            text.append("user".equals(message.get("role"))?"用户：":"助手：").append(message.get("content"));
        }
        return text.length()>16000?text.substring(text.length()-16000):text.toString();
    }
    public String stateJson(String session){return json(work(session).state);}
    public Map<String,Object> state(String session){return new LinkedHashMap<>(work(session).state);}
    public void appendExchange(String session,String user,String assistant){Work work=writing(session);append(work,"user",user);append(work,"assistant",assistant);}
    public void forgetTaskContext(String session) {
        Work work=writing(session);work.messages.clear();work.provider="";
        work.state.put("task",Map.of("intent","cancel","phase","cancelled","slots",Map.of("semester_code",work.semester),"missing_slots",List.of()));
        work.state.put("pending_intent","");work.state.put("pending_slots","{}");work.state.put("last_agent_question","");work.state.put("context_summary","");
    }
    public void updateState(String session,Map<String,Object> update){if(update!=null && !update.isEmpty())writing(session).state.putAll(update);}
    /** v2 model updates may preserve old state, but cannot create new authority fields. */
    public void updateProviderState(String session,Map<String,Object> update) {
        if(update==null || update.isEmpty()) return;
        Set<String> allowed=Set.of("schema_version","task","semester_code","task_id","last_lesson_id","pending_intent",
                "pending_slots","last_agent_question","context_summary","soft_constraint_state");
        Work work=writing(session);
        // Old Python echoes stored extras. Preserve identical echoes without accepting new fields.
        if(update.entrySet().stream().anyMatch(item -> !allowed.contains(item.getKey())
                && (!work.state.containsKey(item.getKey()) || !Objects.equals(work.state.get(item.getKey()),item.getValue())))
                || update.containsKey("schema_version") && !Integer.valueOf(2).equals(update.get("schema_version")))
            throw new BusinessException(4402,"旧版助手状态包含不允许的字段");
        if(update.get("semester_code") instanceof String code && !code.isBlank() && !code.equals(work.semester))
            throw new BusinessException(4402,"助手状态与会话学期不一致");
        update.forEach((key,value)->{if(allowed.contains(key))work.state.put(key,value);});
    }
    public String providerConversationId(String session){return work(session).provider;}
    public void updateProviderConversationId(String session,String id){if(StringUtils.hasText(id))writing(session).provider=id;}
    public void clear(String session){reset(session,()->{});}
    public void reset(String session,Runnable cleanup){
        if(StringUtils.hasText(session)) {
            long actor=actor();
            if(runs==null)repository.reset(actor,session,cleanup);
            else runs.reset(actor,session,()->repository.reset(actor,session,cleanup));
        }
    }
    public Map<String,Object> finishAction(String session,String actionId,String phase) {
        return finishAction(session,actionId,phase,null);
    }
    public Map<String,Object> finishAction(String session,String actionId,String phase,Map<String,Object> verification) {
        if(actionId==null)return Map.of();
        try {return execute(session,null,()->{
            Work work=writing(session);
            if(!(work.state.get("task") instanceof Map<?,?> old) || !actionId.equals(old.get("pending_action_id")))return Map.of();
            Map<String,Object> task=copy(old);task.put("phase",phase);task.put("missing_slots",List.of());
            if(task.get("workflow") instanceof Map<?,?> oldWorkflow) {
                Map<String,Object> workflow=copy(oldWorkflow);workflow.put("stage",phase);
                if(verification!=null)workflow.put("verification",verification);
                task.put("workflow",workflow);
            }
            if("completed".equals(phase) && "move_lesson".equals(task.get("intent")) && task.get("slots") instanceof Map<?,?> oldSlots) {
                Map<String,Object> slots=copy(oldSlots);
                if(slots.get("day")!=null)slots.put("source_day",slots.get("day"));
                if(slots.get("period")!=null)slots.put("source_period",slots.get("period"));
                task.put("slots",slots);
            }
            work.state.put("task",task);work.state.put("pending_intent","");work.state.put("pending_slots","{}");work.state.put("last_agent_question","");
            return new LinkedHashMap<>(work.state);
        });}catch(BusinessException error){if(error.getCode()==4090 || error.getCode()==4091)return Map.of();throw error;}
    }
    private Work work(String session) {
        Work work=current.get();if(work!=null && work.row.session().equals(session))return work;
        return repository.find(actor(),session).map(this::read).orElseGet(()->new Work(null,"",defaults(),new ArrayList<>(),""));
    }
    private Work writing(String session){Work work=current.get();if(work==null || !work.row.session().equals(session))throw new IllegalStateException("Conversation write outside lease");return work;}
    private Work read(Snapshot row) {
        try {
            Map<String,Object> state=defaults();state.putAll(mapper.readValue(row.state(),new TypeReference<Map<String,Object>>(){}));
            List<Map<String,String>> messages=mapper.readValue(row.messages(),new TypeReference<List<Map<String,String>>>(){});
            return new Work(row,row.semester(),state,new ArrayList<>(messages),row.provider());
        }catch(Exception error){throw new BusinessException(5000,"会话状态无法恢复，请新建会话");}
    }
    private String json(Object value) {
        try {String result=mapper.writeValueAsString(value);if(result.length()>256000)throw new IllegalArgumentException();return result;}
        catch(Exception error){throw new BusinessException(5000,"会话状态保存失败");}
    }
    private static Map<String,Object> copy(Map<?,?> old){Map<String,Object> result=new LinkedHashMap<>();old.forEach((key,value)->result.put(String.valueOf(key),value));return result;}
    private void append(Work work,String role,String text) {
        if(!StringUtils.hasText(text))return;
        work.messages.add(Map.of("role",role,"content",text.substring(0,Math.min(text.length(),6000))));
        while(work.messages.size()>40)work.messages.remove(0);
    }
    private long actor(){var actor=AuthContext.get();if(actor==null || actor.getUserId()==null)throw new BusinessException(4010,"请先登录");return actor.getUserId();}
    private static Map<String,Object> defaults() {
        Map<String,Object> result=new LinkedHashMap<>();
        for(String name:List.of("semester_code","task_id","pending_intent","last_agent_question","context_summary"))result.put(name,"");
        result.put("last_lesson_id",0);result.put("pending_slots","{}");result.put("soft_constraint_state","{}");return result;
    }
    private static class Work {
        final Snapshot row;String semester;Map<String,Object> state;final List<Map<String,String>> messages;String provider;boolean changed,committing;
        final List<Runnable> beforeCommit=new ArrayList<>();
        final List<Runnable> afterCompletion=new ArrayList<>();
        Work(Snapshot row,String semester,Map<String,Object> state,List<Map<String,String>> messages,String provider){this.row=row;this.semester=semester;this.state=state;this.messages=messages;this.provider=provider;}
    }
}
