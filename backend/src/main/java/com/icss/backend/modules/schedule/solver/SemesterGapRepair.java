package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;

import java.util.*;
import java.util.function.BooleanSupplier;

/** Local, bounded refinement of a fully verified solution. Never mutate the incumbent or its snapshot. */
final class SemesterGapRepair {
    record Result(TimetableSolution solution,int fixed) {}
    private record Hole(long group,int day,int period) {}
    private final SemesterQuality quality;
    private final long deadline;
    private long phaseEnd;
    private final BooleanSupplier stopped;
    private final TimetableSolution copy;
    private final List<Lesson> movable;
    private final BendableLongScore minimum;
    private final long unresolved,overlap;
    private final Set<Hole> fixed;
    private TimetableSolution best;
    private SemesterQuality.Metrics limits;
    private Set<Hole> holes;

    static Result run(SemesterQuality quality,TimetableSolution source,long deadline,BooleanSupplier stopped) {
        if(stopped.getAsBoolean() || System.nanoTime()>=deadline)return new Result(source,0);
        return new SemesterGapRepair(quality,source,deadline,stopped).refine();
    }

    private SemesterGapRepair(SemesterQuality quality,TimetableSolution source,long deadline,BooleanSupplier stopped) {
        this.quality=quality;this.deadline=deadline;this.stopped=stopped;
        best=source;limits=quality.measure(source);minimum=quality.verify().apply(source);
        copy=TimetableSearchSupport.copy(source);
        var conflicts=ScheduleOverlapDetails.measure(copy.getLessons());
        unresolved=conflicts.unresolvedUnits();
        overlap=conflicts.units();
        movable=copy.getLessons().stream().filter(l->!l.isPinned())
                .sorted(Comparator.comparingLong(SemesterQuality::course)).toList();
        holes=holes(false);
        fixed=holes(true);
        fixed.retainAll(holes);
        fixed.removeIf(h->movable.stream().anyMatch(l->l.getClassGroupIdSet().contains(h.group())
                && l.getTimeslotRange().stream().anyMatch(t->covers(l,t,h) && !blockedByFixed(l,t))));
    }

    private Result refine() {
        if(holes.size()!=limits.gaps())return new Result(best,0);
        long start=System.nanoTime();
        phaseEnd=start+Math.max(0,deadline-start)/2;
        // First return displaced courses where the vacated resource can be recovered safely.
        for(var lesson:movable) {
            if(expired())break;
            var anchor=quality.saved().get(SemesterQuality.course(lesson));
            if(anchor==null || anchor.matches(lesson.getTimeslot()))continue;
            for(var slot:lesson.getTimeslotRange())if(anchor.matches(slot)) {
                attempt(lesson,slot,false);
                break;
            }
        }
        phaseEnd=deadline;
        // A filled hole or a shifted boundary can change what is reachable in the next pass.
        int before;
        do {
            before=holes.size();
            for(var hole:List.copyOf(holes)) {
                if(expired())break;
                if(fixed.contains(hole) || !holes.contains(hole))continue;
                close(hole);
            }
        } while(holes.size()<before && !expired());
        // Use only the remaining allowance for direct evening-to-day moves.
        for(var lesson:movable) {
            if(expired())break;
            if(copy.getLessons().get(0).getScheduleRules().partOf(lesson.getEndPeriod())!=2)continue;
            for(var target:lesson.getTimeslotRange()) {
                if(expired())break;
                if(copy.getLessons().get(0).getScheduleRules().partOf(target.getPeriodNumber()+lesson.getSpanUnits()-1)==2)continue;
                boolean blocked=false;
                for(var other:copy.getLessons())if(conflict(lesson,target,other)){blocked=true;break;}
                if(blocked)continue;
                var previous=lesson.getTimeslot();
                lesson.setTimeslot(target);
                if(accept(Goal.DAYTIME))break;
                lesson.setTimeslot(previous);
            }
        }
        return new Result(best,fixed.size());
    }

    private boolean expired(){return stopped.getAsBoolean() || Thread.currentThread().isInterrupted() || System.nanoTime()>=phaseEnd;}
    private Set<Hole> holes(boolean pinnedOnly) {
        record Row(long group,int day,int part) {}
        Map<Row,BitSet> occupied=new LinkedHashMap<>();
        for(var l:copy.getLessons()) {
            if(pinnedOnly && !l.isPinned())continue;
            var time=l.getTimeslot();
            for(long group:l.getClassGroupIdSet())for(int p=time.getPeriodNumber();p<=l.getEndPeriod();p++){
                var row=new Row(group,time.getDayOfWeek(),copy.getLessons().get(0).getScheduleRules().partOf(p));
                occupied.computeIfAbsent(row,key->new BitSet()).set(p);
            }
        }
        Set<Hole> result=new LinkedHashSet<>();
        occupied.forEach((row,bits)->{
            for(int p=bits.nextClearBit(bits.nextSetBit(0));p<bits.length();p=bits.nextClearBit(p+1))
                result.add(new Hole(row.group(),row.day(),p));
        });
        return result;
    }

