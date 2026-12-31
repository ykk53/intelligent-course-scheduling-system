package com.icss.backend.modules.schedule.solver;

import java.util.ArrayList;
import java.util.List;

public class ScheduleSolveOptions {

    public static final String TEACHER_COURSE_ADJACENT_DAYS = "同教师不同课程尽量相邻天";
    public static final String PRESERVE_IMPORTED_POSITION = "优先保留已排专业课";
    public static final String FIX_IMPORTED_POSITION = "不改动已排专业课";
    public static final List<String> CONSTRAINT_NAMES = List.of("同课程尽量同天", "连排课程优先",
            "尽量避免周五下午排课", "尽量和历史课表保持一致", "优先排课多的班级", TEACHER_COURSE_ADJACENT_DAYS, PRESERVE_IMPORTED_POSITION, FIX_IMPORTED_POSITION);

    public static ScheduleSolveOptions fromConstraints(List<String> constraints) {
        var result = new ScheduleSolveOptions();
        var names = constraints == null ? List.<String>of() : constraints.stream()
                .filter(java.util.Objects::nonNull).map(String::trim).toList();
        result.setSameCourseSameDayEnabled(names.contains(CONSTRAINT_NAMES.get(0)));
        result.setPreferConsecutiveLessonsEnabled(names.contains(CONSTRAINT_NAMES.get(1)));
        result.setAvoidFridayAfternoonEnabled(names.contains(CONSTRAINT_NAMES.get(2)));
        result.setMatchHistoricalTimetableEnabled(names.contains(CONSTRAINT_NAMES.get(3)));
        result.setPrioritizeHeavyClassesEnabled(names.contains(CONSTRAINT_NAMES.get(4)));
        result.setPreferTeacherCourseAdjacentDaysEnabled(names.contains(TEACHER_COURSE_ADJACENT_DAYS));
        result.setPreserveImportedPositionFirst(names.contains(PRESERVE_IMPORTED_POSITION));
        result.setFixImportedPositions(names.contains(FIX_IMPORTED_POSITION));
        result.validatePriority();
        return result;
    }

    public List<String> toConstraintNames() {
        var result = new ArrayList<String>();
        if (sameCourseSameDayEnabled) result.add(CONSTRAINT_NAMES.get(0));
        if (preferConsecutiveLessonsEnabled) result.add(CONSTRAINT_NAMES.get(1));
        if (avoidFridayAfternoonEnabled) result.add(CONSTRAINT_NAMES.get(2));
        if (matchHistoricalTimetableEnabled) result.add(CONSTRAINT_NAMES.get(3));
        if (prioritizeHeavyClassesEnabled) result.add(CONSTRAINT_NAMES.get(4));
        if (preferTeacherCourseAdjacentDaysEnabled) result.add(TEACHER_COURSE_ADJACENT_DAYS);
        if (preserveImportedPositionFirst) result.add(PRESERVE_IMPORTED_POSITION);
        if (fixImportedPositions) result.add(FIX_IMPORTED_POSITION);
        return List.copyOf(result);
    }

    private boolean sameCourseSameDayEnabled;
    private boolean preferConsecutiveLessonsEnabled;
    private boolean avoidFridayAfternoonEnabled;
    private boolean matchHistoricalTimetableEnabled;
    private boolean prioritizeHeavyClassesEnabled;
    private boolean preferTeacherCourseAdjacentDaysEnabled;
    private boolean preserveImportedPositionFirst;
    private boolean fixImportedPositions;

    public boolean isFixImportedPositions() { return fixImportedPositions; }
    public void setFixImportedPositions(boolean value) { fixImportedPositions = value; }
    public void validatePriority() {
        if (preserveImportedPositionFirst && fixImportedPositions)
            throw new com.icss.backend.common.exception.BusinessException(4001,"排课策略只能选择一项");
    }
    /** Solve-local pins; never change persisted course locks or restore a course from the pool. */
    public void pinImportedPositions(List<com.icss.backend.modules.schedule.entity.Lesson> lessons) {
        validatePriority();
        if (fixImportedPositions) lessons.stream().filter(l -> l.getImportedBaselineDay()!=null
                && l.getImportedBaselineStart()!=null).forEach(l -> l.setPinned(true));
    }

    public boolean isPreserveImportedPositionFirst() { return preserveImportedPositionFirst; }
    public void setPreserveImportedPositionFirst(boolean value) { preserveImportedPositionFirst = value; }

    public boolean isPreferTeacherCourseAdjacentDaysEnabled() {
        return preferTeacherCourseAdjacentDaysEnabled;
    }

    public void setPreferTeacherCourseAdjacentDaysEnabled(boolean value) {
        preferTeacherCourseAdjacentDaysEnabled = value;
    }

    public boolean isPrioritizeHeavyClassesEnabled() {
        return prioritizeHeavyClassesEnabled;
    }

    public void setPrioritizeHeavyClassesEnabled(boolean prioritizeHeavyClassesEnabled) {
        this.prioritizeHeavyClassesEnabled = prioritizeHeavyClassesEnabled;
    }

    public boolean isSameCourseSameDayEnabled() {
        return sameCourseSameDayEnabled;
    }

    public void setSameCourseSameDayEnabled(boolean sameCourseSameDayEnabled) {
        this.sameCourseSameDayEnabled = sameCourseSameDayEnabled;
    }

    public boolean isPreferConsecutiveLessonsEnabled() {
        return preferConsecutiveLessonsEnabled;
    }

    public void setPreferConsecutiveLessonsEnabled(boolean preferConsecutiveLessonsEnabled) {
        this.preferConsecutiveLessonsEnabled = preferConsecutiveLessonsEnabled;
    }

    public boolean isAvoidFridayAfternoonEnabled() {
        return avoidFridayAfternoonEnabled;
    }

    public void setAvoidFridayAfternoonEnabled(boolean avoidFridayAfternoonEnabled) {
        this.avoidFridayAfternoonEnabled = avoidFridayAfternoonEnabled;
    }

    public boolean isMatchHistoricalTimetableEnabled() {
        return matchHistoricalTimetableEnabled;
    }

    public void setMatchHistoricalTimetableEnabled(boolean matchHistoricalTimetableEnabled) {
        this.matchHistoricalTimetableEnabled = matchHistoricalTimetableEnabled;
    }
}
