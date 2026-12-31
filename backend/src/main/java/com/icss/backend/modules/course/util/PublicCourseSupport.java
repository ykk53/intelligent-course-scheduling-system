package com.icss.backend.modules.course.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import java.util.*;

public final class PublicCourseSupport {
    private PublicCourseSupport() { }
    public static final List<String> DAYS = List.of("周一", "周二", "周三", "周四", "周五");
    public static List<PlacementDTO> protect(List<PlacementDTO> input, Collection<Course> courses) {
        if (input.stream().anyMatch(Objects::isNull)) throw new BusinessException(4002, "课表条目不能为null");
        var result = new ArrayList<>(input);
        for (Course course : courses) {
            if (!course.isImportedCourse() || !course.isImportPositionLocked()) continue;
            if (course.getPublicDay()==null || course.getPublicDay()<1 || course.getPublicDay()>5 || course.getPublicStartUnit()==null)
                throw new BusinessException(4002,"锁定位置数据不完整，请重新加载课表");
            for (String className : course.getClassGroup().split(";")) {
                var existing = input.stream().filter(p -> Objects.equals(p.getCourseId(), course.getId()) && className.equals(p.getClassName())).toList();
                String day = DAYS.get(course.getPublicDay() - 1);
                for (var p : existing) if (!Objects.equals(p.getDay(), day) || !Objects.equals(p.getStartUnit(), course.getPublicStartUnit())
                        || !Objects.equals(p.getSpan(), course.getDefaultLessonCount()) || (p.getRoomName() != null && !Objects.equals(empty(p.getRoomName()), empty(course.getLocation())))) {
                    throw new BusinessException(4002, "课程位置已锁定，请先在卡片详情中解锁");
                }
                existing.forEach(p -> p.setRoomName(course.getLocation()));
                if (existing.isEmpty()) {
                    PlacementDTO p = new PlacementDTO(); p.setCourseId(course.getId()); p.setClassName(className);
                    p.setDay(day); p.setStartUnit(course.getPublicStartUnit()); p.setSpan(course.getDefaultLessonCount()); p.setRoomName(course.getLocation()); result.add(p);
                }
            }
        }
        return result;
    }
    private static String empty(String value) { return value == null ? "" : value; }
    /** Imported public events are authoritative, including same-class parallel groups. */
    public static boolean acceptsClassOverlap(Course left, Course right) {
        return hasPublicPosition(left) && hasPublicPosition(right);
    }
    public static boolean hasPublicPosition(Course course) {
        return course!=null && course.isPublicCourse() && course.getPublicDay()!=null && course.getPublicDay()>=1
                && course.getPublicDay()<=5 && course.getPublicStartUnit()!=null;
    }
    public static boolean disjointPublicWeeks(Course left, Course right) {
        if (left == null || right == null || !left.isImportedCourse() || !right.isImportedCourse()) return false;
        return Collections.disjoint(weeks(left.getWeeksText()), weeks(right.getWeeksText()));
    }
    public static Set<Integer> weeks(String value) {
        Set<Integer> result = new HashSet<>();
        for (String part : value.replace("周", "").split(",")) {
            String[] range = part.split("-"); int first = Integer.parseInt(range[0]);
            int last = range.length == 1 ? first : Integer.parseInt(range[1]);
            for (int i = first; i <= last; i++) result.add(i);
        }
        return result;
    }
}
