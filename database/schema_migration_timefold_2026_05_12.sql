USE icss;

-- ========== 1) timeslot table ==========
CREATE TABLE IF NOT EXISTS timeslot (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  day_of_week TINYINT NOT NULL COMMENT '1=Mon,2=Tue,3=Wed,4=Thu,5=Fri',
  period_number TINYINT NOT NULL COMMENT '1-12, single period index',
  start_time TIME NOT NULL,
  end_time TIME NOT NULL,
  UNIQUE KEY uk_timeslot (day_of_week, period_number)
) ENGINE=InnoDB;

-- Seed timeslot rows: 5 days x 12 periods = 60 rows
-- Period times: 08:00-08:45, 08:50-09:35, 09:55-10:40, 10:45-11:30, 11:35-12:20, 12:25-13:10,
--               14:00-14:45, 14:50-15:35, 15:55-16:40, 16:45-17:30, 19:00-19:45, 19:50-20:35
INSERT INTO timeslot (day_of_week, period_number, start_time, end_time) VALUES
(1,1,'08:00:00','08:45:00'),(1,2,'08:50:00','09:35:00'),(1,3,'09:55:00','10:40:00'),(1,4,'10:45:00','11:30:00'),
(1,5,'11:35:00','12:20:00'),(1,6,'12:25:00','13:10:00'),(1,7,'14:00:00','14:45:00'),(1,8,'14:50:00','15:35:00'),
(1,9,'15:55:00','16:40:00'),(1,10,'16:45:00','17:30:00'),(1,11,'19:00:00','19:45:00'),(1,12,'19:50:00','20:35:00'),
(2,1,'08:00:00','08:45:00'),(2,2,'08:50:00','09:35:00'),(2,3,'09:55:00','10:40:00'),(2,4,'10:45:00','11:30:00'),
(2,5,'11:35:00','12:20:00'),(2,6,'12:25:00','13:10:00'),(2,7,'14:00:00','14:45:00'),(2,8,'14:50:00','15:35:00'),
(2,9,'15:55:00','16:40:00'),(2,10,'16:45:00','17:30:00'),(2,11,'19:00:00','19:45:00'),(2,12,'19:50:00','20:35:00'),
(3,1,'08:00:00','08:45:00'),(3,2,'08:50:00','09:35:00'),(3,3,'09:55:00','10:40:00'),(3,4,'10:45:00','11:30:00'),
(3,5,'11:35:00','12:20:00'),(3,6,'12:25:00','13:10:00'),(3,7,'14:00:00','14:45:00'),(3,8,'14:50:00','15:35:00'),
(3,9,'15:55:00','16:40:00'),(3,10,'16:45:00','17:30:00'),(3,11,'19:00:00','19:45:00'),(3,12,'19:50:00','20:35:00'),
(4,1,'08:00:00','08:45:00'),(4,2,'08:50:00','09:35:00'),(4,3,'09:55:00','10:40:00'),(4,4,'10:45:00','11:30:00'),
(4,5,'11:35:00','12:20:00'),(4,6,'12:25:00','13:10:00'),(4,7,'14:00:00','14:45:00'),(4,8,'14:50:00','15:35:00'),
(4,9,'15:55:00','16:40:00'),(4,10,'16:45:00','17:30:00'),(4,11,'19:00:00','19:45:00'),(4,12,'19:50:00','20:35:00'),
(5,1,'08:00:00','08:45:00'),(5,2,'08:50:00','09:35:00'),(5,3,'09:55:00','10:40:00'),(5,4,'10:45:00','11:30:00'),
(5,5,'11:35:00','12:20:00'),(5,6,'12:25:00','13:10:00'),(5,7,'14:00:00','14:45:00'),(5,8,'14:50:00','15:35:00'),
(5,9,'15:55:00','16:40:00'),(5,10,'16:45:00','17:30:00'),(5,11,'19:00:00','19:45:00'),(5,12,'19:50:00','20:35:00')
ON DUPLICATE KEY UPDATE start_time = VALUES(start_time), end_time = VALUES(end_time);

-- ========== 2) lesson table (Timefold planning entity) ==========
CREATE TABLE IF NOT EXISTS lesson (
  id BIGINT PRIMARY KEY AUTO_INCREMENT,
  teaching_task_id BIGINT NOT NULL COMMENT 'FK to teaching_task',
  timeslot_id BIGINT NULL COMMENT '@PlanningVariable: assigned start timeslot, null=unassigned',
  room_id BIGINT NULL COMMENT '@PlanningVariable: assigned room, null=unassigned',
  span_units TINYINT NOT NULL DEFAULT 2 COMMENT 'How many consecutive periods this lesson occupies',
  class_group_ids VARCHAR(500) NOT NULL COMMENT 'Comma-separated class_group IDs for conflict detection',
  student_count INT NOT NULL DEFAULT 0 COMMENT 'Total student count for room capacity constraint',
  sort_order INT NOT NULL DEFAULT 0 COMMENT 'Lesson index within the teaching task (1,2...)',
  created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  INDEX idx_lesson_task (teaching_task_id),
  INDEX idx_lesson_timeslot (timeslot_id),
  INDEX idx_lesson_room (room_id),
  CONSTRAINT fk_lesson_task FOREIGN KEY (teaching_task_id) REFERENCES teaching_task(id) ON DELETE CASCADE,
  CONSTRAINT fk_lesson_timeslot FOREIGN KEY (timeslot_id) REFERENCES timeslot(id),
  CONSTRAINT fk_lesson_room FOREIGN KEY (room_id) REFERENCES classroom(id)
) ENGINE=InnoDB;
