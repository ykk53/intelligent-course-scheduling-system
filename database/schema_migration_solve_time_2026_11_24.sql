-- Select the intended database explicitly. Apply after the system settings migration.
-- Additive and repeatable; existing settings and versions are preserved.
SET @icss_solve_time_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
    AND table_name='sys_schedule_settings' AND column_name='solve_time_limit_minutes'),
    'SELECT 1', 'ALTER TABLE sys_schedule_settings ADD COLUMN solve_time_limit_minutes TINYINT NOT NULL DEFAULT 2 CHECK (solve_time_limit_minutes BETWEEN 1 AND 10)');
PREPARE icss_solve_time_stmt FROM @icss_solve_time_ddl;
EXECUTE icss_solve_time_stmt;
DEALLOCATE PREPARE icss_solve_time_stmt;
