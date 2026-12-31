package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.util.StringUtils;

public final class ManualScheduleValidator {
    private static final Set<String> DAYS = Set.of("周一", "周二", "周三", "周四", "周五");
    private ManualScheduleValidator() { }

    public static List<PlacementDTO> validate(List<PlacementDTO> placements, Map<Long, Course> courses,
            Long semesterId, ScheduleRules rules) {
        placements = com.icss.backend.modules.course.util.PublicCourseSupport.protect(placements, courses.values());
        var complete = normalize(placements, courses, semesterId, rules);
        validateConflicts(complete, courses, rules);
        return complete;
    }

    /** Structural validation only; optimization may repair resource conflicts. */
    public static List<PlacementDTO> normalize(List<PlacementDTO> placements, Map<Long, Course> courses,
            Long semesterId, ScheduleRules rules) {
        Set<String> courseClasses = new HashSet<>();
        for (PlacementDTO placement : placements) {
            if (placement == null || placement.getCourseId() == null
                    || !StringUtils.hasText(placement.getClassName()) || placement.getClassName().length() > 100
                    || (placement.getRoomName() != null && placement.getRoomName().length() > 100)
                    || !DAYS.contains(placement.getDay())
                    || placement.getStartUnit() == null || placement.getSpan() == null) {
                throw new BusinessException(4001, "课表条目缺少课程、班级、有效星期或节次");
            }
            Course course = courses.get(placement.getCourseId());
            if (course == null || !semesterId.equals(course.getSemesterId()) || !Integer.valueOf(1).equals(course.getIsActive())) {
                throw new BusinessException(4002, "课表包含不属于当前学期的有效课程");
            }
            if (!WeeklyScheduleScope.includes(course)) {
                throw new BusinessException(4002, "课程“" + course.getCourseName() + "”已排除，不进入每周课表");
            }
            if(course.isImportedCourse() && !Objects.equals(placement.getSpan(),course.getDefaultLessonCount()))
                throw new BusinessException(4002,"导入课程的连续节数须保持来源安排");
            boolean belongs = Arrays.stream((course.getClassGroup() == null ? "" : course.getClassGroup()).split(";"))
                    .map(String::trim).anyMatch(placement.getClassName().trim()::equals);
            if (!belongs) throw new BusinessException(4002, "课程与班级不匹配");
            if (!courseClasses.add(placement.getCourseId() + "|" + placement.getClassName().trim())) {
                throw new BusinessException(4002, "同一课程在同一班级不能重复保存");
            }
            if (!rules.isLegalStart(placement.getStartUnit(), placement.getSpan())) {
                throw new BusinessException(4002, "课表包含超出节次范围或不允许跨时间段的连课");
            }
        }
        List<PlacementDTO> complete = new ArrayList<>(placements);
        Map<Long, PlacementDTO> firstByCourse = new LinkedHashMap<>();
        for (PlacementDTO placement : placements) {
            PlacementDTO first = firstByCourse.putIfAbsent(placement.getCourseId(), placement);
            if (first != null && (!Objects.equals(first.getDay(), placement.getDay())
                    || !Objects.equals(first.getStartUnit(), placement.getStartUnit())
                    || !Objects.equals(first.getSpan(), placement.getSpan()))) {
                throw new BusinessException(4002, "课程“" + courses.get(placement.getCourseId()).getCourseName()
                        + "”在不同班级的安排不一致，请先统一星期、起始节次和连续节数");
            }
        }
        firstByCourse.forEach((courseId, first) -> {
            for (String name : courses.get(courseId).getClassGroup().split(";")) {
                String className = name.trim();
                if (className.isEmpty() || !courseClasses.add(courseId + "|" + className)) continue;
                if (className.length() > 100) throw new BusinessException(4002, "课程班级名称超过长度限制");
                PlacementDTO missing = new PlacementDTO();
                missing.setCourseId(courseId); missing.setClassName(className);
                missing.setDay(first.getDay()); missing.setStartUnit(first.getStartUnit()); missing.setSpan(first.getSpan());
                complete.add(missing);
            }
        });
        placements = complete;
        TheoryLabBindingSupport.validatePlacements(placements, courses.values(), rules, false);
        return complete;
    }

