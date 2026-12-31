USE icss;

-- Optional import metadata only; existing courses remain NULL.
DROP PROCEDURE IF EXISTS add_course_campus;
DELIMITER $$
CREATE PROCEDURE add_course_campus()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'course' AND column_name = 'campus'
    ) THEN
        ALTER TABLE course ADD COLUMN campus VARCHAR(10) NULL
            COMMENT '教学任务校区：下沙、仓前；未知或无校区栏时为空';
    END IF;
END$$
DELIMITER ;
CALL add_course_campus();
DROP PROCEDURE add_course_campus;

-- Revert the application first and back up imported campus data before rollback:
-- ALTER TABLE course DROP COLUMN campus;
