USE icss;

-- Existing courses retain their current scheduling scope. Reimport resets manual exclusions.
DROP PROCEDURE IF EXISTS add_course_schedule_excluded;
DELIMITER $$
CREATE PROCEDURE add_course_schedule_excluded()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'schedule_excluded'
    ) THEN
        ALTER TABLE course ADD COLUMN schedule_excluded TINYINT(1) NOT NULL DEFAULT 0
            COMMENT '手动排除每周排课，保留教学任务记录';
    END IF;
END$$
DELIMITER ;
CALL add_course_schedule_excluded();
DROP PROCEDURE add_course_schedule_excluded;

-- Rollback after reverting the application (back up exclusion selections first):
-- ALTER TABLE course DROP COLUMN schedule_excluded;
