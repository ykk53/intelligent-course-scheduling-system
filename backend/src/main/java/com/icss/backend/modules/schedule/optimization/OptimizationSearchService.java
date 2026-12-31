package com.icss.backend.modules.schedule.optimization;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import com.icss.backend.modules.schedule.util.TheoryLabBindingSupport;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

/** Bounded staged search; displacement seeds support multi-class dependency chains. */
@Service
public class OptimizationSearchService {
    private final OptimizationTimetable timetables;
    private final PrioritizedTimetableSolver solver;
    private final AtomicLong ids=new AtomicLong(-1);
    private final Map<String,Long> running=new ConcurrentHashMap<>();
    public OptimizationSearchService(OptimizationTimetable timetables,PrioritizedTimetableSolver solver){this.timetables=timetables;this.solver=solver;}
    public void cancel(String token){var id=running.get(token);if(id!=null)solver.cancelOptimization(id);}
    public record Result(List<Candidate> candidates,long elapsedMillis,String conclusion) { }
    public Result search(Snapshot s,long semester,String token,BooleanSupplier cancelled) throws Exception {
        long start=System.nanoTime(),deadline=start+s.request().budgetMillis()*1_000_000;
        Map<String,Candidate> candidates=new ConcurrentHashMap<>();
        List<String> directConflicts=new ArrayList<>();boolean constructed=false;
        Set<Long> original=OptimizationTimetable.positions(s.baselines().workbench()).keySet();
        Set<Long> target=s.catalog().stream().filter(f->f.classes().containsKey(s.request().className())).map(TaskFact::courseId).filter(original::contains).collect(Collectors.toCollection(TreeSet::new));target.removeAll(s.request().lockedCourseIds());
        Set<Long> publicIds=s.catalog().stream().filter(f->f.publicImportId()!=null).map(TaskFact::courseId).collect(Collectors.toSet());
        target.removeAll(publicIds);
        Set<Long> closure=new TreeSet<>(target);closure.addAll(s.request().requestedCourseIds());
        if(s.request().allowCrossClass()) {
            boolean changed=true;while(changed && closure.size()<150) {
                changed=false;var selected=s.catalog().stream().filter(f->closure.contains(f.courseId())).toList();
                for(var f:s.catalog())if(original.contains(f.courseId()) && !s.request().lockedCourseIds().contains(f.courseId())
                        && selected.stream().anyMatch(other->other.teacherId()!=null && Objects.equals(other.teacherId(),f.teacherId()) || !Collections.disjoint(other.classes().keySet(),f.classes().keySet())))changed|=closure.add(f.courseId());
            }
        }
        closure.retainAll(original);closure.removeAll(s.request().lockedCourseIds());closure.removeAll(publicIds);
        List<Set<Long>> scopes=new ArrayList<>();if(s.request().mode()==Mode.INSERT)scopes.add(Set.of());scopes.add(target);if(!closure.equals(target))scopes.add(closure);
        List<Set<Long>> selections=new ArrayList<>();selections.add(s.request().requestedCourseIds());
        if(s.request().mode()==Mode.INSERT && s.request().requestedCourseIds().size()>1) {
            var groups=new ArrayList<Set<Long>>();Set<Long> seen=new HashSet<>();var cs=OptimizationTimetable.courses(s,semester);
            for(var pair:TheoryLabBindingSupport.pairs(cs.values()))if(pair.bound(s.rules()) && s.request().requestedCourseIds().contains(pair.theory().getId())){var group=Set.of(pair.theory().getId(),pair.lab().getId());groups.add(group);seen.addAll(group);}
            for(long id:new TreeSet<>(s.request().requestedCourseIds()))if(seen.add(id))groups.add(Set.of(id));
            if(groups.size()<=6)for(int size=groups.size()-1;size>0;size--)for(int mask=1;mask<(1<<groups.size());mask++)if(Integer.bitCount(mask)==size){Set<Long> subset=new TreeSet<>();for(int g=0;g<groups.size();g++)if((mask&(1<<g))!=0)subset.addAll(groups.get(g));selections.add(subset);}
            else for(var group:groups)selections.add(group);
        }
        outer:for(var selection:selections) {
            for(var scope:scopes) {
                if(cancelled.getAsBoolean() || System.nanoTime()>=deadline)break outer;
                TimetableSolution problem;
                try{problem=timetables.build(s,s.baselines().workbench(),selection,scope,true);constructed=true;}catch(BusinessException e){directConflicts.add(e.getMessage());continue;}
                // Displace all conflicting resources together, retaining all original blocks.
                var seeded=seed(problem,Math.min(deadline,System.nanoTime()+500_000_000L),cancelled,s.request().maxMoves());
                if(seeded!=null){collect(s,seeded,selection,semester,candidates);problem=seeded;}
                if(cancelled.getAsBoolean() || System.nanoTime()>=deadline)break outer;
                // A direct no-movement insertion already meets the smallest scope objective.
                if(scope.isEmpty() && !candidates.isEmpty())continue;
                long remaining=Math.max(1,(deadline-System.nanoTime())/1_000_000);long budget=Math.min(remaining,Math.max(500,Math.min(6000,s.request().budgetMillis()/Math.max(1,scopes.size()))));
                long id=ids.getAndDecrement();running.put(token,id);
                try {
                    var solved=solver.solveOptimization(id,problem,budget,best->{if(!cancelled.getAsBoolean() && candidates.size()<3)collect(s,best,selection,semester,candidates);});
                    if(!cancelled.getAsBoolean())collect(s,solved,selection,semester,candidates);
                } finally {running.remove(token,id);}
                if(candidates.size()>=3)break outer;
            }
            if(!candidates.isEmpty() && candidates.values().stream().anyMatch(c->c.inserted()==s.request().requestedCourseIds().size()))break;
        }
        Comparator<Candidate> preference=Comparator.comparingInt(Candidate::inserted).reversed();
        if(Objects.toString(s.request().requirementsText(),"").contains("尽量少影响其他班"))preference=preference.thenComparingLong(c->c.affectedClasses().stream().filter(name->!name.equals(s.request().className())).count());
        var ordered=candidates.values().stream().sorted(preference.thenComparingInt(Candidate::moved).thenComparingLong(c->c.after().balance())).limit(3).toList();
        long elapsed=(System.nanoTime()-start)/1_000_000;
        return new Result(ordered,elapsed,cancelled.getAsBoolean()?"计算已停止":ordered.isEmpty()?!constructed && !directConflicts.isEmpty()?"锁定或本次范围的硬条件直接冲突："+String.join("；",directConflicts.stream().distinct().limit(3).toList()):"本次范围及限时内未找到合格改善方案；不代表全局无解":"已在本次范围及预算内找到经完整校验的候选；不承诺全局最优或严格最少改动");
    }
    private void collect(Snapshot s,TimetableSolution solution,Set<Long> selection,long semester,Map<String,Candidate> out) {
        var score=timetables.score(solution);if(score.initScore()!=0 || score.hardScore(0)!=0)return;
        try {
            var candidate=timetables.validate(s,timetables.placements(solution),selection,selection.size()<s.request().requestedCourseIds().size()?"部分补入":"改动较少",semester);
            if(s.request().mode()==Mode.BALANCE && candidate.after().balance()>=candidate.before().balance())return;
            if(candidate.formalChanges().isEmpty() && candidate.actualSynchronization().isEmpty() && candidate.publishedSynchronization().isEmpty())return;
            out.putIfAbsent(candidate.hash(),candidate);
        }catch(BusinessException ignored){/* Full validation may reject a search result beyond the movement budget. */}
    }
    private TimetableSolution seed(TimetableSolution source,long deadline,BooleanSupplier cancelled,int maxMoves) {
        var copy=new TimetableSolution(source.getTimeslots(),source.getTeachers(),source.getTeacherPreferences(),source.getHistoricalPreferences(),source.getSolveOptions(),source.getLessons().stream().map(LessonGenerator::copyOf).toList());copy.setConstraintWeightOverrides(source.getConstraintWeightOverrides());
        Map<Long,Timeslot> initial=new HashMap<>();for(var l:copy.getLessons())initial.put(l.getId(),l.getTimeslot());
        int[] nodes={0};
        for(var l:copy.getLessons())if(l.getTimeslot()==null && !place(l,copy.getLessons(),new HashSet<>(),initial,maxMoves,deadline,cancelled,nodes))return null;
        var score=timetables.score(copy);return score.initScore()==0 && score.hardScore(0)==0?copy:null;
    }
    private boolean place(Lesson lesson,List<Lesson> all,Set<Long> path,Map<Long,Timeslot> initial,int maxMoves,long deadline,BooleanSupplier cancelled,int[] nodes) {
        if(++nodes[0]>20000 || System.nanoTime()>=deadline || cancelled.getAsBoolean() || !path.add(lesson.getId()))return false;
        var range=new ArrayList<>(lesson.getTimeslotRange());Timeslot preferred=initial.get(lesson.getId());range.sort(Comparator.comparingInt(t->Objects.equals(t,preferred)?0:1));
        for(var slot:range) {
            Map<Long,Timeslot> saved=new HashMap<>();all.forEach(l->saved.put(l.getId(),l.getTimeslot()));
            var blockers=all.stream().filter(other->other!=lesson && conflicts(lesson,slot,other)).toList();
            if(blockers.stream().anyMatch(other->other.isPinned() || path.contains(other.getId())))continue;
            lesson.setTimeslot(slot);blockers.forEach(other->other.setTimeslot(null));
            boolean ok=true;for(var blocker:blockers)if(!place(blocker,all,new HashSet<>(path),initial,maxMoves,deadline,cancelled,nodes)){ok=false;break;}
            long moved=all.stream().filter(l->initial.get(l.getId())!=null && !Objects.equals(initial.get(l.getId()),l.getTimeslot())).mapToInt(l->l.getBoundLab()==null?1:2).sum();
            if(ok && moved<=maxMoves)return true;
            all.forEach(l->l.setTimeslot(saved.get(l.getId())));
        }return false;
    }
    private boolean conflicts(Lesson a,Timeslot slot,Lesson b) {
        if(b.getTimeslot()==null || !Objects.equals(slot.getDayOfWeek(),b.getTimeslot().getDayOfWeek()) || slot.getPeriodNumber()>b.getEndPeriod() || b.getTimeslot().getPeriodNumber()>slot.getPeriodNumber()+a.getSpanUnits()-1)return false;
        return a.getTeacherId()!=null && Objects.equals(a.getTeacherId(),b.getTeacherId()) || !a.getScheduleRules().allowCourseOverlap() && !Collections.disjoint(a.getClassGroupIdSet(),b.getClassGroupIdSet());
    }
}
