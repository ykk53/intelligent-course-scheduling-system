package com.icss.backend.modules.agent.task;

import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;

/** Shared DB time, one attempt per job. Reassignment always invalidates the old task token or import digest. */
@Service
class WorkLeases {
    private final JdbcTemplate db;
    private final ObjectProvider<TaskRunner> runners;
    private final String node=UUID.randomUUID().toString();
    final boolean enabled,agentEnabled;
    private final Map<String,Watch> local=new ConcurrentHashMap<>();
    private final ScheduledExecutorService clock=Executors.newSingleThreadScheduledExecutor(r->{
        Thread thread=new Thread(r,"agent-lease");thread.setDaemon(true);return thread;
    });
    record Watch(String kind,String id,String token,Runnable stop) {}
    WorkLeases(JdbcTemplate db,ObjectProvider<TaskRunner> runners,
               @Value("${agent.tasks.cluster:false}") boolean cluster,
               @Value("${agent.tasks.enabled:false}") boolean tasks,
               com.icss.backend.modules.agent.config.AgentProperties properties) {
        this.db=db;this.runners=runners;agentEnabled=properties.isEnabled();enabled=cluster && tasks && agentEnabled;
    }
    void reserve(String kind,UUID id,String token) {
        if(!enabled)return;
        db.update("""
            INSERT INTO agent_work_lease(kind,job_id,attempt,holder,valid_until)
            VALUES(?,?,?,?,DATE_ADD(NOW(6),INTERVAL 30 SECOND))
            ON DUPLICATE KEY UPDATE attempt=?,holder=?,valid_until=DATE_ADD(NOW(6),INTERVAL 30 SECOND)
            """,kind,id.toString(),token,node,token,node);
    }
    void watch(String kind,UUID id,String token,Runnable stop) {
        if(enabled)local.put(token,new Watch(kind,id.toString(),token,stop));
    }
    void finish(String token) {local.remove(token);}
    static final String EXPIRED_TASK="""
        NOT EXISTS (SELECT 1 FROM agent_work_lease l WHERE l.kind='TASK' AND l.job_id=agent_task.id
          AND l.attempt=agent_task.run_token AND l.valid_until>NOW(6))
        """;
    private boolean renew(Watch w) {
        String condition=w.kind().equals("TASK")
                ?"EXISTS (SELECT 1 FROM agent_task WHERE id=? AND run_token=? AND state IN ('QUEUED','RUNNING'))"
                :"EXISTS (SELECT 1 FROM agent_operation WHERE id=? AND digest=? AND status='RUNNING' AND expires_at>NOW(6))";
        return db.update("""
                UPDATE agent_work_lease SET valid_until=DATE_ADD(NOW(6),INTERVAL 30 SECOND)
                WHERE kind=? AND job_id=? AND attempt=? AND holder=? AND valid_until>NOW(6) AND
                """+condition,w.kind(),w.id(),w.token(),node,w.id(),w.token())==1;
    }
    @EventListener(ApplicationReadyEvent.class)
    public void start(){
        if(!enabled)return;
        db.queryForList("SELECT kind FROM agent_work_lease LIMIT 0");
        clock.scheduleWithFixedDelay(this::tick,0,5,TimeUnit.SECONDS);
    }
    void tick() {
        try {
            for(var w:local.values())if(!renew(w) && local.remove(w.token(),w))w.stop().run();
            runners.getObject().recoverExpired();
            db.update("""
                UPDATE agent_operation SET status='PAUSED',digest=SHA2(CONCAT(digest,UUID()),256),
                receipt=JSON_QUOTE('执行节点已中断，预检已保留。恢复时将重新核对数据并从头试排。')
                WHERE action_name='IMPORT' AND status='RUNNING' AND expires_at>NOW(6)
                  AND NOT EXISTS (SELECT 1 FROM agent_work_lease l WHERE l.kind='IMPORT'
                  AND l.job_id=agent_operation.id AND l.attempt=agent_operation.digest AND l.valid_until>NOW(6))
                """);
            db.update("DELETE FROM agent_work_lease WHERE valid_until<DATE_SUB(NOW(6),INTERVAL 1 DAY) LIMIT 100");
        } catch(RuntimeException failure) {
            LoggerFactory.getLogger(WorkLeases.class).warn("Agent lease maintenance will retry ({})",failure.getClass().getSimpleName());
        }
    }
    @PreDestroy void shutdown(){clock.shutdownNow();}
}
