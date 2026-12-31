-- Apply only after approval, against an explicitly selected database and after backup.
-- Existing pairs now default to consecutive scheduling. Keep theory_lab_bound for rollback.
DROP PROCEDURE IF EXISTS migrate_theory_lab_options_20261123;
DELIMITER $$
CREATE PROCEDURE migrate_theory_lab_options_20261123()
BEGIN
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
            AND table_name='course' AND column_name='theory_lab_separate') THEN
        ALTER TABLE course ADD COLUMN theory_lab_separate BIT NOT NULL DEFAULT b'0';
    END IF;
    IF NOT EXISTS (SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE()
            AND table_name='course' AND column_name='theory_lab_different_day') THEN
        ALTER TABLE course ADD COLUMN theory_lab_different_day BIT NOT NULL DEFAULT b'0';
    END IF;
END$$
DELIMITER ;
CALL migrate_theory_lab_options_20261123();
DROP PROCEDURE migrate_theory_lab_options_20261123;

-- Rollback: restore the previous application first. Save a backup of these settings first.
-- ALTER TABLE course DROP COLUMN theory_lab_different_day, DROP COLUMN theory_lab_separate;