    private static boolean covers(Lesson l,Timeslot t,Hole hole) {
        return t.getDayOfWeek()==hole.day() && t.getPeriodNumber()<=hole.period()
                && t.getPeriodNumber()+l.getSpanUnits()>hole.period();
    }

    private void close(Hole hole) {
        // Fill the missing unit first, then try relocating an adjacent block.
        for(boolean fill:List.of(true,false))for(var lesson:movable) {
            if(expired())return;
            if(!lesson.getClassGroupIdSet().contains(hole.group()))continue;
            var from=lesson.getTimeslot();
            if(!fill && (from.getDayOfWeek()!=hole.day() ||
                    (lesson.getEndPeriod()!=hole.period()-1 && from.getPeriodNumber()!=hole.period()+1)))continue;
            for(var target:lesson.getTimeslotRange()){
                if(expired())return;
                if(covers(lesson,target,hole)==fill && !same(from,target) && attempt(lesson,target,true))return;
            }
        }
    }

    private static boolean same(Timeslot a,Timeslot b) {
        return a.getDayOfWeek().equals(b.getDayOfWeek()) && a.getPeriodNumber().equals(b.getPeriodNumber());
    }
    private static boolean conflict(Lesson l,Timeslot slot,Lesson other) {
        if(other==l || !other.getTimeslot().getDayOfWeek().equals(slot.getDayOfWeek())
                || other.getEndPeriod()<slot.getPeriodNumber()
                || other.getTimeslot().getPeriodNumber()>=slot.getPeriodNumber()+l.getSpanUnits())return false;
        return l.getTeacherId()!=null && l.getTeacherId()>0 && l.getTeacherId().equals(other.getTeacherId())
                || !Collections.disjoint(l.getClassGroupIdSet(),other.getClassGroupIdSet());
    }
    private boolean blockedByFixed(Lesson lesson,Timeslot target) {
        for(var other:copy.getLessons())if(other.isPinned() && conflict(lesson,target,other))return true;
        return false;
    }
    private boolean attempt(Lesson lesson,Timeslot target,boolean gap) {
        Lesson blocker=null;
        for(var other:copy.getLessons())if(conflict(lesson,target,other)){
            if(other.isPinned() || blocker!=null)return false;
            blocker=other;
        }
        var from=lesson.getTimeslot();
        var previous=blocker==null?null:blocker.getTimeslot();
        boolean accepted=false;
        lesson.setTimeslot(target);
        try {
            var goal=gap?Goal.CLOSE:Goal.RETURN;
            if(blocker==null){
                accepted=accept(goal);
                return accepted;
            }
            // Move at most one displaced block. Each trial uses its own legal range, including bound labs.
            var range=new ArrayList<>(blocker.getTimeslotRange());
            range.sort(Comparator.comparingInt(t->same(t,from)?0:1));
            for(var slot:range) {
                if(expired())return false;
                if(same(previous,slot))continue;
                boolean clear=true;
                for(var other:copy.getLessons())if(conflict(blocker,slot,other)){clear=false;break;}
                if(!clear)continue;
                blocker.setTimeslot(slot);
                if(accept(goal)){
                    accepted=true;
                    return true;
                }
            }
            return false;
        } finally {
            if(!accepted) {
                lesson.setTimeslot(from);
                if(blocker!=null)blocker.setTimeslot(previous);
            }
        }
    }

    // The normal score is lexicographic. A win at an early level must not hide a regression below it.
    static boolean preservesLevels(BendableLongScore score,BendableLongScore minimum) {
        if(!score.isFeasible() || score.initScore()!=0 || score.softLevelsSize()!=minimum.softLevelsSize())return false;
        for(int level=0;level<minimum.softLevelsSize();level++)
            if(score.softScore(level)<minimum.softScore(level))return false;
        return true;
    }

    private enum Goal { RETURN, CLOSE, DAYTIME }
    private boolean accept(Goal goal) {
        if(expired())return false;
        var next=holes(false);
        if(!holes.containsAll(next) || goal==Goal.CLOSE && next.size()>=holes.size())return false;
        var metrics=quality.measure(copy);
        if(metrics.gaps()!=next.size() || !metrics.within(limits) || expired())return false;
        if(goal==Goal.RETURN && metrics.moved()>=limits.moved())return false;
        if(goal==Goal.DAYTIME && metrics.evening()>=limits.evening())return false;
        try {
            var score=quality.verify().apply(copy);
            if(!preservesLevels(score,minimum) || expired())return false;
            var conflicts=ScheduleOverlapDetails.measure(copy.getLessons());
            if(conflicts.units()>overlap || conflicts.unresolvedUnits()>unresolved || expired())return false;
            holes=next;limits=metrics;best=TimetableSearchSupport.copy(copy);
            best.setScore(score);
            return true;
        } catch(BusinessException rejected) {
            return false;
        }
    }
}
