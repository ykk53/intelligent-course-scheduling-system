-- MySQL 8. Apply after the existing system settings / draft migrations.
-- Repeated execution preserves the selected semester, version and all business rows.
USE icss;
SET @semester_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='semester' AND column_name='is_hidden'), 'SELECT 1', 'ALTER TABLE semester ADD COLUMN is_hidden BOOLEAN NOT NULL DEFAULT FALSE');
PREPARE semester_stmt FROM @semester_ddl;
EXECUTE semester_stmt;
DEALLOCATE PREPARE semester_stmt;
SET @semester_ddl = IF(EXISTS(SELECT 1 FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name='semester' AND column_name='deleted_at'), 'SELECT 1', 'ALTER TABLE semester ADD COLUMN deleted_at DATETIME NULL');
PREPARE semester_stmt FROM @semester_ddl;
EXECUTE semester_stmt;
DEALLOCATE PREPARE semester_stmt;
CREATE TABLE IF NOT EXISTS semester_management_state (
 id BIGINT PRIMARY KEY,
 version BIGINT NOT NULL DEFAULT 0,
 current_semester_id BIGINT NULL,
 CONSTRAINT ck_semester_management_singleton CHECK(id=1),
 CONSTRAINT fk_semester_management_current FOREIGN KEY(current_semester_id) REFERENCES semester(id)
) ENGINE=InnoDB;
-- The singleton foreign key is the authoritative, unique current selection.
-- For legacy data choose the most recent explicitly schedulable semester, then the most recent semester.
INSERT INTO semester_management_state(id, version, current_semester_id)
SELECT 1, 0, (SELECT id FROM semester WHERE deleted_at IS NULL ORDER BY needs_schedule DESC, start_date DESC, id DESC LIMIT 1)
WHERE NOT EXISTS(SELECT 1 FROM semester_management_state WHERE id=1);
SET @semester_state_created = ROW_COUNT();
UPDATE semester s JOIN semester_management_state m ON m.id=1
SET s.needs_schedule=IF(s.id=m.current_semester_id,1,0)
WHERE @semester_state_created=1;
