-- Compatibility-only additions. Execute against an explicitly verified database.
-- Existing services can still read old jobs. Keep the new feature disabled during rollback.
CREATE TABLE IF NOT EXISTS schedule_requirement_preparation (
    id CHAR(36) NOT NULL,
    actor_id BIGINT NOT NULL,
    semester_id BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    status VARCHAR(20) NOT NULL,
    snapshot_json JSON NOT NULL,
    input_fingerprint CHAR(64) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    request_id CHAR(36) NULL,
    request_fingerprint CHAR(64) NULL,
    confirmed_revision BIGINT NULL,
    task_id VARCHAR(40) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_requirement_actor_request (actor_id, request_id),
    UNIQUE KEY uk_requirement_task (task_id),
    KEY idx_requirement_semester_status (semester_id, status),
    KEY idx_requirement_retention (status, updated_at),
    CONSTRAINT fk_requirement_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
    CONSTRAINT ck_requirement_status CHECK (status IN ('NEEDS_INPUT','READY','CONSUMED','CANCELLED','EXPIRED','INVALIDATED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

SET @requirement_column_exists = (SELECT COUNT(*) FROM information_schema.COLUMNS
    WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='schedule_job' AND COLUMN_NAME='requirement_preparation_id');
SET @requirement_ddl = IF(@requirement_column_exists=0,
    'ALTER TABLE schedule_job ADD COLUMN requirement_preparation_id CHAR(36) NULL', 'SELECT 1');
PREPARE requirement_stmt FROM @requirement_ddl;
EXECUTE requirement_stmt;
DEALLOCATE PREPARE requirement_stmt;

-- Rollback keeps both additions for audit and disables new prepares/consumption.
-- Do not drop consumed snapshots or restart old services while new solves are running.
