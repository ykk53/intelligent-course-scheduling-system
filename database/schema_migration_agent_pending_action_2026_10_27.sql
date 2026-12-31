-- Additive migration. Existing timetable and audit rows are untouched.
USE icss;
CREATE TABLE IF NOT EXISTS agent_pending_action (
    id CHAR(36) NOT NULL PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    session_id VARCHAR(200) NOT NULL,
    semester_id BIGINT NOT NULL,
    action_type VARCHAR(40) NOT NULL,
    action_json JSON NOT NULL,
    snapshot_hash CHAR(64) NOT NULL,
    status VARCHAR(16) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    result_json JSON NULL,
    INDEX idx_agent_action_session (actor_id, session_id, status),
    INDEX idx_agent_action_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
