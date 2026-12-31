-- MySQL 8. Additive only. Install on the primary before enabling library or cluster.
CREATE TABLE IF NOT EXISTS agent_work_lease (
  kind VARCHAR(12) NOT NULL,
  job_id CHAR(36) NOT NULL,
  attempt VARCHAR(64) NOT NULL,
  holder CHAR(36) NOT NULL,
  valid_until DATETIME(6) NOT NULL,
  PRIMARY KEY (kind,job_id),
  KEY ix_agent_lease_expiry(valid_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_policy_version (
  document_id CHAR(36) NOT NULL,
  revision INT NOT NULL,
  semester_id BIGINT NOT NULL,
  title VARCHAR(160) NOT NULL,
  source_ref VARCHAR(512) NOT NULL,
  body TEXT NOT NULL,
  retired BOOLEAN NOT NULL,
  actor_id BIGINT NOT NULL,
  request_id CHAR(36) NOT NULL,
  content_hash CHAR(64) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY(document_id,revision),
  UNIQUE KEY uq_agent_policy_request(actor_id, request_id),
  KEY ix_agent_policy_term(semester_id,document_id,revision)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS agent_policy_preview (
  preview_id CHAR(36) PRIMARY KEY,
  actor_id BIGINT NOT NULL,
  content_hash CHAR(64) NOT NULL,
  expires_at DATETIME(6) NOT NULL,
  INDEX ix_policy_expiry(expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
