USE icss;

-- 1) semester table
CREATE TABLE IF NOT EXISTS semester (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  code VARCHAR(20) NOT NULL UNIQUE,
  name VARCHAR(100) NOT NULL,
  start_date DATE NOT NULL,
  end_date DATE NOT NULL,
  needs_schedule TINYINT NOT NULL DEFAULT 1,
  is_active TINYINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;

-- 2) course table upgrades
SET @col_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'semester_id'
);
SET @sql_col := IF(@col_exists = 0,
  'ALTER TABLE course ADD COLUMN semester_id BIGINT NOT NULL DEFAULT 1 AFTER course_code',
  'SELECT 1');
PREPARE stmt_col FROM @sql_col;
EXECUTE stmt_col;
DEALLOCATE PREPARE stmt_col;

SET @col_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'teacher_name'
);
SET @sql_col := IF(@col_exists = 0,
  'ALTER TABLE course ADD COLUMN teacher_name VARCHAR(100) NULL AFTER course_name',
  'SELECT 1');
PREPARE stmt_col FROM @sql_col;
EXECUTE stmt_col;
DEALLOCATE PREPARE stmt_col;

SET @col_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'class_group'
);
SET @sql_col := IF(@col_exists = 0,
  'ALTER TABLE course ADD COLUMN class_group VARCHAR(255) NULL AFTER teacher_name',
  'SELECT 1');
PREPARE stmt_col FROM @sql_col;
EXECUTE stmt_col;
DEALLOCATE PREPARE stmt_col;

SET @col_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'weeks_text'
);
SET @sql_col := IF(@col_exists = 0,
  'ALTER TABLE course ADD COLUMN weeks_text VARCHAR(100) NULL AFTER total_hours',
  'SELECT 1');
PREPARE stmt_col FROM @sql_col;
EXECUTE stmt_col;
DEALLOCATE PREPARE stmt_col;

SET @col_exists := (
  SELECT COUNT(1)
  FROM information_schema.columns
  WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'location'
);
SET @sql_col := IF(@col_exists = 0,
  'ALTER TABLE course ADD COLUMN location VARCHAR(100) NULL AFTER default_lesson_count',
  'SELECT 1');
PREPARE stmt_col FROM @sql_col;
EXECUTE stmt_col;
DEALLOCATE PREPARE stmt_col;

SET @idx_exists := (
  SELECT COUNT(1)
  FROM information_schema.statistics
  WHERE table_schema = DATABASE()
    AND table_name = 'course'
    AND index_name = 'idx_course_semester'
);
SET @sql_idx := IF(@idx_exists = 0,
  'ALTER TABLE course ADD INDEX idx_course_semester (semester_id)',
  'SELECT 1');
PREPARE stmt_idx FROM @sql_idx;
EXECUTE stmt_idx;
DEALLOCATE PREPARE stmt_idx;

SET @fk_exists := (
  SELECT COUNT(1)
  FROM information_schema.table_constraints
  WHERE table_schema = DATABASE()
    AND table_name = 'course'
    AND constraint_type = 'FOREIGN KEY'
    AND constraint_name = 'fk_course_semester'
);
SET @sql_fk := IF(@fk_exists = 0,
  'ALTER TABLE course ADD CONSTRAINT fk_course_semester FOREIGN KEY (semester_id) REFERENCES semester(id)',
  'SELECT 1');
PREPARE stmt_fk FROM @sql_fk;
EXECUTE stmt_fk;
DEALLOCATE PREPARE stmt_fk;

-- 3) course_class_group table
CREATE TABLE IF NOT EXISTS course_class_group (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  course_id BIGINT NOT NULL,
  class_group VARCHAR(100) NOT NULL,
  UNIQUE KEY uk_course_class_group (course_id, class_group),
  INDEX idx_ccg_class_group (class_group),
  CONSTRAINT fk_ccg_course FOREIGN KEY (course_id) REFERENCES course(id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- 4) manual_schedule_entry table
CREATE TABLE IF NOT EXISTS manual_schedule_entry (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  course_id BIGINT NOT NULL,
  class_name VARCHAR(100) NOT NULL,
  day VARCHAR(20) NOT NULL,
  start_unit TINYINT NOT NULL,
  span_units TINYINT NOT NULL,
  sort_order INT NOT NULL DEFAULT 0,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_manual_schedule_semester (semester_id),
  INDEX idx_manual_schedule_course (course_id),
  CONSTRAINT fk_manual_schedule_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_manual_schedule_course FOREIGN KEY (course_id) REFERENCES course(id)
) ENGINE=InnoDB;
