package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverConfigOverride;
import ai.timefold.solver.core.api.solver.SolverManager;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.*;
import org.springframework.stereotype.Component;

/** Build a feasible seed, then optimize the complete priority order over the full legal range. */
@Component
public class PrioritizedTimetableSolver {
    private final SolverManager<TimetableSolution,Long> manager;
    private final SolverManager<TimetableSolution,Long> overlapManager;
    private final ScoreManager<TimetableSolution,BendableLongScore> scores;
    private final ScheduleSolveTuning tuning;
    private static final org.slf4j.Logger log=org.slf4j.LoggerFactory.getLogger(PrioritizedTimetableSolver.class);

    public PrioritizedTimetableSolver(SolverManager<TimetableSolution,Long> manager,
            ScoreManager<TimetableSolution,BendableLongScore> scores) {
        this(manager,scores,new ScheduleSolveTuning());
    }
    public PrioritizedTimetableSolver(SolverManager<TimetableSolution,Long> manager,
            ScoreManager<TimetableSolution,BendableLongScore> scores,ScheduleSolveTuning tuning) {
        this(manager,scores,tuning,manager);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public PrioritizedTimetableSolver(SolverManager<TimetableSolution,Long> manager,
            ScoreManager<TimetableSolution,BendableLongScore> scores,ScheduleSolveTuning tuning,
            @org.springframework.beans.factory.annotation.Qualifier("overlapSolverManager") SolverManager<TimetableSolution,Long> overlapManager) {
        this.manager=manager;this.scores=scores;this.tuning=tuning;this.overlapManager=overlapManager;
    }
    public int timeoutSeconds(){return tuning.getBudgetSeconds();}
    public int timeoutSeconds(com.icss.backend.modules.system.dto.ScheduleRules rules) {
        if (rules == null || rules.solveTimeLimitMinutes() == null) return timeoutSeconds();
        int minutes = rules.solveTimeLimitMinutes();
        if (minutes < 1 || minutes > 10) throw new IllegalArgumentException("Solve time limit must be 1..10 minutes");
        return minutes * 60;
    }
    int unimprovedSeconds(int budgetSeconds) {
        return Math.min(120, Math.max(tuning.getUnimprovedSeconds(),
                (int) Math.ceil(tuning.getUnimprovedSeconds() * budgetSeconds / 120.0)));
    }
    public boolean useWarmStarts(){return tuning.isWarmStartEnabled();}

    public TimetableSolution solve(long id,TimetableSolution problem,Consumer<TimetableSolution> onBest)
            throws InterruptedException,ExecutionException {
        return solve(id,problem,onBest,phase->{},()->false);
    }

    public TimetableSolution solve(long id,TimetableSolution problem,Consumer<TimetableSolution> onBest,
            Consumer<String> stage,java.util.function.BooleanSupplier stopped) throws InterruptedException,ExecutionException {
        if(problem.getLessons().isEmpty())return search(id,problem,onBest,stage,stopped,0);
        var quality=SemesterQuality.automatic(problem,scores::updateScore);
        if(!quality.eligible(problem))return search(id,problem,onBest,stage,stopped,0);
        return solveSemester(id,problem,onBest,stage,stopped,quality).solution();
    }

    public record SemesterResult(TimetableSolution solution,SemesterQuality.Metrics beforeRepair,int fixed) {}

    public SemesterResult solveTrial(long id,TimetableSolution problem,Consumer<TimetableSolution> onBest,
            Consumer<String> stage,java.util.function.BooleanSupplier stopped,SemesterQuality quality)
            throws InterruptedException,ExecutionException {
        if(id>=0)throw new IllegalArgumentException("Invalid trial id");
        return solveSemester(id,problem,onBest,stage,stopped,quality);
    }

    private SemesterResult solveSemester(long id,TimetableSolution problem,Consumer<TimetableSolution> onBest,
            Consumer<String> stage,java.util.function.BooleanSupplier stopped,SemesterQuality quality)
            throws InterruptedException,ExecutionException {
        long start=System.nanoTime();
        int seconds=timeoutSeconds(problem.getLessons().get(0).getScheduleRules());
        long deadline=start+Duration.ofSeconds(seconds).toNanos();
        var selection=new SemesterSelection(quality,scores::updateScore,stopped);
        var initial=selection.start(problem,start+Duration.ofMillis(Math.min(6000L,seconds*20L)).toNanos());
        if(selection.initial()!=null){
            selection.rebalance(start+Duration.ofMillis(Math.min(12000L,seconds*50L)).toNanos());
            initial=selection.verifiedSeed();
        }
        var seed=selection.initial();
        if(seed!=null)stage.accept("已验证初排，班级空档 "+seed.gaps()+" 节，移动 "+seed.moved()+
                " 个课块，晚课 "+seed.evening()+" 节。后续搜索仅保留这三项和教师跨校区人天均不增加的候选");
        if(stopped.getAsBoolean() || Thread.currentThread().isInterrupted())throw new InterruptedException();
        if(seed!=null && id>=0)onBest.accept(initial);
        long construction=(System.nanoTime()-start)/1_000_000;
        long reserve=Math.min(12000L,Math.max(0,seconds*100L-construction));
        var result=search(id,initial,next->{
            if(selection.observe(next) || id<0)
                onBest.accept(next);
        },stage,stopped,construction+reserve);
        if(stopped.getAsBoolean() || Thread.currentThread().isInterrupted())throw new InterruptedException();
        var chosen=selection.finish(result);
        if(chosen.getScore().initScore()!=0 || chosen.getScore().hardScore(0)!=0)
            return new SemesterResult(chosen,null,0);
        stage.accept("复核班级空档、晚课和已保存课位");
        var before=quality.measure(chosen);
        var improved=SemesterGapRepair.run(quality,chosen,Math.min(deadline,System.nanoTime()+reserve*1_000_000L),stopped);
        if(stopped.getAsBoolean() || Thread.currentThread().isInterrupted())throw new InterruptedException();
        var solution=improved.solution();
        scores.updateScore(solution);
        var diagnostics=new LinkedHashMap<String,Object>(result.getSolverDiagnostics());
        if(seed!=null)diagnostics.put("initialQuality",seed);
        diagnostics.put("constructionMillis",construction);
        diagnostics.put("selectedQuality",quality.measure(solution));
        diagnostics.put("fixedGaps",improved.fixed());
        diagnostics.put("elapsedMillis",(System.nanoTime()-start)/1_000_000);
        solution.setSolverDiagnostics(diagnostics);
        return new SemesterResult(solution,before,improved.fixed());
    }

    private TimetableSolution search(long id,TimetableSolution problem,Consumer<TimetableSolution> onBest,
            Consumer<String> stage,java.util.function.BooleanSupplier stopped,long reserveMillis) throws InterruptedException,ExecutionException {
        long started=System.nanoTime();
        stage.accept("构造可行初解");
        var rules = problem.getLessons().isEmpty() ? null : problem.getLessons().get(0).getScheduleRules();
        int budgetSeconds = timeoutSeconds(rules);
        int idleSeconds = unimprovedSeconds(budgetSeconds);
        long finalDeadline=started+Duration.ofSeconds(budgetSeconds).toNanos()
                -Duration.ofMillis(Math.min(reserveMillis,budgetSeconds*100L)).toNanos();
        long deadline=finalDeadline-Duration.ofMillis(ImportedPositionRepair.reservedMillis(problem,budgetSeconds*1000L)).toNanos();
        var originalWeights=problem.getConstraintWeightOverrides();
        var phases=new ArrayList<Map<String,Object>>();
        var best=new Incumbent(originalWeights,onBest);
        best.offer(problem);
        TimetableSolution candidate=best.value!=null && OverlapFeasibleTermination.reached(best.value)?null:feasibilityProblem(problem);
        if(candidate!=null) {
            TimetableSolution bestSeed=new UnboundTheoryLabSeeder().seed(candidate,Duration.ofSeconds(2));
            if(bestSeed!=null) {
                var score=scores.updateScore(bestSeed);
                if(score.initScore()!=0 || score.hardScore(0)!=0) bestSeed=null;
            }
            if(new DaytimeFeasibilitySeeder().seed(candidate,Duration.ofSeconds(2))) {
                var score=scores.updateScore(candidate);
                if(score.initScore()==0 && score.hardScore(0)==0
                        && (bestSeed==null || score.compareTo(bestSeed.getScore())>0)) bestSeed=candidate;
            }
            if(bestSeed!=null) {
                best.offer(bestSeed);
            }
        }
        if(best.value!=null)problem=TimetableSearchSupport.copy(best.value);
        scores.updateScore(problem);
        if("staged".equals(tuning.getStrategy()) && !OverlapFeasibleTermination.reached(problem)
                && tuning.getFeasibilitySeconds()>0 && remaining(deadline)>5) {
            var focus=TimetableSearchSupport.copy(problem);
            focus.setConstraintWeightOverrides(TimetableSearchSupport.focusedWeights(focus,scores));
            long millis=Math.min(remaining(deadline),Duration.ofSeconds(tuning.getFeasibilitySeconds()).toMillis());
            long phaseStarted=System.nanoTime();
            if(stopped.getAsBoolean())throw new InterruptedException();
            stage.accept("优先消解课程重合");
            var result=overlapManager.solveBuilder().withProblemId(id).withProblem(focus)
                    .withConfigOverride(new SolverConfigOverride<TimetableSolution>().withTerminationConfig(new TerminationConfig()
                            .withSpentLimit(Duration.ofMillis(millis)).withUnimprovedSpentLimit(Duration.ofMillis(millis+1000))
                            .withTerminationClass(OverlapFeasibleTermination.class)))
                    .withBestSolutionConsumer(best::offer).run().getFinalBestSolution();
            best.offer(result);
            phase(phases,"overlap",phaseStarted,result);
            problem=best.value!=null?TimetableSearchSupport.copy(best.value):restore(result,originalWeights);
        }
        long remaining=remaining(deadline);
        if(remaining<5 && best.value!=null)return finish(best.value,started,phases,budgetSeconds,idleSeconds,finalDeadline,onBest);
        long phaseStarted=System.nanoTime();
        scores.updateScore(problem);
        boolean zero=OverlapFeasibleTermination.reached(problem) || "legacy".equals(tuning.getStrategy());
        if(stopped.getAsBoolean())throw new InterruptedException();
        stage.accept("按系统权重优化课表");
        var result=manager.solveBuilder().withProblemId(id).withProblem(problem)
                .withConfigOverride(new SolverConfigOverride<TimetableSolution>().withTerminationConfig(new TerminationConfig()
                        .withSpentLimit(Duration.ofMillis(Math.max(1,remaining))).withUnimprovedSpentLimit(
                                Duration.ofMillis(zero?Math.min(remaining,idleSeconds*1000L):remaining+1000))))
                .withBestSolutionConsumer(best::offer).run().getFinalBestSolution();
        best.offer(result);phase(phases,"preferences",phaseStarted,result);
        return finish(best.value!=null?best.value:restore(result,originalWeights),started,phases,budgetSeconds,idleSeconds,finalDeadline,onBest);
    }

    private long remaining(long deadline){return Math.max(0,(deadline-System.nanoTime())/1_000_000);}
    private TimetableSolution restore(TimetableSolution source,ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides<BendableLongScore> weights) {
        var copy=TimetableSearchSupport.copy(source);copy.setConstraintWeightOverrides(weights);scores.updateScore(copy);return copy;
    }
    private void phase(List<Map<String,Object>> phases,String name,long started,TimetableSolution result) {
        var data=Map.<String,Object>of("phase",name,"elapsedMillis",(System.nanoTime()-started)/1_000_000,"score",result.getScore().toString());
        phases.add(data);log.info("Schedule search phase {}",data);
    }
    private TimetableSolution finish(TimetableSolution result,long started,List<Map<String,Object>> phases,int budgetSeconds,int idleSeconds,
            long deadline,Consumer<TimetableSolution> onBest) {
        long repairStarted=System.nanoTime();
        var repaired=ImportedPositionRepair.repair(result,scores,deadline);
        if(repaired!=result) {
            if(repaired.getScore().compareTo(result.getScore())>0)onBest.accept(repaired);
            result=repaired;
            phase(phases,"imported-position-return",repairStarted,result);
        }
        var diagnostics=new LinkedHashMap<>(result.getSolverDiagnostics());
        diagnostics.put("strategy",tuning.getStrategy());diagnostics.put("budgetSeconds",budgetSeconds);
        diagnostics.put("unimprovedSeconds",idleSeconds);
        diagnostics.put("planningEntities",result.getLessons().size());
        diagnostics.put("pinnedEntities",result.getLessons().stream().filter(l->l.isPinned()).count());
        diagnostics.put("elapsedMillis",(System.nanoTime()-started)/1_000_000);diagnostics.put("phases",List.copyOf(phases));
        result.setSolverDiagnostics(diagnostics);return result;
    }
    private final class Incumbent {
        private volatile TimetableSolution value;
        private final ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides<BendableLongScore> weights;
        private final Consumer<TimetableSolution> consumer;
        Incumbent(ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides<BendableLongScore> weights,Consumer<TimetableSolution> consumer){this.weights=weights;this.consumer=consumer;}
        synchronized void offer(TimetableSolution source) {
            var candidate=restore(source,weights);var score=candidate.getScore();
            if(score.initScore()!=0 || score.hardScore(0)!=0)return;
            if(value==null || score.compareTo(value.getScore())>0){value=candidate;consumer.accept(candidate);}
        }
    }

    /** Optimization owns a negative problem ID, a shared deadline and the visible incumbent. */
    public TimetableSolution solveOptimization(long id,TimetableSolution problem,long budgetMillis,
            Consumer<TimetableSolution> onBest) throws InterruptedException,ExecutionException {
        if(id>=0 || budgetMillis<1)throw new IllegalArgumentException("Invalid optimization budget/id");
        long deadline=System.nanoTime()+Duration.ofMillis(budgetMillis).toNanos();
        long reservedMillis=ImportedPositionRepair.reservedMillis(problem,budgetMillis);
        TimetableSolution incumbent=null;
        var score=scores.updateScore(problem);
        if(score.initScore()==0 && score.hardScore(0)==0)incumbent=problem;
        try {
            long searchMillis=Math.max(1,remaining(deadline)-reservedMillis);
            var result=manager.solveBuilder().withProblemId(id).withProblem(problem)
                    .withConfigOverride(new SolverConfigOverride<TimetableSolution>().withTerminationConfig(new TerminationConfig()
                            .withSpentLimit(Duration.ofMillis(searchMillis)).withUnimprovedSpentLimit(Duration.ofMillis(Math.min(2500,searchMillis)))))
                    .withBestSolutionConsumer(onBest).run().getFinalBestSolution();
            var best=incumbent!=null && scores.updateScore(incumbent).compareTo(scores.updateScore(result))>0?incumbent:result;
            var repaired=ImportedPositionRepair.repair(best,scores,deadline);
            if(repaired!=best && repaired.getScore().compareTo(best.getScore())>0)onBest.accept(repaired);
            return repaired;
        } finally {manager.terminateEarly(id);}
    }
    public void cancelTrial(long id) {
        if(id<0) {
            overlapManager.terminateEarly(id);
            manager.terminateEarly(id);
        }
    }

    public void cancelOptimization(long id){if(id<0)manager.terminateEarly(id);}

    TimetableSolution feasibilityProblem(TimetableSolution source) {
        var lessons=source.getLessons().stream().map(LessonGenerator::copyOf).toList();
        for(var lesson:lessons) {
            if(lesson.isPinned()) continue;
            var range=lesson.getTimeslotRange().stream()
                    .filter(slot -> !TeacherPreferencePeriods.forbidden(lesson,slot,source.getTeacherPreferences())).toList();
            if(range.isEmpty()) return null;
            lesson.setTimeslotRange(range);
        }
        if(!DaytimeCapacityBound.canFit(lessons)) return null;
        var copy=new TimetableSolution(source.getTimeslots(),source.getTeachers(),source.getTeacherPreferences(),
                source.getHistoricalPreferences(),source.getSolveOptions(),lessons);
        copy.setConstraintWeightOverrides(source.getConstraintWeightOverrides());
        return copy;
    }
}
