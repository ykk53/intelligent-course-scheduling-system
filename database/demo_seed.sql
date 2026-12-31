USE icss;

INSERT INTO semester(code, name, start_date, end_date, needs_schedule, is_active)
VALUES ('2029-2030-1', '2029–2030 学年第一学期（模拟）', '2029-09-03', '2030-01-06', 1, 1);

UPDATE semester_management_state
SET current_semester_id = (SELECT id FROM semester WHERE code = '2029-2030-1')
WHERE id = 1 AND current_semester_id IS NULL;

INSERT INTO classroom(room_code, room_name, building, capacity, room_type, is_active)
VALUES ('DEMO-R1', '模拟教室 A', '演示楼', 60, 'NORMAL', 1),
       ('DEMO-R2', '模拟教室 B', '演示楼', 60, 'NORMAL', 1),
       ('DEMO-L1', '模拟机房 A', '演示楼', 60, 'LAB', 1);
