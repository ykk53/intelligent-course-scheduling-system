-- Additive infrastructure only. Run against the explicitly selected database.
CREATE TABLE IF NOT EXISTS agent_conversation (
  actor_id BIGINT NOT NULL,
  session_id VARCHAR(64) COLLATE utf8mb4_bin NOT NULL,
  semester_code VARCHAR(20) NOT NULL DEFAULT '',
  state_json LONGTEXT NOT NULL,
  messages_json LONGTEXT NOT NULL,
  provider_conversation_id VARCHAR(200) NOT NULL DEFAULT '',
  version BIGINT NOT NULL DEFAULT 0,
  lease_token VARCHAR(36) NULL,
  lease_until DATETIME(6) NULL,
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (actor_id, session_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_trace (
  trace_id VARCHAR(36) NOT NULL PRIMARY KEY,
  actor_id BIGINT NOT NULL,
  session_id VARCHAR(64) NOT NULL,
  semester_code VARCHAR(20) NOT NULL DEFAULT '',
  operation VARCHAR(20) NOT NULL,
  outcome VARCHAR(20) NOT NULL,
  duration_ms BIGINT NOT NULL,
  details_json LONGTEXT NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  INDEX idx_agent_trace_owner (actor_id, session_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
