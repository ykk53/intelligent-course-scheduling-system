package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.optimization.*;
import com.icss.backend.modules.schedule.solver.*;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.agent.task.TaskContracts.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

/** No job registration, JPA entities or formal schedule writers on the search path. */
@Service
public class TaskTrials {
    private final OptimizationTimetable tables;
    private final PrioritizedTimetableSolver solver;
    private final Map<UUID,Long> running=new ConcurrentHashMap<>();
    private final AtomicLong ids=new AtomicLong(Long.MIN_VALUE);
    public TaskTrials(OptimizationTimetable tables,PrioritizedTimetableSolver solver) {
        this.tables=tables;this.solver=solver;
    }
    public void stop(UUID run) {
        var id=running.get(run);
        if(id!=null)solver.cancelTrial(id);
    }
    public TimetableSolution build(Snapshot s) {
        var movable=new TreeSet<>(OptimizationTimetable.positions(s.baselines().saved()).keySet());
        movable.removeAll(s.request().lockedCourseIds());
        var result=tables.build(s,s.baselines().saved(),s.request().requestedCourseIds(),movable,true);
        if(result.getLessons().isEmpty())throw invalid("没有可试排的课块");
        return result;
    }
    public Snapshot solve(Snapshot s,long semester,UUID run,BooleanSupplier stopped,Consumer<String> progress)
            throws Exception {
        return solve(s,semester,run,stopped,progress,null);
    }
    static Snapshot retarget(Snapshot prior,String goal) {
        var req=prior.request();
        var changed=new Prepare(req.sessionId(),UUID.randomUUID().toString(),req.semesterCode(),req.mode(),req.className(),
                req.requestedCourseIds(),req.lockedCourseIds(),req.allowCrossClass(),req.maxMoves(),req.budgetMillis(),
                TrialPolicy.parse(goal).remaining(),null);
        return new Snapshot(prior.version(),changed,prior.baselines(),prior.rules(),prior.currentRules(),prior.catalog(),
                prior.slots(),prior.preferences(),prior.inheritedRequirements(),prior.inheritedRequirements(),prior.solveOptions(),
                prior.history(),List.of(),List.of(),null,null,null,0,null);
    }
    boolean seed(TimetableSolution problem,Snapshot s,Candidate parent,long semester) {
        try {
            var checked=tables.validate(s,parent.placements(),s.request().requestedCourseIds(),"初始解核验",semester);
            verifyScope(s,checked);
            var positions=OptimizationTimetable.positions(checked.placements());
            var starts=new ArrayList<com.icss.backend.modules.schedule.entity.Timeslot>();
            for(var lesson:problem.getLessons()) {
                var p=positions.get(OptimizationTimetable.course(lesson));
                if(p==null || lesson.getBoundLab()!=null)return false;
                var slot=lesson.getTimeslotRange().stream().filter(v->v.getDayOfWeek()==OptimizationTimetable.DAYS.indexOf(p.getDay())+1
                        && v.getPeriodNumber().equals(p.getStartUnit())).findFirst();
                if(slot.isEmpty())return false;
                starts.add(slot.get());
            }
            for(int i=0;i<starts.size();i++)problem.getLessons().get(i).setTimeslot(starts.get(i));
            return true;
        } catch(BusinessException rejected) {
            return false;
        }
    }
    Snapshot solve(Snapshot s,long semester,UUID run,BooleanSupplier stopped,Consumer<String> progress,Candidate parent)
            throws Exception {
        long start=System.nanoTime();
        long id=ids.incrementAndGet();
        var problem=build(s);
        boolean parentSeeded=parent!=null && seed(problem,s,parent,semester);
        if(parent!=null)progress.accept(parentSeeded
                ?"父候选满足新要求，沿用其位置作为搜索起点并重新评分":"父候选未通过复用检查，按当前规则重新搜索");
        long seconds=solver.timeoutSeconds(s.rules());
        progress.accept("原生求解预算 "+seconds+" 秒，规划 "+problem.getLessons().size()+" 个课块，固定 "+
                problem.getLessons().stream().filter(l->l.isPinned()).count()+" 个");
        var last=new AtomicLong(-3);
        running.put(run,id);
        try {
            if(stopped.getAsBoolean())throw new InterruptedException();
            var saved=new HashMap<Long,SemesterQuality.Position>();
            OptimizationTimetable.positions(s.baselines().workbench()).forEach((course,p)->
                    saved.put(course,new SemesterQuality.Position(OptimizationTimetable.DAYS.indexOf(p.getDay())+1,p.getStartUnit())));
            var quality=new SemesterQuality(saved,s.undoOfId()==null && Boolean.TRUE.equals(s.request().allowCrossClass()),
                    parentSeeded,solution->ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore
                            .parseScore(verify(s,semester,solution).score()));
            var improved=solver.solveTrial(id,problem,best->{
                long elapsed=(System.nanoTime()-start)/1_000_000_000;
                if(!stopped.getAsBoolean() && elapsed-last.get()>=3) {
                    last.set(elapsed);
                    progress.accept("已用 "+elapsed+" 秒，较优解已分配 "+best.getLessons().stream()
                            .filter(l->l.getTimeslot()!=null).count()+" 个规划块，硬约束得分 "+best.getScore().hardScore(0));
                }
            },progress,stopped,quality);
            if(stopped.getAsBoolean())throw new InterruptedException();
            var candidate=improved.beforeRepair();
            if(candidate==null)throw invalid("本次范围和时间内未找到满足硬约束的完整课表，可调整要求或再次试排");
            var selected=verify(s,semester,improved.solution());
            String summary="已按原生规则复核范围、锁定位置与硬约束。收尾前后班级空档 "+candidate.gaps()+
                    " → "+selected.after().gaps()+" 节，移动 "+candidate.moved()+" → "+selected.moved()+
                    " 个课块，晚课 "+candidate.evening()+" → "+selected.after().eveningUnits()+" 节"+
                    (improved.fixed()>0?"。其中 "+improved.fixed()+" 节空档位于固定课之间，未找到长度及课位匹配的可移动课块":"");
            return s.withCandidates(List.of(selected),(System.nanoTime()-start)/1_000_000,summary);
        } finally {running.remove(run,id);}
    }
    private Candidate verify(Snapshot s,long semester,TimetableSolution solution) {
        var candidate=tables.validate(s,tables.placements(solution),s.request().requestedCourseIds(),"完整试排",semester);
        verifyScope(s,candidate);
        return candidate;
    }
    static void verifyScope(Snapshot s,Candidate c) {
        if(s.undoOfId()!=null)return;
        if(!c.includedCourseIds().equals(s.request().requestedCourseIds()))throw invalid("试排没有覆盖所有指定课块");
        if(!s.request().allowCrossClass()) {
            for(var changes:List.of(c.formalChanges(),c.actualSynchronization(),c.publishedSynchronization()))
                if(changes.stream().anyMatch(change->!change.classes().equals(List.of(s.request().className()))))
                    throw invalid("同步将影响其他班级，已停止。请先核对已保存、实际和发布课表");
        }
    }
    public ScheduleOverlapDetails.Report overlap(Snapshot s,Candidate candidate) {
        return ScheduleOverlapDetails.measure(tables.build(s,candidate.placements(),Set.of(),Set.of(),false).getLessons());
    }
    static Policy policy(Snapshot s,TimetableSolution solution) {
        var r=s.rules();
        var counts=r.periodCounts();
        var facts=List.of("上午 "+counts.morning()+" 节，下午 "+counts.afternoon()+" 节，晚上 "+counts.evening()+" 节",
                r.allowCrossPeriod()?"允许跨时段连排":"禁止跨时段连排",
                r.allowCourseOverlap()?"允许班级课程重合，仍须核对明细":"禁止普通课程班级重合",
                "同一教师的授课时间冲突按硬约束校验",
                TimetableScorePolicy.importedFixed(solution)?"固定已导入位置":
                        TimetableScorePolicy.importedFirst(solution)?"先保留导入位置，再减少重合":"先减少重合，再保留导入位置");
        Map<Long,CourseEvidence> evidence=new TreeMap<>();
        for(var lesson:solution.getLessons()) {
            long id=OptimizationTimetable.course(lesson);
            var course=lesson.getTeachingTask().getCourse();
            String protection=course.isPublicCourse()?"公共课固定":course.isImportPositionLocked()?"导入位置锁定":
                    s.request().lockedCourseIds().contains(id)?"用户锁定或调整范围外":
                    course.isTaskScheduled() && lesson.getImportedBaselineDay()!=null && TimetableScorePolicy.importedFixed(solution)
                            ?"保留导入位置":"未设置位置锁";
            var checks=s.effectiveRequirements().rules().stream().filter(rule->rule.time() && rule.matches(lesson))
                    .map(rule->rule.id()+" · "+String.join("、",rule.evidence())+" · 未满足 "+rule.violations(lesson)
                            +" / "+lesson.getSpanUnits()+" 节").distinct().toList();
            evidence.put(id,new CourseEvidence(course.getTeacherName(),course.getWeeksText(),protection,checks));
        }
        return new Policy(r.version(),r.totalPeriods(),facts,evidence);
    }
    public Artifact artifact(Checkpoint cp,Snapshot s) {
        var solution=tables.build(s,s.candidates().get(0).placements(),Set.of(),Set.of(),false);
        return new Artifact(cp.revision(),cp.baseline(),s.candidates(),TimetableScorePolicy.versionFor(s.solveOptions()),
                s.elapsedMillis(),s.effectiveRequirements().rules(),s.effectiveRequirements().report(solution.getLessons(),solution.getTimeslots()),
                s.catalog().stream().collect(Collectors.toMap(TaskFact::courseId,TaskFact::name)),
                ScheduleOverlapDetails.measure(solution.getLessons()),s.catalog().stream().filter(f->f.teacherName().isBlank()).count(),policy(s,solution));
    }
    void recheck(Snapshot snapshot,long semester) {
        var candidate=snapshot.candidates().get(0);
        var checked=tables.validate(snapshot,candidate.placements(),candidate.includedCourseIds(),candidate.label(),semester);
        if(!checked.hash().equals(candidate.hash()) || !Objects.equals(checked.score(),candidate.score()))
            throw invalid("候选内容或评分已变化，请重新试排");
        verifyScope(snapshot,checked);
    }

