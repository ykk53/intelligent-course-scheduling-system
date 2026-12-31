package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

/** Each attempt owns a unique digest. Only its own RUNNING row may accept progress or a result. */
@Service
class ImportTrials implements SmartInitializingSingleton {
    @org.springframework.beans.factory.annotation.Autowired private WorkLeases leases;
    void reserve(UUID id,String token){leases.reserve("IMPORT",id,token);}
    private final JdbcTemplate db;
    private final TaskTrials solver;
    private final TaskRepository actors;
    private final RequirementContextService hashes;
    private final ObjectMapper json;
    private final boolean enabled;
    private final TransactionTemplate separate;
    private final ConcurrentMap<String,Runnable> active=new ConcurrentHashMap<>();
    private final ThreadPoolExecutor pool=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(4),
            r->{var t=new Thread(r,"agent-import-trial");t.setDaemon(true);return t;});

    ImportTrials(JdbcTemplate db,TaskTrials solver,TaskRepository actors,RequirementContextService hashes,
                 ObjectMapper json,PlatformTransactionManager transactions,AgentProperties properties,
                 @Value("${agent.tasks.enabled:false}") boolean enabled,@Value("${agent.tasks.trial:false}") boolean trial) {
        this.db=db;this.solver=solver;this.actors=actors;this.hashes=hashes;this.json=json;
        this.enabled=enabled && trial && properties.isEnabled();
        separate=new TransactionTemplate(transactions);
        separate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override public void afterSingletonsInstantiated() {
        if(!enabled || leases.enabled)return;
        // Single-instance deployment. Run before HTTP traffic, never resume under a system identity.
        db.update("""
                UPDATE agent_operation SET status='PAUSED',digest=SHA2(CONCAT(digest,UUID()),256),
                       receipt=JSON_QUOTE('服务已重启，已保留预检和异常行。恢复时将重新核对数据并从头试排。')
                WHERE action_name='IMPORT' AND status='RUNNING' AND expires_at>NOW(6)
                """);
    }

    private static UUID solverId(String digest) {
        return UUID.nameUUIDFromBytes(digest.getBytes(StandardCharsets.US_ASCII));
    }
    void stop(String digest) {
        leases.finish(digest);
        Runnable work=active.remove(digest);
        if(work!=null){
            pool.remove(work);
            solver.stop(solverId(digest));
        }
    }
    @PreDestroy void close(){
        active.keySet().forEach(this::stop);
        pool.shutdownNow();
    }

    void dispatch(UUID id,long actor,long semester,String digest,ImportWorkspace.Frozen snapshot,Object review) {
        Runnable work=()->execute(id.toString(),actor,semester,digest,snapshot,review);
        if(active.putIfAbsent(digest,work)!=null)return;
        try {
            leases.watch("IMPORT",id,digest,()->stop(digest));
            pool.execute(work);
        } catch(RejectedExecutionException ex) {
            leases.finish(digest);
            active.remove(digest,work);
            // Called after commit. Do not join the transaction that stored the preview.
            separate.executeWithoutResult(tx->pause(id.toString(),digest,"试排队列已满，请稍后恢复"));
        }
    }
    private void pause(String id,String digest,String reason) {
        db.update("""
                UPDATE agent_operation SET status='PAUSED',receipt=JSON_QUOTE(?),digest=SHA2(CONCAT(digest,UUID()),256)
                WHERE id=? AND digest=? AND status='RUNNING' AND expires_at>NOW(6)
                """,reason,id,digest);
    }
    private void execute(String id,long actor,long semester,String digest,ImportWorkspace.Frozen snapshot,Object review) {
        try {
            if(!active.containsKey(digest))return;
            if(!actors.admin(actor,false)){
                pause(id,digest,"授权已变化，请核对权限后恢复");
                return;
            }
            var solved=solver.solve(snapshot.problem(),semester,solverId(digest),()->!active.containsKey(digest),message->{
                if(db.update("""
                        UPDATE agent_operation SET receipt=JSON_QUOTE(?)
                        WHERE id=? AND digest=? AND status='RUNNING' AND expires_at>NOW(6)
                        """,message,id,digest)==0)active.remove(digest);
            });
            if(!active.containsKey(digest))return;
            if(!actors.admin(actor,false)){
                pause(id,digest,"授权已变化，请核对权限后恢复");
                return;
            }
            ObjectNode report=json.valueToTree(review);
            report.set("comparison",json.valueToTree(ImportWorkspace.report(snapshot,solved)));
            db.update("""
                    UPDATE agent_operation SET status='PENDING',receipt=NULL,preview=?,digest=?,expires_at=DATE_ADD(NOW(6),INTERVAL 15 MINUTE)
                    WHERE id=? AND digest=? AND status='RUNNING' AND expires_at>NOW(6)
                    """,json.writeValueAsString(report),hashes.hash(List.of(id,actor,digest,report)),id,digest);
        } catch(Exception ex) {
            if(!active.containsKey(digest))return;
            if(ex instanceof BusinessException) {
                db.update("""
                        UPDATE agent_operation SET status='BLOCKED',receipt=JSON_QUOTE(?),payload=NULL
                        WHERE id=? AND digest=? AND status='RUNNING' AND expires_at>NOW(6)
                        """,ex.getMessage(),id,digest);
            } else pause(id,digest,"求解中断，可恢复并重新试排");
        } finally {
            leases.finish(digest);
            active.remove(digest);
        }
    }
}
