package com.icss.backend.modules.schedule.optimization;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Audit survives destructive lifecycle operations; authority never survives them. */
@Service
public class OptimizationLifecycleService {
    private final JdbcTemplate jdbc;
    public OptimizationLifecycleService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    @Transactional
    public void invalidate(long semester) {
        if(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='schedule_optimization_preparation'",Integer.class)==0)return;
        jdbc.update("UPDATE schedule_optimization_preparation SET status='STALE',updated_at=NOW(6),error_code='LIFECYCLE_CHANGED',error_message='课程或排课参与范围已变化，请重新准备' WHERE semester_id=? AND status IN ('QUEUED','RUNNING','READY','NEEDS_INPUT')",semester);
        jdbc.update("UPDATE agent_pending_action SET status='CANCELLED' WHERE semester_id=? AND status='PENDING' AND action_type IN (?,?)",semester,OptimizationContracts.TYPE,OptimizationContracts.UNDO);
        jdbc.update("UPDATE schedule_change_log SET status='INVALIDATED' WHERE semester_id=? AND status='APPLIED' AND action_type IN (?,?)",semester,OptimizationContracts.AUDIT_TYPE,OptimizationContracts.AUDIT_UNDO);
    }
}
