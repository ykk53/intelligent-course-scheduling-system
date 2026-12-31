package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import java.util.*;

public final class TimetableSearchSupport {
    private TimetableSearchSupport(){}
    public static TimetableSolution copy(TimetableSolution source) {
        var copy=new TimetableSolution(source.getTimeslots(),source.getTeachers(),source.getTeacherPreferences(),
                source.getHistoricalPreferences(),source.getSolveOptions(),source.getLessons().stream().map(LessonGenerator::copyOf).toList());
        copy.setConstraintWeightOverrides(source.getConstraintWeightOverrides());
        copy.setSolverDiagnostics(source.getSolverDiagnostics());
        return copy;
    }
    /** Use actual effective weights, including custom multi-level overrides and higher requirements. */
    public static ConstraintWeightOverrides<BendableLongScore> focusedWeights(TimetableSolution source,
            ScoreManager<TimetableSolution,BendableLongScore> scores) {
        Map<String,BendableLongScore> weights=new LinkedHashMap<>();
        var original=source.getConstraintWeightOverrides();
        original.getKnownConstraintNames().forEach(name->weights.put(name,original.getConstraintWeight(name)));
        scores.explain(source).getConstraintMatchTotalMap().values().forEach(total->{
            // Match totals expose penalizing weights with their negative impact sign.
            var weight=total.getConstraintWeight().abs();
            long[] soft=Arrays.copyOf(weight.softScores(),weight.softLevelsSize());
            Arrays.fill(soft,TimetableScorePolicy.overlapLevel(source)+1,soft.length,0);
            weights.put(total.getConstraintName(),BendableLongScore.of(Arrays.copyOf(weight.hardScores(),weight.hardLevelsSize()),soft));
        });
        return ConstraintWeightOverrides.of(weights);
    }
}
