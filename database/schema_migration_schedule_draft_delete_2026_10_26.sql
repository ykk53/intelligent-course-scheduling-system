-- Keep deleted draft snapshots available only as an already-applied timetable's
-- trusted rule source. NULL slots never appear in the three-position draft list.
-- Repeatable; existing draft names, content, positions and versions are unchanged.
ALTER TABLE schedule_draft MODIFY COLUMN slot_no INT NULL;
