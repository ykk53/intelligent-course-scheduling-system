-- Apply after schema_migration_agent_tasks_2026_12_20.sql. No file bytes or credentials.
CREATE TABLE IF NOT EXISTS agent_operation (
    id CHAR(36) PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    semester_code VARCHAR(20) NOT NULL,
    action_name VARCHAR(40) NOT NULL,
    status VARCHAR(16) NOT NULL,
    baseline CHAR(64) NOT NULL,
    digest CHAR(64) NOT NULL,
    payload LONGTEXT NULL,
    preview LONGTEXT NOT NULL,
    receipt LONGTEXT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    expires_at DATETIME(6) NOT NULL,
    decided_at DATETIME(6) NULL,
    UNIQUE KEY uq_agent_operation_request(actor_id, request_id),
    INDEX ix_agent_operation_recent(actor_id,semester_code,created_at),
    INDEX ix_agent_operation_expiry(status,expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
