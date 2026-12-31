package com.icss.backend.modules.schedule.requirements;

import com.icss.backend.modules.schedule.entity.Lesson;
import java.util.List;
import java.util.Set;

/** Server compiled immutable fact. IDs denote course-backed teaching tasks, never model authority. */
public record RequirementRule(String id, Kind kind, Direction direction, Priority priority,
        Strength strength, String scopeRef, Set<Long> courseIds, Set<Long> classIds,
        Set<Integer> cells, int level, int weight, List<String> evidence, String origin,
        Priority suggestedPriority, String reason) {
    public enum Kind { FORBID_TIME, ALLOW_TIME_ONLY, PREFER_TIME, SAME_COURSE_DAY, CONSECUTIVE, DAILY_BALANCE, INTRA_PART_GAP }
    public enum Direction { PREFER, AVOID }
    public enum Priority { MUST, SPECIAL, REGULAR }
    public enum Strength { NORMAL, STRONG, FOCUS }

    public RequirementRule {
        courseIds = Set.copyOf(courseIds); classIds = Set.copyOf(classIds);
        cells = Set.copyOf(cells); evidence = List.copyOf(evidence);
    }
    public boolean time() { return kind == Kind.FORBID_TIME || kind == Kind.ALLOW_TIME_ONLY || kind == Kind.PREFER_TIME; }
    public boolean matches(Lesson lesson) {
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getCourse() != null
                && courseIds.contains(lesson.getTeachingTask().getCourse().getId());
    }
    public int violations(Lesson lesson, int day, int start, int span) {
        if (!time() || !matches(lesson)) return 0;
        int count = 0;
        for (int p = start; p < start + span; p++) {
            boolean hit = cells.contains(cell(day, p));
            if ((kind == Kind.FORBID_TIME || kind == Kind.PREFER_TIME && direction == Direction.AVOID) ? hit : !hit) count++;
        }
        return count;
    }
    public int violations(Lesson lesson) {
        return lesson.getTimeslot() == null ? 0 : violations(lesson, lesson.getTimeslot().getDayOfWeek(),
                lesson.getTimeslot().getPeriodNumber(), lesson.getSpanUnits());
    }
    public static int cell(int day, int period) { return day * 100 + period; }
}
