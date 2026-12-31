package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

/** Keep a verified incumbent independent of Timefold's lexicographic search. */
final class SemesterSelection {
    private record Ranked(TimetableSolution solution,SemesterQuality.Metrics metrics,BendableLongScore score) {}
    private final SemesterQuality quality;
    private final Function<TimetableSolution,BendableLongScore> score;
    private final BooleanSupplier stopped;
    private Ranked fallback,best;
    private int winningAttempt=-1;
    private TimetableSolution seedInput;

    SemesterSelection(SemesterQuality quality,Function<TimetableSolution,BendableLongScore> score,BooleanSupplier stopped) {
        this.quality=quality;this.score=score;this.stopped=stopped;
    }
    private boolean interrupted(){return stopped.getAsBoolean() || Thread.currentThread().isInterrupted();}
    private Ranked rank(TimetableSolution solution){
        return new Ranked(solution,quality.measure(solution),solution.getScore());
    }
    private boolean verified(Ranked option){
        try {
            return ScheduleOverlapDetails.measure(option.solution.getLessons()).unresolvedUnits()==0
                    && quality.verify().apply(option.solution).isFeasible();
        } catch(BusinessException rejected){
            return false;
        }
    }

    TimetableSolution start(TimetableSolution input,long deadline){
        if(!quality.eligible(input) || interrupted())return input;
        var options=new ArrayList<Ranked>();
        var attempts=new IdentityHashMap<TimetableSolution,Integer>();
        boolean warm=input.getSolverDiagnostics().containsKey("warmStartSource");
        var base=input;
        if(warm || quality.reuseParent()){
            var previous=TimetableSearchSupport.copy(input);
            score.apply(previous);
            if(OverlapFeasibleTermination.reached(previous))options.add(rank(previous));
            if(warm && !quality.reuseParent()){
                base=TimetableSearchSupport.copy(input);
                for(var lesson:base.getLessons())if(!lesson.isPinned()){
                    var home=quality.saved().get(SemesterQuality.course(lesson));
                    lesson.setTimeslot(home==null?null:lesson.getTimeslotRange().stream().filter(home::matches).findFirst().orElse(null));
                }
            }
        }
        for(int i=0;!quality.reuseParent() && i<12 && !interrupted() && System.nanoTime()<deadline;i++){
            var trial=SemesterPositionSeeder.build(base,i,deadline,stopped);
            if(trial==null)continue;
            score.apply(trial);
            if(OverlapFeasibleTermination.reached(trial)){
                options.add(rank(trial));
                attempts.put(trial,i);
            }
        }
        options.sort(Comparator.comparingInt((Ranked r)->r.metrics.gaps()).thenComparingInt(r->r.metrics.moved())
                .thenComparingInt(r->r.metrics.evening()).thenComparing(Ranked::score,Comparator.reverseOrder()));
        for(var option:options){
            if(interrupted())break;
            if(verified(option)){
                winningAttempt=attempts.getOrDefault(option.solution,-1);
                seedInput=base;
                fallback=best=option;
                return TimetableSearchSupport.copy(option.solution);
            }
            if(System.nanoTime()>=deadline)break;
        }
        return input;
    }

    void rebalance(long deadline){
        if(winningAttempt<0 || interrupted() || System.nanoTime()>=deadline)return;
        var solution=SemesterPositionSeeder.rebalance(seedInput,winningAttempt,deadline,stopped);
        if(solution==null || interrupted())return;
        var updated=score.apply(solution);
        if(updated.compareTo(best.score)<=0 || !SemesterGapRepair.preservesLevels(updated,best.score))return;
        var option=rank(solution);
        if(option.metrics.within(best.metrics) && verified(option))fallback=best=option;
    }

    TimetableSolution verifiedSeed(){
        var copy=TimetableSearchSupport.copy(fallback.solution);
        copy.setScore(fallback.score);
        return copy;
    }

    SemesterQuality.Metrics initial(){return fallback==null?null:fallback.metrics;}

    synchronized boolean observe(TimetableSolution solution){
        if(best==null)return true;
        if(interrupted() || !OverlapFeasibleTermination.reached(solution)
                || solution.getScore().compareTo(best.score)<=0
                || solution.getScore().softScore(TimetableScorePolicy.TEACHER_CAMPUS)
                    <best.score.softScore(TimetableScorePolicy.TEACHER_CAMPUS))return false;
        var next=rank(solution);
        if(!next.metrics.within(best.metrics))return false;
        var retained=TimetableSearchSupport.copy(solution);
        retained.setScore(next.score);
        best=new Ranked(retained,next.metrics,next.score);
        return true;
    }

    synchronized TimetableSolution finish(TimetableSolution result){
        if(fallback==null)return result;
        observe(result);
        return best!=fallback && verified(best)?best.solution:fallback.solution;
    }
}
