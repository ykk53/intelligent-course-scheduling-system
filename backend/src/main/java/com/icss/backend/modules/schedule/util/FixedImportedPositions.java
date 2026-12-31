package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.entity.ManualScheduleEntry;
import java.util.*;

/** Protect the first adoption of a hard-position solve without creating persistent manual locks. */
public final class FixedImportedPositions {
    private FixedImportedPositions() { }
    private record Key(Long courseId,String className) { }
    public static void validate(List<ManualScheduleEntry> baseline,List<PlacementDTO> candidate,List<Course> courses) {
        var imported=new HashMap<Long,Course>();
        courses.stream().filter(Course::isTaskScheduled).forEach(c->imported.put(c.getId(),c));
        var positions=new HashMap<Key,PlacementDTO>();
        candidate.forEach(p->positions.put(new Key(p.getCourseId(),p.getClassName()),p));
        for(var entry:baseline) {
            var course=imported.get(entry.getCourseId());if(course==null)continue;
            var p=positions.get(new Key(entry.getCourseId(),entry.getClassName()));
            if(p==null || !Objects.equals(p.getDay(),entry.getDay()) || !Objects.equals(p.getStartUnit(),entry.getStartUnit())
                    || !Objects.equals(p.getSpan(),entry.getSpanUnits()))
                throw new BusinessException(4002,"不改动已排专业课策略下，候选不能移动或移除课程“"+course.getCourseName()+"”");
        }
    }
}
