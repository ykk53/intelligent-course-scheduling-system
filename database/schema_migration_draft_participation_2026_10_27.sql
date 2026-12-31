USE icss;

-- Nullable snapshots preserve existing drafts; legacy drafts infer participation from placements.
DROP PROCEDURE IF EXISTS add_draft_participation_snapshot;
DELIMITER $$
CREATE PROCEDURE add_draft_participation_snapshot()
BEGIN
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'schedule_draft' AND column_name = 'participation_json'
    ) THEN
        ALTER TABLE schedule_draft ADD COLUMN participation_json JSON NULL
            COMMENT '方案参与每周排课课程ID快照；旧方案为空';
    END IF;
END$$
DELIMITER ;
CALL add_draft_participation_snapshot();
DROP PROCEDURE add_draft_participation_snapshot;
