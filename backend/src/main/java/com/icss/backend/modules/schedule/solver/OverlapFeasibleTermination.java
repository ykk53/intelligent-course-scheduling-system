package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.impl.solver.termination.Termination;
import ai.timefold.solver.core.impl.phase.event.PhaseLifecycleListenerAdapter;
import ai.timefold.solver.core.impl.solver.thread.ChildThreadType;
import ai.timefold.solver.core.impl.solver.scope.SolverScope;
import ai.timefold.solver.core.impl.phase.scope.AbstractPhaseScope;

/** End only the focused stage when a complete zero-overlap hard-feasible incumbent exists. */
public final class OverlapFeasibleTermination extends PhaseLifecycleListenerAdapter<TimetableSolution> implements Termination<TimetableSolution> {
    public static boolean reached(Object value) {
        return reached(value,TimetableScorePolicy.OVERLAP);
    }
    public static boolean reached(TimetableSolution solution) {
        return solution != null && reached(solution.getScore(),TimetableScorePolicy.overlapLevel(solution));
    }
    private static boolean reached(Object value,int level) {
        return value instanceof BendableLongScore score && score.initScore()==0 && score.hardScore(0)==0
                && score.softScore(level)==0;
    }
    @Override public boolean isSolverTerminated(SolverScope<TimetableSolution> scope){return reached(scope.getBestSolution());}
    @Override public boolean isPhaseTerminated(AbstractPhaseScope<TimetableSolution> scope){return reached(scope.getSolverScope().getBestSolution());}
    @Override public double calculateSolverTimeGradient(SolverScope<TimetableSolution> scope){return isSolverTerminated(scope)?1:0;}
    @Override public double calculatePhaseTimeGradient(AbstractPhaseScope<TimetableSolution> scope){return isPhaseTerminated(scope)?1:0;}
    @Override public Termination<TimetableSolution> createChildThreadTermination(SolverScope<TimetableSolution> scope,ChildThreadType type){return new OverlapFeasibleTermination();}
}
