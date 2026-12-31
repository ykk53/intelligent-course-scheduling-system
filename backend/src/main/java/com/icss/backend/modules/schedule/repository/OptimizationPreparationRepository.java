package com.icss.backend.modules.schedule.repository;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.Status;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;

@Repository
public class OptimizationPreparationRepository {
    private final JdbcTemplate jdbc;
    public OptimizationPreparationRepository(JdbcTemplate jdbc){this.jdbc=jdbc;}
    public record Row(String id,long revision,Long parent,long actor,String session,long semester,String requestId,
            String requestHash,Status status,String token,String snapshot,String inputHash,String workbenchHash,
            Long jobId,String errorCode,String errorMessage,LocalDateTime expires) { }
    private Row map(ResultSet r,int ignored) throws SQLException {
        return new Row(r.getString("id"),r.getLong("revision"),(Long)r.getObject("parent_revision"),r.getLong("actor_id"),
                r.getString("session_id"),r.getLong("semester_id"),r.getString("request_id"),r.getString("request_hash"),
                Status.valueOf(r.getString("status")),r.getString("run_token"),r.getString("snapshot_json"),
                r.getString("input_fingerprint"),r.getString("workbench_fingerprint"),(Long)r.getObject("result_job_id"),
                r.getString("error_code"),r.getString("error_message"),r.getTimestamp("expires_at").toLocalDateTime());
    }
    public Optional<Row> get(String id,long revision,boolean lock) {
        return jdbc.query("SELECT * FROM schedule_optimization_preparation WHERE id=? AND revision=?"+(lock?" FOR UPDATE":""),this::map,id,revision).stream().findFirst();
    }
    public Optional<Row> latest(String id){return jdbc.query("SELECT * FROM schedule_optimization_preparation WHERE id=? ORDER BY revision DESC LIMIT 1",this::map,id).stream().findFirst();}
    public Optional<Row> current(long actor,String session){
        var key=jdbc.queryForList("SELECT id,revision FROM schedule_optimization_preparation WHERE actor_id=? AND session_id=? ORDER BY created_at DESC,revision DESC LIMIT 1",actor,session);
        return key.isEmpty()?Optional.empty():get(key.get(0).get("id").toString(),((Number)key.get(0).get("revision")).longValue(),false);
    }
    public Optional<Row> request(long actor,String session,String request){return jdbc.query("SELECT * FROM schedule_optimization_preparation WHERE actor_id=? AND session_id=? AND request_id=?",this::map,actor,session,request).stream().findFirst();}
    public Optional<Row> result(long job){return jdbc.query("SELECT * FROM schedule_optimization_preparation WHERE result_job_id=?",this::map,job).stream().findFirst();}
    public void insert(Row r) {
        jdbc.update("INSERT INTO schedule_optimization_preparation (id,revision,parent_revision,actor_id,session_id,semester_id,request_id,request_hash,status,run_token,snapshot_json,input_fingerprint,workbench_fingerprint,created_at,updated_at,expires_at) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,NOW(6),NOW(6),?)",
                r.id(),r.revision(),r.parent(),r.actor(),r.session(),r.semester(),r.requestId(),r.requestHash(),r.status().name(),r.token(),r.snapshot(),r.inputHash(),r.workbenchHash(),Timestamp.valueOf(r.expires()));
    }
    public boolean transition(Row r,Status next,String snapshot,String code,String message,Long job) {
        return jdbc.update("UPDATE schedule_optimization_preparation SET status=?,snapshot_json=?,error_code=?,error_message=?,result_job_id=?,updated_at=NOW(6) WHERE id=? AND revision=? AND run_token=? AND status=?",
                next.name(),snapshot,code,message,job,r.id(),r.revision(),r.token(),r.status().name())==1;
    }
    public void requireTransition(Row r,Status next,String snapshot,String code,String message,Long job) {
        if(!transition(r,next,snapshot,code,message,job))throw new BusinessException(4002,"优化状态已改变，请重新加载");
    }
    public void retireSession(long actor,String session){jdbc.update("UPDATE schedule_optimization_preparation SET status='STALE',updated_at=NOW(6) WHERE actor_id=? AND session_id=? AND status IN ('QUEUED','RUNNING','READY','NEEDS_INPUT')",actor,session);}
    public void invalidateSemester(long semester){jdbc.update("UPDATE schedule_optimization_preparation SET status='STALE',updated_at=NOW(6) WHERE semester_id=? AND status IN ('QUEUED','RUNNING','READY','NEEDS_INPUT')",semester);}
    public void interrupt(){jdbc.update("UPDATE schedule_optimization_preparation SET status='INTERRUPTED',updated_at=NOW(6),error_code='RESTART',error_message='服务重启，计算已中断，请重新准备' WHERE status IN ('QUEUED','RUNNING')");}
}
