package com.icss.backend.modules.agent.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.*;

@Repository
public class AgentPendingActionRepository {
    private final JdbcTemplate jdbc;
    private final jakarta.persistence.EntityManager entityManager;
    public AgentPendingActionRepository(JdbcTemplate jdbc,jakarta.persistence.EntityManager entityManager) { this.jdbc = jdbc;this.entityManager=entityManager; }

    public Map<String,Object> verifyLessonChange(Map<?,?> payload) {
        entityManager.flush();
        var rows=jdbc.queryForList("SELECT l.timeslot_id,l.span_units,t.id task_id,t.course_id,t.semester_id,ts.day_of_week,ts.period_number FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id JOIN timeslot ts ON ts.id=l.timeslot_id WHERE l.id=?",payload.get("lessonId"));
        if(rows.size()!=1 || ((Number)rows.get(0).get("timeslot_id")).longValue()!=((Number)payload.get("targetTimeslotId")).longValue())throw verificationFailed();
        Map<String,Object> row=rows.get(0);String[] days={"","周一","周二","周三","周四","周五","周六","周日"};
        long manual=jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND course_id=?",Long.class,row.get("semester_id"),row.get("course_id"));
        if(manual>0 && jdbc.queryForObject("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=? AND course_id=? AND day=? AND start_unit=?",Long.class,row.get("semester_id"),row.get("course_id"),days[((Number)row.get("day_of_week")).intValue()],row.get("period_number"))==0)throw verificationFailed();
        long published=jdbc.queryForObject("SELECT COUNT(*) FROM schedule_plan_item i JOIN schedule_plan p ON p.id=i.plan_id WHERE p.is_latest=1 AND p.semester_id=? AND i.teaching_task_id=?",Long.class,row.get("semester_id"),row.get("task_id"));
        if(published>0 && jdbc.queryForObject("SELECT COUNT(*) FROM schedule_plan_item i JOIN schedule_plan p ON p.id=i.plan_id WHERE p.is_latest=1 AND p.semester_id=? AND i.teaching_task_id=? AND i.day_of_week=? AND i.start_unit=?",Long.class,row.get("semester_id"),row.get("task_id"),row.get("day_of_week"),row.get("period_number"))==0)throw verificationFailed();
        return Map.of("status","verified","lessonId",payload.get("lessonId"),"actualTimeslotId",row.get("timeslot_id"),"day",row.get("day_of_week"),"period",row.get("period_number"),"manualChecked",manual>0,"publishedChecked",published>0);
    }
    private com.icss.backend.common.exception.BusinessException verificationFailed(){return new com.icss.backend.common.exception.BusinessException(5004,"执行结果复核失败，已回滚本次调课");}

    public record Pending(String id, long actor, String session, long semester, String action,
                          String snapshot, String status, LocalDateTime expires, String result) { }

    public void insert(Pending p, String type) {
        jdbc.update("INSERT INTO agent_pending_action (id,actor_id,session_id,semester_id,action_type,action_json,snapshot_hash,status,created_at,expires_at) VALUES (?,?,?,?,?,?,?,'PENDING',?,?)",
                p.id(), p.actor(), p.session(), p.semester(), type, p.action(), p.snapshot(), Timestamp.valueOf(LocalDateTime.now()), Timestamp.valueOf(p.expires()));
    }

    public Optional<Pending> find(String id, boolean lock) {
        return jdbc.query("SELECT * FROM agent_pending_action WHERE id=?" + (lock ? " FOR UPDATE" : ""), (r, n) ->
                new Pending(r.getString("id"),r.getLong("actor_id"),r.getString("session_id"),r.getLong("semester_id"),r.getString("action_json"),r.getString("snapshot_hash"),r.getString("status"),r.getTimestamp("expires_at").toLocalDateTime(),r.getString("result_json")), id).stream().findFirst();
    }

    public Optional<Pending> latest(long actor, String session) {
        List<String> ids=jdbc.queryForList("SELECT id FROM agent_pending_action WHERE actor_id=? AND session_id=? AND status='PENDING' ORDER BY created_at DESC,id DESC LIMIT 1",String.class,actor,session);
        return ids.isEmpty() ? Optional.empty() : find(ids.get(0),false);
    }

    public void invalidate(long actor, String session) {
        jdbc.update("UPDATE agent_pending_action SET status='CANCELLED' WHERE actor_id=? AND session_id=? AND status='PENDING'", actor, session);
    }

    public void finish(String id, String status, String result) {
        jdbc.update("UPDATE agent_pending_action SET status=?,result_json=? WHERE id=?", status, result, id);
    }

    public boolean solving(long semester) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM schedule_job WHERE semester_id=? AND status IN ('pending','running')",Integer.class,semester)>0;
    }

    public String snapshot(long semester) {
        // All timetable writers serialize on the semester row. Include rules, tasks,
        // placements, drafts and resources so a preview cannot outlive its facts.
        List<String> sql = List.of(
                "SELECT * FROM semester WHERE id=?",
                "SELECT l.* FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id WHERE t.semester_id=? ORDER BY l.id",
                "SELECT * FROM teaching_task WHERE semester_id=? ORDER BY id",
                "SELECT DISTINCT r.* FROM teacher r JOIN teaching_task t ON t.teacher_id=r.id WHERE t.semester_id=? ORDER BY r.id",
                "SELECT * FROM course WHERE semester_id=? ORDER BY id",
                "SELECT * FROM manual_schedule_entry WHERE semester_id=? ORDER BY id",
                "SELECT * FROM schedule_draft WHERE semester_id=? ORDER BY id",
                "SELECT * FROM class_group WHERE semester_id=? ORDER BY id",
                "SELECT * FROM teacher_preference WHERE semester_id=? ORDER BY id",
                "SELECT id,status FROM schedule_job WHERE semester_id=? ORDER BY id",
                "SELECT x.* FROM teaching_task_class x JOIN teaching_task t ON t.id=x.teaching_task_id WHERE t.semester_id=? ORDER BY x.id",
                "SELECT x.* FROM course_class_group x JOIN course c ON c.id=x.course_id WHERE c.semester_id=? ORDER BY x.id",
                "SELECT * FROM timeslot WHERE ? IS NOT NULL ORDER BY id",
                "SELECT * FROM sys_schedule_settings WHERE ? IS NOT NULL ORDER BY id");
        StringBuilder canonical = new StringBuilder();
        for (String query : sql) {
            canonical.append(query).append('\n');
            for (Map<String,Object> row : jdbc.queryForList(query, semester)) {
                new TreeMap<>(row).forEach((key,value) -> {
                    String v = Objects.toString(value, "<NULL>");
                    canonical.append(key.length()).append(':').append(key).append(v.length()).append(':').append(v);
                });
                canonical.append('\n');
            }
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
