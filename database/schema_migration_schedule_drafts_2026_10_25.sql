-- Independent, repeatable patch. Existing timetable data is unchanged.
CREATE TABLE IF NOT EXISTS schedule_draft (
    id BIGINT NOT NULL AUTO_INCREMENT,
    semester_id BIGINT NOT NULL,
    slot_no INT NOT NULL,
    name VARCHAR(50) NOT NULL,
    placements_json JSON NOT NULL,
    rules_json JSON NOT NULL,
    source_task_id VARCHAR(40) NULL,
    course_fingerprint CHAR(64) NOT NULL,
    version BIGINT NOT NULL,
    updated_by BIGINT NOT NULL,
    updated_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_schedule_draft_slot (semester_id, slot_no),
    CONSTRAINT fk_schedule_draft_semester FOREIGN KEY (semester_id) REFERENCES semester(id) ON DELETE CASCADE,
    CONSTRAINT ck_schedule_draft_slot CHECK (slot_no BETWEEN 1 AND 3)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
