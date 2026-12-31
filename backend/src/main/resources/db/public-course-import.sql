-- Manual schema patch; not auto-run.
-- Versioned copy in the backend repo; mirror at project/database/schema_migration_public_course_2026_11_25.sql.
-- Apply before starting the public-course backend. Existing courses retain NULL source fields.
CREATE TABLE IF NOT EXISTS public_course_import (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  semester_id BIGINT NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  file_hash CHAR(64) NOT NULL,
  created_at DATETIME NOT NULL,
  rules_json JSON NOT NULL,
  class_names_json JSON NOT NULL,
  UNIQUE KEY uk_public_course_semester (semester_id),
  CONSTRAINT fk_public_course_semester FOREIGN KEY (semester_id) REFERENCES semester(id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Repeatable on MySQL 8: guard each additive column via information_schema.
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='course' AND column_name='public_import_id')=0,
 'ALTER TABLE course ADD COLUMN public_import_id BIGINT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='course' AND column_name='public_day')=0,
 'ALTER TABLE course ADD COLUMN public_day INT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
SET @sql = IF((SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='course' AND column_name='public_start_unit')=0,
 'ALTER TABLE course ADD COLUMN public_start_unit INT NULL', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
