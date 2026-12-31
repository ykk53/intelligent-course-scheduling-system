-- Additive, opt-in migration. Run only on the explicitly selected database.
-- No old scripts, business rows, schedule_job columns or enums are changed.
CREATE TABLE IF NOT EXISTS schedule_optimization_preparation (
    id CHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    parent_revision BIGINT NULL,
    actor_id BIGINT NOT NULL,
    session_id VARCHAR(64) NOT NULL,
    semester_id BIGINT NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL,
    run_token CHAR(36) NOT NULL,
    snapshot_json JSON NOT NULL,
    input_fingerprint CHAR(64) NOT NULL,
    workbench_fingerprint CHAR(64) NOT NULL,
    result_job_id BIGINT NULL,
    error_code VARCHAR(40) NULL,
    error_message VARCHAR(1000) NULL,
    created_at DATETIME(6) NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    expires_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id, revision),
    UNIQUE KEY uk_optimization_request (actor_id, session_id, request_id),
    UNIQUE KEY uk_optimization_result (result_job_id),
    KEY idx_optimization_session (actor_id, session_id, created_at, revision),
    KEY idx_optimization_semester_status (semester_id, status),
    CONSTRAINT ck_optimization_status CHECK (status IN
      ('QUEUED','RUNNING','READY','NEEDS_INPUT','NO_CANDIDATE','FAILED','CANCELLED','STALE','APPLIED','INTERRUPTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- Deliberately no cascading foreign keys: B/W/C, requirements and receipts survive
-- course/job/plan cleanup. Server access always verifies actor, session and semester.
-- Rollback retains this table and optimization audit payloads. A compatibility guard
-- must reject optimization confirm/undo and writes based on optimization results;
-- the original pre-feature binary alone is not a compatible rollback binary.
