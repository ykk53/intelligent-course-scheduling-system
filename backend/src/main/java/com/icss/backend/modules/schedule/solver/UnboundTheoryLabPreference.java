package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import java.util.*;

/** Immutable source-identified pairs; this preference never combines or pins lessons. */
public record UnboundTheoryLabPreference(Long theoryCourseId, Long labCourseId, boolean differentDay) {
    public UnboundTheoryLabPreference(Long theoryCourseId, Long labCourseId) { this(theoryCourseId, labCourseId, false); }
    static List<UnboundTheoryLabPreference> from(List<Lesson> lessons) {
        if (lessons == null || lessons.isEmpty()) return List.of();
        Map<Long,Course> courses = new LinkedHashMap<>();
        for (Lesson lesson : lessons) {
            add(courses,lesson);
            if (lesson.getBoundLab() != null) add(courses,lesson.getBoundLab());
        }
        return TheoryLabBindingSupport.pairs(courses.values()).stream().filter(pair -> !pair.bound(lessons.get(0).getScheduleRules()))
                .map(pair -> new UnboundTheoryLabPreference(pair.theory().getId(),pair.lab().getId(),
                        pair.differentDay(lessons.get(0).getScheduleRules()))).toList();
    }

    private static void add(Map<Long,Course> courses,Lesson lesson) {
        if (lesson.getTeachingTask() == null || lesson.getTeachingTask().getCourse() == null) return;
        Course course = lesson.getTeachingTask().getCourse();
        if (course.getId() != null) courses.putIfAbsent(course.getId(),course);
    }
}

