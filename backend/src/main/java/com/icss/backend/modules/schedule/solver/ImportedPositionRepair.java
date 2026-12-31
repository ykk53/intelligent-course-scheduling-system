package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.modules.schedule.entity.Lesson;
import java.util.Comparator;
import java.util.LinkedHashMap;

/** Bounded, score-checked returns to this solve's saved imported positions. */
public final class ImportedPositionRepair {
    private ImportedPositionRepair() { }

    public static long reservedMillis(TimetableSolution problem, long budgetMillis) {
        return enabled(problem) ? Math.min(5000, budgetMillis / 10) : 0;
    }

    public static TimetableSolution repair(TimetableSolution source,
            ScoreManager<TimetableSolution, BendableLongScore> scores, long deadlineNanos) {
        if (!enabled(source) || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadlineNanos) return source;
        var result = TimetableSearchSupport.copy(source);
        var accepted = scores.updateScore(result);
        if (accepted.initScore() != 0 || accepted.hardScore(0) != 0) return source;
        var candidates = result.getLessons().stream().filter(ImportedPositionRepair::eligible)
                .sorted(Comparator.comparing(l -> l.getTeachingTask().getCourse().getId())).toList();
        int attempts = 0, returned = 0, passes = 0;
        boolean improved = true, completed = false;
        long started = System.nanoTime();
        while (improved && !Thread.currentThread().isInterrupted() && System.nanoTime() < deadlineNanos) {
            improved = false;
            passes++;
            for (var lesson : candidates) {
                if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadlineNanos) break;
                var previous = lesson.getTimeslot();
                if (previous == null || previous.getDayOfWeek().equals(lesson.getImportedBaselineDay())
                        && previous.getPeriodNumber().equals(lesson.getImportedBaselineStart())) continue;
                var target = lesson.getTimeslotRange().stream().filter(slot ->
                        slot.getDayOfWeek().equals(lesson.getImportedBaselineDay())
                                && slot.getPeriodNumber().equals(lesson.getImportedBaselineStart())).findFirst();
                if (target.isEmpty() || !lesson.getScheduleRules().isLegalStart(
                        target.get().getPeriodNumber(), lesson.getSpanUnits())) continue;
                attempts++;
                boolean keep = false;
                lesson.setTimeslot(target.get());
                try {
                    var score = scores.updateScore(result);
                    if (score.initScore() == 0 && score.hardScore(0) == 0 && score.compareTo(accepted) > 0) {
                        accepted = score;
                        returned++;
                        improved = true;
                        keep = true;
                    }
                } finally {
                    if (!keep) lesson.setTimeslot(previous);
                    result.setScore(accepted);
                }
            }
            if (!improved && !Thread.currentThread().isInterrupted() && System.nanoTime() < deadlineNanos) completed = true;
        }
        var diagnostics = new LinkedHashMap<String, Object>(result.getSolverDiagnostics());
        diagnostics.put("importedPositionRepair", java.util.Map.of("attempts", attempts, "returnedCourses", returned,
                "passes", passes, "completed", completed, "elapsedMillis", (System.nanoTime() - started) / 1_000_000));
        result.setSolverDiagnostics(diagnostics);
        return result;
    }

    private static boolean enabled(TimetableSolution problem) {
        return problem != null && TimetableScorePolicy.importedFirst(problem) && !TimetableScorePolicy.importedFixed(problem)
                && problem.getLessons() != null && problem.getLessons().stream().anyMatch(ImportedPositionRepair::eligible);
    }

    private static boolean eligible(Lesson lesson) {
        return !lesson.isPinned() && lesson.getBoundLab() == null && lesson.getImportedBaselineDay() != null
                && lesson.getImportedBaselineStart() != null && lesson.getTeachingTask() != null
                && lesson.getTeachingTask().getCourse() != null && lesson.getTeachingTask().getCourse().isTaskScheduled()
                && !lesson.getTeachingTask().getCourse().isPublicCourse()
                && !lesson.getTeachingTask().getCourse().isImportPositionLocked();
    }
}
