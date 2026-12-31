package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;

/** The source teaching-class field is authoritative; generated course codes are never guessed. */
public final class TheoryLabBindingSupport {
    private TheoryLabBindingSupport() { }

    public static boolean isExperimental(Course course) {
        return course != null && com.icss.backend.modules.course.util.TaskTimeSupport.experimental(course);
    }

    public static boolean isExperimental(String teachingClass) {
        return text(teachingClass).endsWith("A");
    }

    public static int units(Course course) {
        if (course.getDefaultLessonCount() != null && course.getDefaultLessonCount() > 0) {
            return course.getDefaultLessonCount();
        }
        int weeks = new WeeksTextParser().parseWeekCount(course.getWeeksText());
        return Math.max(1, (int) Math.round((double) Objects.requireNonNullElse(course.getTotalHours(), 0) / weeks));
    }

    public record Pair(Course theory, Course lab) {
        public int theoryUnits() { return units(theory); }
        public int labUnits() { return units(lab); }
        public int totalUnits() { return theoryUnits() + labUnits(); }
        public boolean bound() { return theory.isTheoryLabBound(); }
        public boolean bindable(ScheduleRules rules) { return totalUnits() <= maxUnits(rules); }
        public boolean bound(ScheduleRules rules) { return bindable(rules) && bound(); }
        public boolean differentDay(ScheduleRules rules) { return !bound(rules) && theory.isTheoryLabDifferentDay(); }
    }

    public static int maxUnits(ScheduleRules rules) {
        var p = rules.periodCounts();
        return Math.max(p.morning(), Math.max(p.afternoon(), p.evening()));
    }

    private record Key(Long semester, String teachingClass, String subject, String name,
            String teacher, List<String> classes, String weeks, String location) { }

    public static List<Pair> pairs(Collection<Course> courses) {
        Map<Key, List<Course>> groups = new LinkedHashMap<>();
        for (Course course : courses) {
            if (course == null || !Integer.valueOf(1).equals(course.getIsActive())
                    || !WeeklyScheduleScope.includes(course) || course.isImportedCourse() || text(course.getTeachingClass()).isEmpty()) continue;
            String teachingClass = text(course.getTeachingClass());
            if (isExperimental(teachingClass)) teachingClass = teachingClass.substring(0, teachingClass.length() - 1);
            if (teachingClass.isEmpty()) continue;
            Key key = new Key(course.getSemesterId(), teachingClass, text(course.getSubjectCode()),
                    text(course.getCourseName()), text(course.getTeacherName()),
                    Arrays.stream(text(course.getClassGroup()).split(";")).map(String::trim)
                            .filter(s -> !s.isEmpty()).distinct().sorted().toList(),
                    text(course.getWeeksText()), text(course.getLocation()));
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(course);
        }
        List<Pair> result = new ArrayList<>();
        for (List<Course> group : groups.values()) {
            List<Course> theory = group.stream().filter(c -> !isExperimental(c)).toList();
            List<Course> lab = group.stream().filter(TheoryLabBindingSupport::isExperimental).toList();
            if (theory.isEmpty() || lab.isEmpty()) continue;
            if (theory.size() != 1 || lab.size() != 1) {
                throw new BusinessException(4002, "课程“" + group.get(0).getCourseName()
                        + "”的理论实验对应关系不唯一，请检查教学班数据");
            }
            result.add(new Pair(theory.get(0), lab.get(0)));
        }
        return List.copyOf(result);
    }

    public static boolean legalStart(ScheduleRules rules, int start, int total) {
        return rules.isLegalStart(start, total) && rules.partOf(start) == rules.partOf(start + total - 1);
    }

    public static void validatePlacements(List<PlacementDTO> placements, Collection<Course> courses,
            ScheduleRules rules) {
        validatePlacements(placements, courses, rules, true);
    }

    public static void validatePlacements(List<PlacementDTO> placements, Collection<Course> courses,
            ScheduleRules rules, boolean requireTogether) {
        Map<Long, PlacementDTO> first = new HashMap<>();
        for (PlacementDTO p : placements) first.putIfAbsent(p.getCourseId(), p);
        for (Pair pair : pairs(courses)) {
            if (!pair.bound(rules)) continue;
            PlacementDTO theory = first.get(pair.theory().getId());
            PlacementDTO lab = first.get(pair.lab().getId());
            if (theory == null && lab == null) continue;
            boolean changedDuration = (theory != null && theory.getSpan() != pair.theoryUnits())
                    || (lab != null && lab.getSpan() != pair.labUnits());
            if (!requireTogether) {
                if (theory == null || lab == null) throw new BusinessException(4002, "课程“" + pair.theory().getCourseName()
                        + "”的理论与实验须整组移入课表或返回待排池，放入后可手动拆开");
                if (changedDuration) throw new BusinessException(4002, "课程“" + pair.theory().getCourseName()
                        + "”须保留原节数（理论" + pair.theoryUnits() + "节＋实验" + pair.labUnits() + "节）");
                continue;
            }
            if (theory == null || lab == null || !Objects.equals(theory.getDay(), lab.getDay())
                    || theory.getSpan() != pair.theoryUnits() || lab.getSpan() != pair.labUnits()
                    || lab.getStartUnit() != theory.getStartUnit() + theory.getSpan()
                    || !legalStart(rules, theory.getStartUnit(), pair.totalUnits())) {
                throw new BusinessException(4002, "课程“" + pair.theory().getCourseName()
                        + "”已绑定理论实验，须在同一天同一时间段连续安排，理论在前、实验在后（理论"
                        + pair.theoryUnits() + "节＋实验" + pair.labUnits() + "节）");
            }
        }
    }

    private static String text(String value) { return value == null ? "" : value.trim(); }
}
