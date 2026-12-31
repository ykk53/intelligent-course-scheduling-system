package com.icss.backend.modules.course.util;

import com.icss.backend.modules.course.entity.Course;
import java.text.Normalizer;
import java.util.regex.Pattern;

/** Concentrated practice remains in course records, but does not occupy the weekly timetable. */
public final class WeeklyScheduleScope {
    private static final Pattern CONCENTRATED_PRACTICE = Pattern.compile(
            "(?:专业实习|专业见习|专业实训与技能达标[0-9]*|毕业论文(?:\\(设计\\))?|毕业设计)");

    private WeeklyScheduleScope() { }

    public static boolean includes(Course course) {
        return course != null && (course.isPublicCourse() || (!course.isScheduleExcluded() && (course.isTaskScheduled() || !automaticallyExcluded(course))));
    }

    public static boolean automaticallyExcluded(Course course) {
        if (course == null) return false;
        String name = Normalizer.normalize(course.getCourseName() == null ? "" : course.getCourseName(),
                Normalizer.Form.NFKC).replaceAll("\\s+", "");
        return CONCENTRATED_PRACTICE.matcher(name).matches();
    }
}
