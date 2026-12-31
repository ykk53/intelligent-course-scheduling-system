package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import java.util.Comparator;

public class LessonDifficultyComparator implements Comparator<Lesson> {

    @Override
    public int compare(Lesson a, Lesson b) {
        if (a == null && b == null) return 0;
        if (a == null) return 1;
        if (b == null) return -1;

        // Timefold reverses this comparator for decreasing difficulty: a larger load must compare greater.
        int loadDiff = Integer.compare(a.getClassLoadPriority(), b.getClassLoadPriority());
        if (loadDiff != 0) return loadDiff;

        int spanDiff = Integer.compare(
                b.getSpanUnits() != null ? b.getSpanUnits() : 1,
                a.getSpanUnits() != null ? a.getSpanUnits() : 1);
        if (spanDiff != 0) return spanDiff;

        int studentDiff = Integer.compare(
                b.getStudentCount() != null ? b.getStudentCount() : 0,
                a.getStudentCount() != null ? a.getStudentCount() : 0);
        if (studentDiff != 0) return studentDiff;

        int groupsA = a.getClassGroupIds() != null
                ? a.getClassGroupIds().split(",").length : 0;
        int groupsB = b.getClassGroupIds() != null
                ? b.getClassGroupIds().split(",").length : 0;
        return Integer.compare(groupsB, groupsA);
    }
}