    private record Proposal(List<PlacementDTO> positions,String description) {}
    private Proposal proposal(Snapshot s,Snapshot source,Command c) {
        if(s.undoOfId()!=null)throw invalid("不能编辑撤销预览");
        var ps=OptimizationTimetable.canonical(s.candidates().get(0).placements());
        var current=OptimizationTimetable.positions(ps);
        Map<Long,PlacementDTO> targets=new TreeMap<>();
        String description;
        if(source!=null) {
            if(c.sourceCourseIds()==null || c.sourceCourseIds().isEmpty() || c.courseId()!=null || c.swapCourseId()!=null
                    || c.day()!=null || c.period()!=null || source.undoOfId()!=null)
                throw invalid("请选择历史候选中需要保留位置的课程");
            var reference=OptimizationTimetable.positions(source.candidates().get(0).placements());
            for(long id:c.sourceCourseIds()) {
                if(!current.containsKey(id) || !reference.containsKey(id))
                    throw invalid("课程 #"+id+" 在两个版本中没有共同的排课位置");
                targets.put(id,reference.get(id));
            }
            description="从 R"+c.checkpointId()+" 选取位置 "+targets.keySet()+"，其余保留当前候选";
        } else {
            if(c.courseId()==null || !current.containsKey(c.courseId()) || c.sourceCourseIds()!=null || c.checkpointId()!=null)
                throw invalid("请在当前候选选择课程");
            var origin=current.get(c.courseId());
            description="课程 #"+c.courseId()+" 从"+origin.getDay()+"第"+origin.getStartUnit()+"节";
            if(c.swapCourseId()!=null) {
                if(c.courseId().equals(c.swapCourseId()) || !current.containsKey(c.swapCourseId()) || c.day()!=null || c.period()!=null)
                    throw invalid("请选择另一门已安排课程进行交换");
                var other=current.get(c.swapCourseId());
                targets.put(c.courseId(),other);
                targets.put(c.swapCourseId(),origin);
                description+="与 #"+c.swapCourseId()+" 的"+other.getDay()+"第"+other.getStartUnit()+"节交换";
            } else {
                if(c.day()==null || c.day()<1 || c.day()>5 || c.period()==null || c.period()<1 || c.period()>s.rules().totalPeriods())
                    throw invalid("请指定当前规则内的星期和节次");
                var target=new PlacementDTO();
                target.setDay(OptimizationTimetable.DAYS.get(c.day()-1));target.setStartUnit(c.period());
                targets.put(c.courseId(),target);
                description+="移到"+target.getDay()+"第"+c.period()+"节";
            }
        }
        // Copy only day/start from immutable server snapshots. Never shorten spans or split co-taught rows.
        var coordinates=new HashMap<Long,PlacementDTO>();
        targets.forEach((id,p)->{
            var point=new PlacementDTO();point.setDay(p.getDay());point.setStartUnit(p.getStartUnit());
            coordinates.put(id,point);
        });
        for(var p:ps) {
            var target=coordinates.get(p.getCourseId());
            if(target!=null){p.setDay(target.getDay());p.setStartUnit(target.getStartUnit());}
        }
        return new Proposal(ps,description);
    }
    Snapshot variant(Snapshot s,Snapshot source,long semester,Command c) {
        long start=System.nanoTime();
        var before=s.candidates().get(0);
        var proposal=proposal(s,source,c);
        var checked=tables.validate(s,proposal.positions(),before.includedCourseIds(),
                source!=null?"组合候选":c.swapCourseId()!=null?"交换候选":"调整候选",semester);
        verifyScope(s,checked);
        if(checked.hash().equals(before.hash()))throw invalid("所选位置与当前候选相同");
        return s.withCandidates(List.of(checked),(System.nanoTime()-start)/1_000_000,proposal.description());
    }
    public String simulate(Snapshot s,long semester,Command c) {
        var candidate=s.candidates().get(0);
        var proposal=proposal(s,null,c);
        try {
            var checked=tables.validate(s,proposal.positions(),candidate.includedCourseIds(),"位置模拟",semester);
            verifyScope(s,checked);
            return proposal.description()+(c.swapCourseId()==null?"，单独移动可行":"，交换可行")+"。班级空档从 "
                    +candidate.after().gaps()+" 变为 "+checked.after().gaps()+"，晚课从 "+candidate.after().eveningUnits()
                    +" 变为 "+checked.after().eveningUnits()+" 节，未更改候选";
        } catch(BusinessException e) {
            return proposal.description()+(c.swapCourseId()==null?"，单独移动未通过校验。":"，交换未通过校验。")+e.getMessage();
        }
    }
}
