package com.icss.backend.modules.course.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.course.dto.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.service.ScheduleDraftService;
import jakarta.persistence.EntityManager;
import java.util.*;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** All deletion writers take the same semester lock as save, solve and agent confirmation. */
@Service
public class CourseDeletionService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.schedule.optimization.OptimizationLifecycleService optimizationLifecycle;
    private final SemesterRepository semesters;
    private final CourseRepository courses;
    private final NamedParameterJdbcTemplate jdbc;
    private final AgentPendingActionRepository actions;
    private final ScheduleDraftService drafts;
    private final ObjectMapper mapper;
    private final EntityManager entityManager;

    public CourseDeletionService(SemesterRepository semesters, CourseRepository courses,
            NamedParameterJdbcTemplate jdbc, AgentPendingActionRepository actions,
            ScheduleDraftService drafts, ObjectMapper mapper, EntityManager entityManager) {
        this.semesters = semesters; this.courses = courses; this.jdbc = jdbc; this.actions = actions;
        this.drafts = drafts; this.mapper = mapper; this.entityManager = entityManager;
    }

    @Transactional
    public CourseDeletePreview preview(CourseDeleteRequest request) {
        Semester semester = lock(request);
        List<Course> selected = selected(request, semester);
        Map<String, Object> params = params(semester, request.courseIds());
        return new CourseDeletePreview(semester.getCode(), selected.stream().map(c ->
                new CourseDeletePreview.Task(c.getId(), c.getCourseName(), c.getSubjectCode(),
                        c.getTeachingClass(), c.getTeacherName(), c.getClassGroup())).toList(),
                version(semester, request.courseIds()),
                count("SELECT COUNT(*) FROM manual_schedule_entry WHERE semester_id=:semester AND course_id IN (:ids)", params),
                count("SELECT COUNT(*) FROM lesson WHERE teaching_task_id IN (SELECT id FROM teaching_task WHERE semester_id=:semester AND course_id IN (:ids))", params),
                count("SELECT COUNT(*) FROM schedule_draft WHERE semester_id=:semester AND slot_no IS NOT NULL", params));
    }

    @Transactional
    public void delete(CourseDeleteRequest request) {
        Semester semester = lock(request);
        selected(request, semester);
        if (request.expectedVersion() == null || !request.expectedVersion().equals(version(semester, request.courseIds()))) {
            throw new BusinessException(4002, "课程或课表已变化，请重新打开删除确认");
        }
        remove(semester, request.courseIds());
    }

    /** Preserve the existing single-course API while giving it the same atomic cleanup. */
    @Transactional(isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void deleteSingle(Long id) {
        if (id == null || id < 1) throw new BusinessException(4001, "课程编号无效");
        List<Long> semestersFound = jdbc.queryForList("SELECT semester_id FROM course WHERE id=:id", Map.of("id", id), Long.class);
        if (semestersFound.isEmpty()) throw new BusinessException(4404, "课程不存在");
        Long semesterId = semestersFound.get(0);
        Semester semester = semesters.findByIdForUpdate(semesterId)
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        CourseDeleteRequest request = new CourseDeleteRequest(semester.getCode(), List.of(id), null);
        checkWritable(semester);
        selected(request, semester);
        remove(semester, List.of(id));
    }

    private Semester lock(CourseDeleteRequest request) {
        if (request == null || request.semesterCode() == null || request.semesterCode().isBlank()
                || request.courseIds() == null || request.courseIds().isEmpty() || request.courseIds().size() > 20
                || request.courseIds().stream().anyMatch(id -> id == null || id < 1)
                || new HashSet<>(request.courseIds()).size() != request.courseIds().size()) {
            throw new BusinessException(4001, "请选择当前学期的有效教学任务");
        }
        Semester semester = semesters.findByCodeForUpdate(request.semesterCode().trim())
                .orElseThrow(() -> new BusinessException(4004, "学期不存在"));
        checkWritable(semester);
        return semester;
    }

    private void checkWritable(Semester semester) {
        SemesterAccess.writable(semester);
        if (!Integer.valueOf(1).equals(semester.getNeedsSchedule())) throw new BusinessException(4002, "历史学期不能删除教学任务");
        if (actions.solving(semester.getId())) throw new BusinessException(4002, "当前学期正在排课，请等待完成后删除课程");
    }

    private List<Course> selected(CourseDeleteRequest request, Semester semester) {
        var selected = courses.findBySemesterIdAndIsActive(semester.getId(), 1).stream()
                .filter(c -> request.courseIds().contains(c.getId())).toList();
        if (selected.size() != request.courseIds().size()) throw new BusinessException(4002, "课程已删除或不属于当前学期，请刷新课程列表");
        if (selected.stream().anyMatch(Course::isPublicCourse)) throw new BusinessException(4002, "公共课请在导入框整批删除");
        return selected;
    }

    @Transactional
    public void deletePublicImport(Semester semester, List<Long> ids) {
        if (!ids.isEmpty()) remove(semester, ids);
    }

    private String version(Semester semester, List<Long> ids) {
        return actions.snapshot(semester.getId()) + ":" + ids.stream().sorted().toList();
    }

    private void remove(Semester semester, List<Long> ids) {
        var actor = com.icss.backend.common.security.AuthContext.get();
        if (actor == null) throw new BusinessException(4010, "请先登录");
        Map<Long, Course> before = new LinkedHashMap<>();
        courses.findBySemesterIdAndIsActive(semester.getId(), 1).forEach(c -> before.put(c.getId(), c));
        Map<String, Object> p = params(semester, ids);
        for (var pair : com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.pairs(before.values())) {
            if (ids.contains(pair.theory().getId()) || ids.contains(pair.lab().getId())) {
                jdbc.update("UPDATE course SET theory_lab_bound=0 WHERE id IN (:pair)",
                        Map.of("pair", List.of(pair.theory().getId(), pair.lab().getId())));
            }
        }
        Set<Long> lessons = new HashSet<>(jdbc.queryForList("SELECT l.id FROM lesson l JOIN teaching_task t ON t.id=l.teaching_task_id WHERE t.semester_id=:semester AND t.course_id IN (:ids)", p, Long.class));
        // Audit is kept, but an undo referencing a removed lesson cannot remain actionable.
        for (var row : jdbc.queryForList("SELECT id,payload_json FROM schedule_change_log WHERE semester_id=:semester AND status='APPLIED'", p)) {
            try {
                if (referencesLesson(mapper.readTree(row.get("payload_json").toString()), lessons)) {
                    jdbc.update("UPDATE schedule_change_log SET status='INVALIDATED' WHERE id=:id", Map.of("id", row.get("id")));
                }
            } catch (java.io.IOException error) { throw new BusinessException(5000, "调课记录读取失败，未删除课程"); }
        }
        jdbc.update("DELETE FROM schedule_plan_item WHERE teaching_task_id IN (SELECT id FROM teaching_task WHERE semester_id=:semester AND course_id IN (:ids))", p);
        jdbc.update("DELETE FROM lesson WHERE teaching_task_id IN (SELECT id FROM teaching_task WHERE semester_id=:semester AND course_id IN (:ids))", p);
        jdbc.update("DELETE FROM teaching_task_class WHERE teaching_task_id IN (SELECT id FROM teaching_task WHERE semester_id=:semester AND course_id IN (:ids))", p);
        jdbc.update("DELETE FROM teaching_task WHERE semester_id=:semester AND course_id IN (:ids)", p);
        jdbc.update("DELETE FROM manual_schedule_entry WHERE semester_id=:semester AND course_id IN (:ids)", p);
        jdbc.update("DELETE FROM course_class_group WHERE course_id IN (:ids)", p);
        // A tombstone prevents request-id retries from recreating a manually added task.
        jdbc.update("UPDATE course SET is_active=0,theory_lab_bound=0,schedule_excluded=0 WHERE semester_id=:semester AND id IN (:ids)", p);
        for (Long id : ids) {
            // Imported internal codes are reused on reimport. Manual request IDs must stay reserved.
            if (!before.get(id).getCourseCode().startsWith("MANUAL-")) {
                jdbc.update("UPDATE course SET course_code=:code WHERE id=:id",
                        Map.of("code", "DELETED-" + UUID.randomUUID(), "id", id));
            }
        }
        if(optimizationLifecycle!=null)optimizationLifecycle.invalidate(semester.getId());
        jdbc.update("UPDATE schedule_plan SET status='archived',is_latest=0 WHERE semester_id=:semester", p);
        jdbc.update("UPDATE schedule_job SET status='failed',result_summary_json=NULL,error_message='教学任务已删除，旧排课结果已失效，请重新排课' WHERE semester_id=:semester AND status='completed'", p);
        jdbc.update("UPDATE agent_pending_action SET status='CANCELLED' WHERE semester_id=:semester AND status='PENDING'", p);
        semester.setScheduleSourceTaskId(null);
        semesters.saveAndFlush(semester);
        entityManager.clear();
        drafts.removeCourses(semester.getId(), new HashSet<>(ids), before);
        Map<String, Object> audit = new HashMap<>();
        audit.put("semester", semester.getId()); audit.put("actor", actor.getUserId()); audit.put("name", actor.getUsername());
        String summary = "删除教学任务：" + ids.stream().map(id -> before.get(id).getCourseName()).toList();
        audit.put("summary", summary.substring(0, Math.min(900, summary.length())));
        try {
            audit.put("payload", mapper.writeValueAsString(Map.of("courseIds", ids, "courses", ids.stream().map(id ->
                    Map.of("id", id, "name", before.get(id).getCourseName())).toList())));
        } catch (java.io.IOException error) { throw new BusinessException(5000, "删除审计保存失败，未删除课程"); }
        jdbc.update("INSERT INTO schedule_change_log(semester_id,actor_id,actor_name,action_type,summary,payload_json,status) VALUES(:semester,:actor,:name,'COURSE_DELETE',:summary,:payload,'INVALIDATED')", audit);
    }

    private boolean referencesLesson(JsonNode node, Set<Long> ids) {
        if (node == null) return false;
        if (node.isObject()) {
            var fields = node.fields();
            while (fields.hasNext()) {
                var field = fields.next();
                if (Set.of("lessonId", "leftLessonId", "rightLessonId").contains(field.getKey())
                        && ids.contains(field.getValue().asLong())) return true;
                if (referencesLesson(field.getValue(), ids)) return true;
            }
        } else if (node.isArray()) for (JsonNode item : node) if (referencesLesson(item, ids)) return true;
        return false;
    }

    private Map<String, Object> params(Semester semester, List<Long> ids) { return Map.of("semester", semester.getId(), "ids", ids); }
    private int count(String sql, Map<String, Object> params) { return Objects.requireNonNull(jdbc.queryForObject(sql, params, Integer.class)); }
}
