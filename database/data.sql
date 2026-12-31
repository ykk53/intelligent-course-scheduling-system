CREATE DATABASE IF NOT EXISTS icss
  DEFAULT CHARACTER SET utf8mb4
  DEFAULT COLLATE utf8mb4_0900_ai_ci;
USE icss;

CREATE TABLE sys_user (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  username VARCHAR(64) NOT NULL UNIQUE,
  password_hash VARCHAR(255) NOT NULL,
  display_name VARCHAR(100) NOT NULL,
  is_enabled TINYINT NOT NULL DEFAULT 1,
  last_login_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB;

CREATE TABLE sys_role (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  role_code VARCHAR(50) NOT NULL UNIQUE,
  role_name VARCHAR(100) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE sys_user_role (
  user_id BIGINT NOT NULL,
  role_id BIGINT NOT NULL,
  PRIMARY KEY (user_id, role_id),
  CONSTRAINT fk_user_role_user FOREIGN KEY (user_id) REFERENCES sys_user(id),
  CONSTRAINT fk_user_role_role FOREIGN KEY (role_id) REFERENCES sys_role(id)
) ENGINE=InnoDB;

CREATE TABLE semester (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  code VARCHAR(20) NOT NULL UNIQUE,
  name VARCHAR(100) NOT NULL,
  start_date DATE NOT NULL,
  end_date DATE NOT NULL,
  needs_schedule TINYINT NOT NULL DEFAULT 1,
  is_active TINYINT NOT NULL DEFAULT 0
) ENGINE=InnoDB;

CREATE TABLE major (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  code VARCHAR(30) NOT NULL UNIQUE,
  name VARCHAR(100) NOT NULL
) ENGINE=InnoDB;

CREATE TABLE class_group (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  major_id BIGINT NULL,
  class_code VARCHAR(50) NOT NULL,
  class_name VARCHAR(100) NOT NULL,
  grade_year SMALLINT NULL,
  student_count INT NULL,
  UNIQUE KEY uk_class_semester (semester_id, class_code),
  CONSTRAINT fk_class_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_class_major FOREIGN KEY (major_id) REFERENCES major(id)
) ENGINE=InnoDB;

CREATE TABLE teacher (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  teacher_no VARCHAR(50) NULL UNIQUE,
  name VARCHAR(100) NOT NULL,
  title VARCHAR(50) NULL,
  is_active TINYINT NOT NULL DEFAULT 1,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB;

CREATE TABLE classroom (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  room_code VARCHAR(50) NOT NULL UNIQUE,
  room_name VARCHAR(100) NOT NULL,
  building VARCHAR(100) NULL,
  capacity INT NOT NULL,
  room_type VARCHAR(50) NULL,
  is_active TINYINT NOT NULL DEFAULT 1
) ENGINE=InnoDB;

CREATE TABLE course (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  course_code VARCHAR(50) NULL UNIQUE,
  semester_id BIGINT NOT NULL,
  course_name VARCHAR(200) NOT NULL,
  teacher_name VARCHAR(100) NULL,
  class_group VARCHAR(255) NULL,
  total_hours INT NOT NULL,
  weeks_text VARCHAR(100) NULL,
  default_lesson_count TINYINT NULL,
  location VARCHAR(100) NULL,
  is_active TINYINT NOT NULL DEFAULT 1
  ,
  INDEX idx_course_semester (semester_id),
  CONSTRAINT fk_course_semester FOREIGN KEY (semester_id) REFERENCES semester(id)
) ENGINE=InnoDB;

CREATE TABLE course_class_group (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  course_id BIGINT NOT NULL,
  class_group VARCHAR(100) NOT NULL,
  UNIQUE KEY uk_course_class_group (course_id, class_group),
  INDEX idx_ccg_class_group (class_group),
  CONSTRAINT fk_ccg_course FOREIGN KEY (course_id) REFERENCES course(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE teaching_task (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  course_id BIGINT NOT NULL,
  teacher_id BIGINT NOT NULL,
  weeks_text VARCHAR(100) NULL,
  required_room_type VARCHAR(50) NULL,
  preferred_building VARCHAR(100) NULL,
  remark VARCHAR(500) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_task_semester (semester_id),
  INDEX idx_task_teacher (teacher_id),
  CONSTRAINT fk_task_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_task_course FOREIGN KEY (course_id) REFERENCES course(id),
  CONSTRAINT fk_task_teacher FOREIGN KEY (teacher_id) REFERENCES teacher(id)
) ENGINE=InnoDB;

CREATE TABLE teaching_task_class (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  teaching_task_id BIGINT NOT NULL,
  class_group_id BIGINT NOT NULL,
  UNIQUE KEY uk_task_class (teaching_task_id, class_group_id),
  INDEX idx_ttc_class (class_group_id),
  CONSTRAINT fk_ttc_task FOREIGN KEY (teaching_task_id) REFERENCES teaching_task(id) ON DELETE CASCADE,
  CONSTRAINT fk_ttc_class FOREIGN KEY (class_group_id) REFERENCES class_group(id)
) ENGINE=InnoDB;

CREATE TABLE teacher_preference (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  teacher_id BIGINT NOT NULL,
  day_of_week TINYINT NOT NULL,
  period_label VARCHAR(20) NOT NULL,
  preference_level TINYINT NOT NULL,
  UNIQUE KEY uk_pref (semester_id, teacher_id, day_of_week, period_label),
  CONSTRAINT fk_pref_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_pref_teacher FOREIGN KEY (teacher_id) REFERENCES teacher(id)
) ENGINE=InnoDB;

CREATE TABLE schedule_job (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  created_by BIGINT NOT NULL,
  status ENUM('pending','running','completed','failed') NOT NULL DEFAULT 'pending',
  constraints_json JSON NULL,
  date_range_start DATE NULL,
  date_range_end DATE NULL,
  classrooms_json JSON NULL,
  special_requirements TEXT NULL,
  result_summary_json JSON NULL,
  error_message VARCHAR(1000) NULL,
  started_at DATETIME NULL,
  finished_at DATETIME NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_job_semester (semester_id),
  INDEX idx_job_status (status),
  CONSTRAINT fk_job_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_job_user FOREIGN KEY (created_by) REFERENCES sys_user(id)
) ENGINE=InnoDB;

CREATE TABLE schedule_plan (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  plan_name VARCHAR(100) NOT NULL,
  version_no INT NOT NULL DEFAULT 1,
  source_job_id BIGINT NULL,
  status ENUM('draft','published','archived') NOT NULL DEFAULT 'draft',
  is_latest TINYINT NOT NULL DEFAULT 1,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_plan_version (semester_id, version_no),
  INDEX idx_plan_semester_latest (semester_id, is_latest),
  CONSTRAINT fk_plan_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_plan_job FOREIGN KEY (source_job_id) REFERENCES schedule_job(id),
  CONSTRAINT fk_plan_user FOREIGN KEY (created_by) REFERENCES sys_user(id)
) ENGINE=InnoDB;

CREATE TABLE schedule_plan_item (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  plan_id BIGINT NOT NULL,
  teaching_task_id BIGINT NOT NULL,
  class_group_id BIGINT NOT NULL,
  teacher_id BIGINT NOT NULL,
  classroom_id BIGINT NULL,
  day_of_week TINYINT NOT NULL,
  start_unit TINYINT NOT NULL,
  span_units TINYINT NOT NULL,
  weeks_text VARCHAR(100) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_item_plan_class (plan_id, class_group_id),
  INDEX idx_item_plan_teacher (plan_id, teacher_id),
  INDEX idx_item_plan_room (plan_id, classroom_id),
  CONSTRAINT fk_item_plan FOREIGN KEY (plan_id) REFERENCES schedule_plan(id) ON DELETE CASCADE,
  CONSTRAINT fk_item_task FOREIGN KEY (teaching_task_id) REFERENCES teaching_task(id),
  CONSTRAINT fk_item_class FOREIGN KEY (class_group_id) REFERENCES class_group(id),
  CONSTRAINT fk_item_teacher FOREIGN KEY (teacher_id) REFERENCES teacher(id),
  CONSTRAINT fk_item_room FOREIGN KEY (classroom_id) REFERENCES classroom(id)
) ENGINE=InnoDB;

CREATE TABLE import_batch (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  uploaded_by BIGINT NOT NULL,
  file_name VARCHAR(255) NOT NULL,
  file_path VARCHAR(500) NULL,
  status ENUM('uploaded','parsed','validated','failed') NOT NULL DEFAULT 'uploaded',
  total_rows INT NOT NULL DEFAULT 0,
  success_rows INT NOT NULL DEFAULT 0,
  failed_rows INT NOT NULL DEFAULT 0,
  error_message VARCHAR(1000) NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_import_semester (semester_id),
  CONSTRAINT fk_import_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_import_user FOREIGN KEY (uploaded_by) REFERENCES sys_user(id)
) ENGINE=InnoDB;

CREATE TABLE import_batch_row (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  batch_id BIGINT NOT NULL,
  row_no INT NOT NULL,
  raw_json JSON NOT NULL,
  parse_status ENUM('ok','error') NOT NULL DEFAULT 'ok',
  error_message VARCHAR(500) NULL,
  CONSTRAINT fk_import_row_batch FOREIGN KEY (batch_id) REFERENCES import_batch(id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE export_record (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  plan_id BIGINT NOT NULL,
  class_group_id BIGINT NOT NULL,
  export_type ENUM('pdf','excel') NOT NULL DEFAULT 'pdf',
  file_url VARCHAR(500) NULL,
  created_by BIGINT NOT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_export_semester (semester_id),
  CONSTRAINT fk_export_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_export_plan FOREIGN KEY (plan_id) REFERENCES schedule_plan(id),
  CONSTRAINT fk_export_class FOREIGN KEY (class_group_id) REFERENCES class_group(id),
  CONSTRAINT fk_export_user FOREIGN KEY (created_by) REFERENCES sys_user(id)
) ENGINE=InnoDB;

CREATE TABLE manual_schedule_entry (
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

CREATE TABLE historical_timetable_file (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  semester_id BIGINT NOT NULL,
  source_file_name VARCHAR(255) NOT NULL,
  source_file_path VARCHAR(500) NULL,
  import_status ENUM('uploaded','parsed','imported','failed') NOT NULL DEFAULT 'uploaded',
  total_rows INT NOT NULL DEFAULT 0,
  success_rows INT NOT NULL DEFAULT 0,
  failed_rows INT NOT NULL DEFAULT 0,
  error_message VARCHAR(1000) NULL,
  uploaded_by BIGINT NULL,
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  INDEX idx_hist_file_semester (semester_id),
  CONSTRAINT fk_hist_file_semester FOREIGN KEY (semester_id) REFERENCES semester(id),
  CONSTRAINT fk_hist_file_user FOREIGN KEY (uploaded_by) REFERENCES sys_user(id)
) ENGINE=InnoDB;

CREATE TABLE historical_timetable_entry (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  file_id BIGINT NOT NULL,
  semester_id BIGINT NOT NULL,
  class_group VARCHAR(100) NOT NULL,
  course_name VARCHAR(200) NOT NULL,
  teacher_name VARCHAR(100) NULL,
  weeks_text VARCHAR(100) NULL,
  day_of_week TINYINT NOT NULL COMMENT '1=Mon ... 7=Sun',
  start_unit TINYINT NOT NULL COMMENT 'Start lesson index, e.g. 1/3/5/7',
  span_units TINYINT NOT NULL DEFAULT 2 COMMENT 'Consecutive lesson count',
  location VARCHAR(100) NULL,
  raw_text VARCHAR(500) NULL COMMENT 'Raw cell text from Excel',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_hist_entry_file (file_id),
  INDEX idx_hist_entry_semester_class (semester_id, class_group),
  INDEX idx_hist_entry_semester_teacher (semester_id, teacher_name),
  CONSTRAINT fk_hist_entry_file FOREIGN KEY (file_id) REFERENCES historical_timetable_file(id) ON DELETE CASCADE,
  CONSTRAINT fk_hist_entry_semester FOREIGN KEY (semester_id) REFERENCES semester(id)
) ENGINE=InnoDB;



INSERT INTO sys_role(role_code, role_name) VALUES ('ADMIN', '管理员'), ('USER', '普通用户');