    public static void validateConflicts(List<PlacementDTO> placements, Map<Long, Course> courses, ScheduleRules rules) {
        for (int i = 0; i < placements.size(); i++) {
            PlacementDTO left = placements.get(i);
            for (int j = i + 1; j < placements.size(); j++) {
                PlacementDTO right = placements.get(j);
                if (!left.getDay().equals(right.getDay())
                        || left.getStartUnit() > right.getStartUnit() + right.getSpan() - 1
                        || right.getStartUnit() > left.getStartUnit() + left.getSpan() - 1) continue;
                boolean sharedLesson = left.getCourseId().equals(right.getCourseId())
                        && left.getStartUnit().equals(right.getStartUnit()) && left.getSpan().equals(right.getSpan());
                if (sharedLesson) continue;
                Course leftCourse = courses.get(left.getCourseId()), rightCourse = courses.get(right.getCourseId());
                if (com.icss.backend.modules.course.util.PublicCourseSupport.disjointPublicWeeks(leftCourse, rightCourse)) continue;
                boolean publicPair = com.icss.backend.modules.course.util.PublicCourseSupport.acceptsClassOverlap(leftCourse, rightCourse);
                boolean sourcePair=(leftCourse.isTaskScheduled() || rightCourse.isTaskScheduled()) && sourcePosition(left,leftCourse) && sourcePosition(right,rightCourse);
                if (!publicPair && !sourcePair && !rules.allowCourseOverlap()
                        && left.getClassName().trim().equals(right.getClassName().trim())) {
                    throw new BusinessException(4002, "班级时间冲突");
                }
                String teacher = courses.get(left.getCourseId()).getTeacherName();
                if (StringUtils.hasText(teacher) && teacher.equals(courses.get(right.getCourseId()).getTeacherName())) {
                    int first = Math.max(left.getStartUnit(), right.getStartUnit());
                    int last = Math.min(left.getStartUnit() + left.getSpan() - 1, right.getStartUnit() + right.getSpan() - 1);
                    throw new BusinessException(4002, "教师“" + teacher + "”在" + left.getDay() + "第" + first + "–" + last
                            + "节时间冲突：" + courseLabel(courses.get(left.getCourseId())) + "（" + left.getClassName()
                            + "）与" + courseLabel(courses.get(right.getCourseId())) + "（" + right.getClassName() + "），请先调整已排课程");
                }
            }
        }
    }

    private static boolean sourcePosition(PlacementDTO p,Course course) {
        if(course.isTaskScheduled())return com.icss.backend.modules.course.util.TaskTimeSupport.occurrences(course.getTaskTimeText()).stream()
                .anyMatch(t -> t.day()<=5 && Objects.equals(p.getDay(),com.icss.backend.modules.course.util.PublicCourseSupport.DAYS.get(t.day()-1))
                        && Objects.equals(p.getStartUnit(),t.start()) && Objects.equals(p.getSpan(),t.span()));
        return course.isPublicCourse() && course.getPublicDay()!=null && course.getPublicDay()>=1 && course.getPublicDay()<=5
                && Objects.equals(p.getDay(),com.icss.backend.modules.course.util.PublicCourseSupport.DAYS.get(course.getPublicDay()-1))
                && Objects.equals(p.getStartUnit(),course.getPublicStartUnit()) && Objects.equals(p.getSpan(),course.getDefaultLessonCount());
    }

    private static String courseLabel(Course course) {
        return StringUtils.hasText(course.getCourseName()) ? course.getCourseName() : "课程#" + course.getId();
    }
}
