-- Manual schema patch; not auto-run.
-- Versioned copy in the backend repo; mirror at project/database/schema_migration_task_time_import_2026_11_26.sql.
-- Apply after public-course-import.sql, before starting the new backend.
-- Independent task-file placements; does not require the archived mixed-import patches.
-- Existing public courses remain locked; existing ordinary courses are unchanged.
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='course' AND column_name='task_time_text')=0,
 'ALTER TABLE course ADD COLUMN task_time_text TEXT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='course' AND column_name='task_hour_type')=0,
 'ALTER TABLE course ADD COLUMN task_hour_type VARCHAR(20) NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='course' AND column_name='import_position_locked')=0,
 'ALTER TABLE course ADD COLUMN import_position_locked TINYINT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
