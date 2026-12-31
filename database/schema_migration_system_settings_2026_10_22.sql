-- Apply after data.sql and schema_migration_timefold_2026_05_12.sql.
-- MySQL 8; rerunning preserves settings, snapshots and existing timeslot IDs.
USE icss;
CREATE TABLE IF NOT EXISTS sys_schedule_settings (
  id BIGINT PRIMARY KEY,
  morning_periods TINYINT NOT NULL DEFAULT 4,
  afternoon_periods TINYINT NOT NULL DEFAULT 4,
  evening_periods TINYINT NOT NULL DEFAULT 4,
  allow_course_overlap BOOLEAN NOT NULL DEFAULT FALSE,
  allow_cross_period BOOLEAN NOT NULL DEFAULT FALSE,
  version BIGINT NOT NULL DEFAULT 0,
  updated_by BIGINT NULL,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  CONSTRAINT ck_settings_singleton CHECK (id = 1),
  CONSTRAINT ck_settings_morning CHECK (morning_periods BETWEEN 1 AND 6),
  CONSTRAINT ck_settings_afternoon CHECK (afternoon_periods BETWEEN 1 AND 6),
  CONSTRAINT ck_settings_evening CHECK (evening_periods BETWEEN 1 AND 6)
) ENGINE=InnoDB;
INSERT INTO sys_schedule_settings (id) VALUES (1) ON DUPLICATE KEY UPDATE id = id;

SET @icss_settings_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'semester' AND column_name = 'schedule_rules_json'), 'SELECT 1', 'ALTER TABLE semester ADD COLUMN schedule_rules_json JSON NULL');
PREPARE icss_settings_stmt FROM @icss_settings_ddl;
EXECUTE icss_settings_stmt;
DEALLOCATE PREPARE icss_settings_stmt;

SET @icss_settings_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'semester' AND column_name = 'schedule_source_task_id'), 'SELECT 1', 'ALTER TABLE semester ADD COLUMN schedule_source_task_id VARCHAR(40) NULL');
PREPARE icss_settings_stmt FROM @icss_settings_ddl;
EXECUTE icss_settings_stmt;
DEALLOCATE PREPARE icss_settings_stmt;

SET @icss_settings_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'schedule_job' AND column_name = 'rules_snapshot_json'), 'SELECT 1', 'ALTER TABLE schedule_job ADD COLUMN rules_snapshot_json JSON NULL');
PREPARE icss_settings_stmt FROM @icss_settings_ddl;
EXECUTE icss_settings_stmt;
DEALLOCATE PREPARE icss_settings_stmt;

SET @icss_settings_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'manual_schedule_entry' AND column_name = 'room_name'), 'SELECT 1', 'ALTER TABLE manual_schedule_entry ADD COLUMN room_name VARCHAR(100) NULL');
PREPARE icss_settings_stmt FROM @icss_settings_ddl;
EXECUTE icss_settings_stmt;
DEALLOCATE PREPARE icss_settings_stmt;

-- These times are optional metadata; scheduling uses ordinal period numbers.
ALTER TABLE timeslot MODIFY COLUMN start_time TIME NULL, MODIFY COLUMN end_time TIME NULL;
INSERT INTO timeslot (day_of_week, period_number, start_time, end_time) VALUES
(1,1,NULL,NULL),
(1,2,NULL,NULL),
(1,3,NULL,NULL),
(1,4,NULL,NULL),
(1,5,NULL,NULL),
(1,6,NULL,NULL),
(1,7,NULL,NULL),
(1,8,NULL,NULL),
(1,9,NULL,NULL),
(1,10,NULL,NULL),
(1,11,NULL,NULL),
(1,12,NULL,NULL),
(1,13,NULL,NULL),
(1,14,NULL,NULL),
(1,15,NULL,NULL),
(1,16,NULL,NULL),
(1,17,NULL,NULL),
(1,18,NULL,NULL),
(2,1,NULL,NULL),
(2,2,NULL,NULL),
(2,3,NULL,NULL),
(2,4,NULL,NULL),
(2,5,NULL,NULL),
(2,6,NULL,NULL),
(2,7,NULL,NULL),
(2,8,NULL,NULL),
(2,9,NULL,NULL),
(2,10,NULL,NULL),
(2,11,NULL,NULL),
(2,12,NULL,NULL),
(2,13,NULL,NULL),
(2,14,NULL,NULL),
(2,15,NULL,NULL),
(2,16,NULL,NULL),
(2,17,NULL,NULL),
(2,18,NULL,NULL),
(3,1,NULL,NULL),
(3,2,NULL,NULL),
(3,3,NULL,NULL),
(3,4,NULL,NULL),
(3,5,NULL,NULL),
(3,6,NULL,NULL),
(3,7,NULL,NULL),
(3,8,NULL,NULL),
(3,9,NULL,NULL),
(3,10,NULL,NULL),
(3,11,NULL,NULL),
(3,12,NULL,NULL),
(3,13,NULL,NULL),
(3,14,NULL,NULL),
(3,15,NULL,NULL),
(3,16,NULL,NULL),
(3,17,NULL,NULL),
(3,18,NULL,NULL),
(4,1,NULL,NULL),
(4,2,NULL,NULL),
(4,3,NULL,NULL),
(4,4,NULL,NULL),
(4,5,NULL,NULL),
(4,6,NULL,NULL),
(4,7,NULL,NULL),
(4,8,NULL,NULL),
(4,9,NULL,NULL),
(4,10,NULL,NULL),
(4,11,NULL,NULL),
(4,12,NULL,NULL),
(4,13,NULL,NULL),
(4,14,NULL,NULL),
(4,15,NULL,NULL),
(4,16,NULL,NULL),
(4,17,NULL,NULL),
(4,18,NULL,NULL),
(5,1,NULL,NULL),
(5,2,NULL,NULL),
(5,3,NULL,NULL),
(5,4,NULL,NULL),
(5,5,NULL,NULL),
(5,6,NULL,NULL),
(5,7,NULL,NULL),
(5,8,NULL,NULL),
(5,9,NULL,NULL),
(5,10,NULL,NULL),
(5,11,NULL,NULL),
(5,12,NULL,NULL),
(5,13,NULL,NULL),
(5,14,NULL,NULL),
(5,15,NULL,NULL),
(5,16,NULL,NULL),
(5,17,NULL,NULL),
(5,18,NULL,NULL)
ON DUPLICATE KEY UPDATE id = id;
