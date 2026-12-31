package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import org.springframework.beans.BeanUtils;
import java.util.*;

/** Read-time overrides never mutate managed course entities or the persisted exclusion list. */
public final class ScheduleParticipationSupport {
    private ScheduleParticipationSupport() { }

    public static Map<Long, Course> effectiveCourses(Map<Long, Course> courses, Collection<Long> included) {
        Map<Long, Course> result = new LinkedHashMap<>(courses);
        for (Long id : included) {
            Course course = courses.get(id);
            if (course == null || WeeklyScheduleScope.automaticallyExcluded(course)) {
                throw new BusinessException(4002, "方案参与课程已失效，或包含系统自动排除的集中实践课程，请重新检查方案");
            }
            if (course.isScheduleExcluded()) {
                Course copy = new Course();
                BeanUtils.copyProperties(course, copy);
                copy.setScheduleExcluded(false);
                result.put(id, copy);
            }
        }
        return result;
    }
}
