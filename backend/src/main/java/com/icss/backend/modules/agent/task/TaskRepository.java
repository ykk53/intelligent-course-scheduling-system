package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.Snapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.util.*;
import static com.icss.backend.modules.agent.task.TaskContracts.*;

/** Task row is locked before command deduplication, checkpoint changes and sequence allocation. */
@Repository
public class TaskRepository {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public TaskRepository(JdbcTemplate jdbc,ObjectMapper mapper) {this.jdbc=jdbc;this.mapper=mapper;}
    private String json(Object value) {
        try {return mapper.writeValueAsString(value);}
        catch(Exception e){throw new BusinessException(5000,"任务快照保存失败");}
    }
    private <T> T read(String json,Class<T> type) {
        try {return mapper.readValue(json,type);}
        catch(Exception e){throw new BusinessException(5000,"任务快照与当前版本不兼容");}
    }
    public Preference preference(long actor) {
        return jdbc.query("SELECT collaboration,trial_text FROM agent_task_preference WHERE actor_id=?",
                (r,n)->new Preference(Collaboration.valueOf(r.getString(1)),r.getString(2)),actor)
                .stream().findFirst().orElse(null);
    }
    public void preference(long actor,Preference value) {
        if(value==null) {
            int removed=jdbc.update("DELETE FROM agent_task_preference WHERE actor_id=?",actor);
            if(removed>1)throw invalid("删除偏好失败");
        } else {
            int affected=jdbc.update("""
                    INSERT INTO agent_task_preference VALUES(?,?,?,NOW(6))
                    ON DUPLICATE KEY UPDATE collaboration=?,trial_text=?,updated_at=NOW(6)
                    """,actor,value.mode().name(),value.trialText(),value.mode().name(),value.trialText());
            if(affected<1 || affected>2)throw invalid("保存偏好失败");
        }
    }
    public boolean admin(long actor,boolean lock) {
        return !jdbc.queryForList("""
                SELECT u.id FROM sys_user u JOIN sys_user_role ur ON u.id=ur.user_id JOIN sys_role r ON ur.role_id=r.id
                WHERE u.id=? AND u.is_enabled=1 AND r.role_code='ADMIN'
                """+(lock?" FOR UPDATE":""),Long.class,actor).isEmpty();
    }
    public record StepReceipt(UUID id,String state) {}
    StepReceipt receipt(Task t,long actor) {
        var gate=t.flow.gate;
        return jdbc.query("""
                SELECT id,IF(status IN ('PENDING','RUNNING','PAUSED') AND expires_at<=NOW(6),'EXPIRED',status)
                FROM agent_operation WHERE actor_id=? AND request_id=? AND action_name=? AND semester_code=?
                """,(r,n)->new StepReceipt(UUID.fromString(r.getString(1)),r.getString(2)),actor,
                gate.requestId().toString(),gate.action().name(),t.semesterCode).stream().findFirst().orElse(null);
    }
    void guard(long actor,UUID request,Operation.Action action,String term) {
        if(!request.toString().startsWith("a9e170af-"))return;
        var hit=jdbc.query("""
                SELECT task_json FROM agent_task WHERE actor_id=? AND state='NEEDS_INPUT'
                  AND JSON_UNQUOTE(JSON_EXTRACT(task_json,'$.flow.gate.requestId'))=? FOR UPDATE
                """,(r,n)->read(r.getString(1),Task.class),actor,request.toString());
        if(hit.size()!=1 || !term.equals(hit.get(0).semesterCode) || hit.get(0).flow.gate.action()!=action
                || hit.get(0).stage!=Stage.WORKFLOW)throw invalid("任务步骤已失效或业务工具不匹配");
    }
    public void replace(Task t,Snapshot s) {
        require(jdbc.update("UPDATE agent_task_artifact SET snapshot_json=? WHERE task_id=? AND revision=? AND baseline=?",
                json(s),t.id.toString(),t.revision,t.baseline));
    }
    public Task create(Task t,long actor,long semester,UUID key,String hash) {
        jdbc.update("""
                INSERT INTO agent_task(id,actor_id,semester_id,create_key,create_hash,revision,sequence_no,state,run_token,task_json,updated_at)
                VALUES (?,?,?,?,?,1,0,'QUEUED',?,?,NOW(6)) ON DUPLICATE KEY UPDATE id=id
                """,t.id.toString(),actor,semester,key.toString(),hash,t.runId.toString(),json(t));
        return jdbc.query("SELECT create_hash,task_json FROM agent_task WHERE actor_id=? AND create_key=? FOR UPDATE",
                (rs,n)->{if(!hash.equals(rs.getString(1)))throw invalid("请求编号已用于其他目标");return read(rs.getString(2),Task.class);},
                actor,key.toString()).stream().findFirst().orElseThrow();
    }
    public Task get(UUID id,long actor,boolean lock) {
        return jdbc.query("SELECT task_json FROM agent_task WHERE id=? AND actor_id=?"+(lock?" FOR UPDATE":""),
                (rs,n)->read(rs.getString(1),Task.class),id.toString(),actor).stream().findFirst()
                .orElseThrow(()->new BusinessException(4004,"任务不存在或不可见"));
    }
    public List<Header> list(long actor,long semester,int offset,boolean admin) {
        return jdbc.query("""
                SELECT id,JSON_UNQUOTE(JSON_EXTRACT(task_json,'$.goal')),revision,state,updated_at
                FROM agent_task WHERE actor_id=? AND semester_id=? AND (? OR JSON_UNQUOTE(JSON_EXTRACT(task_json,'$.kind'))='REPORT') ORDER BY updated_at DESC,id LIMIT 30 OFFSET ?
                """,(r,n)->new Header(UUID.fromString(r.getString(1)),r.getString(2),r.getLong(3),
                State.valueOf(r.getString(4)),r.getTimestamp(5).toLocalDateTime()),actor,semester,admin,offset);
    }
    public boolean first(Task task,Command command,String hash) {
        var prior=jdbc.queryForList("SELECT request_hash FROM agent_task_command WHERE task_id=? AND request_id=?",
                String.class,task.id.toString(),command.requestId().toString());
        if(!prior.isEmpty()) {
            if(!hash.equals(prior.get(0)))throw invalid("请求编号已用于其他命令");
            return false;
        }
        task.check(command);
        require(jdbc.update("INSERT INTO agent_task_command VALUES(?,?,?,?,NOW(6))",
                task.id.toString(),command.requestId().toString(),hash,task.revision));
        return true;
    }
    public void save(Task t,String type,String message) {
        t.summary=message;
        note(t,type,message);
    }
    public void note(Task t,String type,String message) {
        long previous=t.sequence++;
        require(jdbc.update("""
                UPDATE agent_task SET revision=?,sequence_no=?,state=?,run_token=?,task_json=?,updated_at=NOW(6)
                WHERE id=? AND sequence_no=?
                """,t.revision,t.sequence,t.state.name(),t.runId.toString(),json(t),t.id.toString(),previous));
        require(jdbc.update("INSERT INTO agent_task_event VALUES(?,?,?,?,?,NOW(6))",
                t.id.toString(),t.sequence,t.revision,type,message));
    }
    private void require(int count) {if(count!=1)throw invalid("任务已变化，请重新加载");}
    public List<Event> events(UUID id,long actor,long after,int limit) {
        return jdbc.query("""
                SELECT e.* FROM agent_task_event e JOIN agent_task t ON t.id=e.task_id
                WHERE t.actor_id=? AND e.task_id=? AND e.sequence_no>? ORDER BY e.sequence_no LIMIT ?
                """,(r,n)->new Event(r.getLong("sequence_no"),r.getLong("revision"),r.getString("event_type"),
                r.getString("summary"),r.getTimestamp("created_at").toLocalDateTime()),actor,id.toString(),after,limit);
    }
    public void store(Task t,Snapshot s) {
        require(jdbc.update("INSERT INTO agent_task_artifact VALUES(?,?,?,?,NOW(6))",
                t.id.toString(),t.revision,t.baseline,json(s)));
    }
    public Snapshot snapshot(Task t,long revision) {
        return jdbc.query("SELECT snapshot_json FROM agent_task_artifact WHERE task_id=? AND revision=?",
                (r,n)->read(r.getString(1),Snapshot.class),t.id.toString(),revision).stream().findFirst()
                .orElseThrow(()->invalid("这个修订还没有可用候选"));
    }
    public record Interrupted(UUID id,long actor) {}
    public List<Interrupted> expired() {
        return jdbc.query("SELECT id,actor_id FROM agent_task WHERE state IN ('QUEUED','RUNNING','PAUSING') AND "
                +WorkLeases.EXPIRED_TASK+" LIMIT 32",
                (r,n)->new Interrupted(UUID.fromString(r.getString(1)),r.getLong(2)));
    }
    boolean expired(Task t) {
        return !jdbc.queryForList("SELECT id FROM agent_task WHERE id=? AND run_token=? AND "+WorkLeases.EXPIRED_TASK,
                t.id.toString(),t.runId.toString()).isEmpty();
    }
    public List<Interrupted> interrupted() {
        return jdbc.query("SELECT id,actor_id FROM agent_task WHERE state IN ('QUEUED','RUNNING','PAUSING')",
                (r,n)->new Interrupted(UUID.fromString(r.getString(1)),r.getLong(2)));
    }
}
