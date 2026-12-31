package com.icss.backend.modules.schedule.util;

import com.icss.backend.modules.schedule.entity.Lesson;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Static construction priority, computed after pinning has resolved the actual lesson spans. */
public final class ClassLoadPrioritySupport {
    private ClassLoadPrioritySupport() { }

    public static void apply(List<Lesson> lessons, boolean enabled) {
        Map<Long, Integer> weeklyUnits = new HashMap<>();
        if (enabled) {
            for (Lesson lesson : lessons) {
                for (Long classId : lesson.getClassGroupIdSet()) {
                    weeklyUnits.merge(classId, lesson.getSpanUnits(), Integer::sum);
                }
            }
        }
        for (Lesson lesson : lessons) {
            lesson.setClassLoadPriority(lesson.getClassGroupIdSet().stream()
                    .mapToInt(classId -> weeklyUnits.getOrDefault(classId, 0)).max().orElse(0));
        }
    }
}
