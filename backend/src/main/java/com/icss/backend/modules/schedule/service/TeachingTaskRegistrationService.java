package com.icss.backend.modules.schedule.service;

import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Registration writes shared by ordinary solve and confirmed optimization only. */
@Service
public class TeachingTaskRegistrationService {
    private final CourseRepository courseRepository;
    private final TeachingTaskRepository teachingTaskRepository;
    private final ClassGroupRepository classGroupRepository;
    private final TeachingTaskClassRepository teachingTaskClassRepository;
    private final TeacherRepository teacherRepository;
    public TeachingTaskRegistrationService(CourseRepository courses,TeachingTaskRepository tasks,
            ClassGroupRepository classes,TeachingTaskClassRepository mappings,TeacherRepository teachers) {
        courseRepository=courses;teachingTaskRepository=tasks;classGroupRepository=classes;
        teachingTaskClassRepository=mappings;teacherRepository=teachers;
    }
    @Transactional
    public void synchronize(Semester semester) {
        Long semesterId = semester.getId();
        List<Course> courses = courseRepository.findBySemesterIdAndIsActive(semesterId, 1).stream()
                .filter(WeeklyScheduleScope::includes).toList();
        if (courses.isEmpty()) {
            return;
        }

        Map<Long, TeachingTask> taskByCourseId = teachingTaskRepository.findBySemesterId(semesterId).stream()
                .filter(task -> task.getCourse() != null && task.getCourse().getId() != null)
                .collect(Collectors.toMap(
                        task -> task.getCourse().getId(),
                        task -> task,
                        (first, ignored) -> first,
                        LinkedHashMap::new));

        Map<String, ClassGroup> classGroupByName = classGroupRepository.findBySemesterId(semesterId).stream()
                .collect(Collectors.toMap(
                        group -> normalizeText(group.getClassName()).toLowerCase(),
                        group -> group,
                        (first, ignored) -> first,
                        LinkedHashMap::new));

        for (Course course : courses) {
            TeachingTask task = taskByCourseId.get(course.getId());
            if (task == null) {
                task = new TeachingTask();
                task.setSemester(semester);
                task.setCourse(course);
                task.setTeacher(resolveTeacher(course.getTeacherName()));
                task.setWeeksText(course.getWeeksText());
                task.setCreatedAt(LocalDateTime.now());
                task = teachingTaskRepository.save(task);
                taskByCourseId.put(course.getId(), task);
            } else {
                task.setTeacher(resolveTeacher(course.getTeacherName()));
                task.setWeeksText(course.getWeeksText());
                teachingTaskRepository.save(task);
            }
            ensureTaskClassMappings(task, course, semesterId, classGroupByName);
        }
    }

    private void ensureTaskClassMappings(TeachingTask task, Course course, Long semesterId,
                                         Map<String, ClassGroup> classGroupByName) {
        List<String> classNames = splitClassGroupNames(course.getClassGroup());
        if (classNames.isEmpty()) {
            return;
        }

        teachingTaskClassRepository.deleteByTeachingTaskIdIn(List.of(task.getId()));
        List<TeachingTaskClass> mappings = new ArrayList<>();
        for (String className : classNames) {
            String key = normalizeText(className).toLowerCase();
            if (key.isBlank()) {
                continue;
            }
            ClassGroup classGroup = classGroupByName.computeIfAbsent(key,
                    ignored -> createClassGroup(semesterId, className));
            TeachingTaskClass mapping = new TeachingTaskClass();
            mapping.setTeachingTask(task);
            mapping.setClassGroup(classGroup);
            mappings.add(mapping);
        }
        if (!mappings.isEmpty()) {
            // The task is already managed; a fetch query reuses its cached collection.
            // Keep the inverse side current before LessonGenerator reads the class IDs.
            task.setClassAssignments(teachingTaskClassRepository.saveAll(mappings));
        }
    }

    private ClassGroup createClassGroup(Long semesterId, String className) {
        ClassGroup classGroup = new ClassGroup();
        classGroup.setSemesterId(semesterId);
        classGroup.setClassCode(className);
        classGroup.setClassName(className);
        return classGroupRepository.save(classGroup);
    }

    private Teacher resolveTeacher(String teacherName) {
        String normalized = normalizeText(teacherName);
        if (normalized.isBlank()) {
            normalized = "unknown";
        }
        String teacherDisplayName = normalized;
        return teacherRepository.findByNameIgnoreCase(teacherDisplayName)
                .orElseGet(() -> {
                    Teacher teacher = new Teacher();
                    teacher.setTeacherNo("AUTO-" + java.util.UUID.randomUUID().toString()
                            .replace("-", "").substring(0, 12));
                    teacher.setName(teacherDisplayName);
                    teacher.setTitle("teacher");
                    teacher.setIsActive(1);
                    return teacherRepository.save(teacher);
                });
    }

    private List<String> splitClassGroupNames(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split("[;,\\uFF0C\\u3001]+"))
                .map(this::normalizeText)
                .filter(text -> !text.isBlank())
                .distinct()
                .toList();
    }

    private String normalizeText(String value) {return value==null?"":value.trim();}
}
