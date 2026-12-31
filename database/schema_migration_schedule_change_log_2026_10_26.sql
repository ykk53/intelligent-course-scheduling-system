USE icss;

-- Persistent audit trail for confirmed live timetable changes. Idempotent.
CREATE TABLE IF NOT EXISTS schedule_change_log (
    id BIGINT NOT NULL AUTO_INCREMENT,
    semester_id BIGINT NOT NULL,
    actor_id BIGINT NOT NULL,
    actor_name VARCHAR(100) NULL,
    action_type VARCHAR(20) NOT NULL,
    summary VARCHAR(1000) NOT NULL,
    payload_json JSON NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'APPLIED',
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    undone_at DATETIME(6) NULL,
    undone_by BIGINT NULL,
    PRIMARY KEY (id),
    KEY idx_change_semester_actor (semester_id, actor_id, id),
    KEY idx_change_semester (semester_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- Rollback:
-- DROP TABLE schedule_change_log;
