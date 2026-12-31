package com.icss.backend.modules.agent.repository;

import com.icss.backend.common.exception.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.function.Supplier;

/** Short transactions and a fenced lease; no DB transaction is held during model calls. */
@Repository
public class AgentConversationRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    public AgentConversationRepository(JdbcTemplate jdbc,PlatformTransactionManager manager) {
        this.jdbc=jdbc;this.transactions=new TransactionTemplate(manager);
    }
    public record Snapshot(long actor,String session,String semester,String state,String messages,String provider,long version,String token) { }
    public Optional<Snapshot> find(long actor,String session) {
        if(session!=null && session.startsWith("@dialog-v1:"))throw new BusinessException(4002,"无效的会话标识");
        return jdbc.query("SELECT * FROM agent_conversation WHERE actor_id=? AND session_id=?",(r,n)->new Snapshot(actor,session,r.getString("semester_code"),r.getString("state_json"),r.getString("messages_json"),r.getString("provider_conversation_id"),r.getLong("version"),r.getString("lease_token")),actor,session).stream().findFirst();
    }
    public Snapshot acquire(long actor,String session) {
        if(session!=null && session.startsWith("@dialog-v1:"))throw new BusinessException(4002,"无效的会话标识");
        jdbc.update("INSERT IGNORE INTO agent_conversation(actor_id,session_id,state_json,messages_json) VALUES(?,?,'{}','[]')",actor,session);
        String token=UUID.randomUUID().toString();
        if(jdbc.update("UPDATE agent_conversation SET lease_token=?,lease_until=DATE_ADD(NOW(6),INTERVAL 180 SECOND) WHERE actor_id=? AND session_id=? AND (lease_token IS NULL OR lease_until<NOW(6))",token,actor,session)!=1)
            throw new BusinessException(4090,"当前会话正在处理上一条请求，请等待完成后重试");
        return find(actor,session).filter(row->token.equals(row.token())).orElseThrow(()->stale());
    }
    public <T> T guarded(Snapshot row,Supplier<T> operation) {
        return guardedWith(transactions,row,operation);
    }
    /** Bounded local v3 commit only; model calls never run in this transaction. */
    public <T> T guardedCommit(Snapshot row,Supplier<T> operation) {
        var bounded=new TransactionTemplate(Objects.requireNonNull(transactions.getTransactionManager()));
        bounded.setTimeout(8);
        return guardedWith(bounded,row,operation);
    }
    private <T> T guardedWith(TransactionTemplate template,Snapshot row,Supplier<T> operation) {
        return template.execute(status->{
            var valid=jdbc.queryForList("SELECT version,lease_token FROM agent_conversation WHERE actor_id=? AND session_id=? AND lease_until>NOW(6) FOR UPDATE",row.actor(),row.session());
            if(valid.isEmpty() || ((Number)valid.get(0).get("version")).longValue()!=row.version() || !row.token().equals(valid.get(0).get("lease_token")))throw stale();
            return operation.get();
        });
    }
    public void save(Snapshot row,String semester,String state,String messages,String provider) {
        int changed=jdbc.update("UPDATE agent_conversation SET semester_code=?,state_json=?,messages_json=?,provider_conversation_id=?,version=version+1,lease_token=NULL,lease_until=NULL,updated_at=NOW(6) WHERE actor_id=? AND session_id=? AND version=? AND lease_token=? AND lease_until>NOW(6)",semester,state,messages,provider,row.actor(),row.session(),row.version(),row.token());
        if(changed!=1)throw stale();
    }
    /** Conditional version fencing serializes against final conversation commit. */
    public boolean cancel(Snapshot row) {
        return jdbc.update("UPDATE agent_conversation SET version=version+1,lease_token=NULL,lease_until=NULL,updated_at=NOW(6) WHERE actor_id=? AND session_id=? AND version=? AND lease_token=? AND lease_until>NOW(6)", row.actor(),row.session(),row.version(),row.token())==1;
    }
    public void release(Snapshot row) {
        jdbc.update("UPDATE agent_conversation SET lease_token=NULL,lease_until=NULL WHERE actor_id=? AND session_id=? AND lease_token=?",row.actor(),row.session(),row.token());
    }
    /** Nonlocking check for independent tool HTTP requests; never reacquires a lease. */
    public void assertActive(Snapshot row) {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM agent_conversation WHERE actor_id=? AND session_id=? AND version=? AND lease_token=? AND lease_until>NOW(6)",
                Integer.class, row.actor(), row.session(), row.version(), row.token());
        if (count == null || count != 1) throw stale();
    }
    public void reset(long actor,String session,Runnable cleanup) {
        if(session!=null && session.startsWith("@dialog-v1:"))throw new BusinessException(4002,"无效的会话标识");
        transactions.executeWithoutResult(status->{
            jdbc.queryForList("SELECT version FROM agent_conversation WHERE actor_id=? AND session_id=? FOR UPDATE",actor,session);
            jdbc.update("UPDATE agent_conversation SET state_json='{}',messages_json='[]',provider_conversation_id='',semester_code='',version=version+1,lease_token=NULL,lease_until=NULL,updated_at=NOW(6) WHERE actor_id=? AND session_id=?",actor,session);
            cleanup.run();
        });
    }
    private BusinessException stale(){return new BusinessException(4091,"会话已重置或处理已超时，本次旧结果已丢弃，请重新提问");}
}
