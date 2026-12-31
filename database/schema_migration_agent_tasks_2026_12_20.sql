-- Apply after schedule_optimization, agent_pending_action and current scheduling migrations.
-- No existing table is modified. Disable agent.tasks.enabled before rollback, retain all audit rows.
CREATE TABLE IF NOT EXISTS agent_task (
    id CHAR(36) PRIMARY KEY,
    actor_id BIGINT NOT NULL,
    semester_id BIGINT NOT NULL,
    create_key CHAR(36) NOT NULL,
    create_hash CHAR(64) NOT NULL,
    revision BIGINT NOT NULL,
    sequence_no BIGINT NOT NULL,
    state VARCHAR(24) NOT NULL,
    run_token CHAR(36),
    task_json JSON NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    UNIQUE KEY uk_agent_task_create(actor_id,create_key),
    KEY ix_agent_task_list(actor_id,semester_id,updated_at),
    KEY ix_agent_task_run(state)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_event (
    task_id CHAR(36) NOT NULL,
    sequence_no BIGINT NOT NULL,
    revision BIGINT NOT NULL,
    event_type VARCHAR(48) NOT NULL,
    summary TEXT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY(task_id,sequence_no),
    FOREIGN KEY (task_id) REFERENCES agent_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_task_command (
    task_id CHAR(36) NOT NULL,
    request_id CHAR(36) NOT NULL,
    request_hash CHAR(64) NOT NULL,
    revision BIGINT NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY(task_id,request_id),
    FOREIGN KEY (task_id) REFERENCES agent_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- The snapshot contains only the frozen solver input and server-validated result.
CREATE TABLE IF NOT EXISTS agent_task_artifact (
    task_id CHAR(36) NOT NULL,
    revision BIGINT NOT NULL,
    baseline CHAR(64) NOT NULL,
    snapshot_json JSON NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY(task_id,revision),
    FOREIGN KEY (task_id) REFERENCES agent_task(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Only explicit account defaults. Do not derive these values from conversations.
CREATE TABLE IF NOT EXISTS agent_task_preference (
    actor_id BIGINT PRIMARY KEY,
    collaboration VARCHAR(12) NOT NULL,
    trial_text VARCHAR(500) NOT NULL,
    updated_at DATETIME(6) NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
