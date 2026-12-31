USE icss;

-- Additive migration. Old source teaching classes cannot safely be reconstructed from generated codes.
-- Existing rows keep NULL metadata and remain independent until their source Excel is imported again.
-- Idempotent: safe to run on databases where some or all columns already exist.

DROP PROCEDURE IF EXISTS add_course_theory_lab_columns;

DELIMITER $$
CREATE PROCEDURE add_course_theory_lab_columns()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'course'
          AND column_name = 'subject_code'
    ) THEN
        ALTER TABLE course
            ADD COLUMN subject_code VARCHAR(100) NULL COMMENT 'Excel原始课程代码';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'course'
          AND column_name = 'teaching_class'
    ) THEN
        ALTER TABLE course
            ADD COLUMN teaching_class VARCHAR(255) NULL COMMENT 'Excel原始教学班，末尾A表示实验';
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE()
          AND table_name = 'course'
          AND column_name = 'theory_lab_bound'
    ) THEN
        ALTER TABLE course
            ADD COLUMN theory_lab_bound TINYINT(1) NOT NULL DEFAULT 0 COMMENT '理论实验超过3节时的手动绑定选择';
    END IF;
END$$
DELIMITER ;

CALL add_course_theory_lab_columns();
DROP PROCEDURE add_course_theory_lab_columns;

-- Rollback (only after reverting the application):
-- ALTER TABLE course DROP COLUMN subject_code, DROP COLUMN teaching_class, DROP COLUMN theory_lab_bound;
