package com.icss.backend.modules.schedule.config;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.constructionheuristic.ConstructionHeuristicPhaseConfig;
import ai.timefold.solver.core.config.solver.EnvironmentMode;
import ai.timefold.solver.core.config.heuristic.selector.move.MoveSelectorConfig;
import ai.timefold.solver.core.config.heuristic.selector.move.composite.CartesianProductMoveSelectorConfig;
import ai.timefold.solver.core.config.heuristic.selector.move.composite.UnionMoveSelectorConfig;
import ai.timefold.solver.core.config.heuristic.selector.move.generic.ChangeMoveSelectorConfig;
import ai.timefold.solver.core.config.heuristic.selector.move.generic.SwapMoveSelectorConfig;
import ai.timefold.solver.core.config.heuristic.selector.move.factory.MoveListFactoryConfig;
import ai.timefold.solver.core.config.heuristic.selector.common.SelectionCacheType;
import ai.timefold.solver.core.config.localsearch.LocalSearchPhaseConfig;
import ai.timefold.solver.core.config.localsearch.LocalSearchType;
import ai.timefold.solver.core.config.solver.SolverConfig;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.solver.LessonTimeslotOverflowMoveFilter;
import com.icss.backend.modules.schedule.solver.TimetableConstraintProvider;
import com.icss.backend.modules.schedule.solver.TimetableSolution;
import com.icss.backend.modules.schedule.solver.UnboundTheoryLabMoveFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.ArrayList;

@Configuration
public class TimefoldConfig {
    @org.springframework.beans.factory.annotation.Value("${schedule.solve.random-seed:20260519}")
    private long randomSeed=20260519L;
    @org.springframework.beans.factory.annotation.Value("${schedule.solve.directed-moves-enabled:true}")
    private boolean directedMovesEnabled=true;

    @Bean
    public SolverConfig solverConfig() {
        return searchConfig(false);
    }

    private SolverConfig searchConfig(boolean directed) {
        var selectors=new ArrayList<MoveSelectorConfig<?>>();
        selectors.addAll(java.util.List.of(
                        new ChangeMoveSelectorConfig()
                                .withFilterClass(LessonTimeslotOverflowMoveFilter.class),
                        new SwapMoveSelectorConfig()
                                .withFilterClass(LessonTimeslotOverflowMoveFilter.class),
                        // Joint changes let the solver relocate a block and fill the opening slot in one step.
                        jointChanges(2, 1.0),
                        jointChanges(3, 0.5),
                        new MoveListFactoryConfig().withMoveListFactoryClass(UnboundTheoryLabMoveFactory.class)
                                .withCacheType(SelectionCacheType.PHASE)));
        if(directed)selectors.add(new MoveListFactoryConfig()
                .withMoveListFactoryClass(com.icss.backend.modules.schedule.solver.ConflictRepairMoveFactory.class)
                .withCacheType(SelectionCacheType.STEP).withFixedProbabilityWeight(2.0));
        UnionMoveSelectorConfig moves = new UnionMoveSelectorConfig().withMoveSelectors(selectors.toArray(MoveSelectorConfig[]::new));

        return new SolverConfig()
                .withSolutionClass(TimetableSolution.class)
                .withEntityClasses(Lesson.class)
                .withConstraintProviderClass(TimetableConstraintProvider.class)
                .withEnvironmentMode(EnvironmentMode.REPRODUCIBLE)
                .withRandomSeed(randomSeed)
                .withPhases(
                        new ConstructionHeuristicPhaseConfig(),
                        new LocalSearchPhaseConfig()
                                .withLocalSearchType(LocalSearchType.TABU_SEARCH)
                                .withMoveSelectorConfig(moves)
                )
                .withTerminationConfig(new TerminationConfig()
                        // A feasible construction is only the starting point; soft rewards may be positive.
                        .withUnimprovedSpentLimit(Duration.ofSeconds(10))
                        .withSpentLimit(Duration.ofMinutes(2)));
    }

    private CartesianProductMoveSelectorConfig jointChanges(int size, double samplingWeight) {
        var changes = new ArrayList<MoveSelectorConfig<?>>(size);
        for (int index = 0; index < size; index++) {
            changes.add(new ChangeMoveSelectorConfig().withFilterClass(LessonTimeslotOverflowMoveFilter.class));
        }
        return new CartesianProductMoveSelectorConfig().withIgnoreEmptyChildIterators(false)
                .withMoveSelectors(changes.toArray(MoveSelectorConfig[]::new))
                .withFixedProbabilityWeight(samplingWeight);
    }

    @Bean
    public SolverFactory<TimetableSolution> solverFactory(SolverConfig solverConfig) {
        return SolverFactory.create(solverConfig);
    }

    @Bean
    @org.springframework.context.annotation.Primary
    public SolverManager<TimetableSolution, Long> solverManager(
            SolverFactory<TimetableSolution> solverFactory) {
        return SolverManager.create(solverFactory);
    }

    /** Dedicated neighborhood for overlap repair; normal preferences and table optimization keep their original moves. */
    @Bean(destroyMethod="close")
    public SolverManager<TimetableSolution,Long> overlapSolverManager() {
        return SolverManager.create(SolverFactory.create(searchConfig(directedMovesEnabled)));
    }

    @Bean
    public ScoreManager<TimetableSolution, BendableLongScore> scoreManager(
            SolverFactory<TimetableSolution> solverFactory) {
        return ScoreManager.create(solverFactory);
    }
}
