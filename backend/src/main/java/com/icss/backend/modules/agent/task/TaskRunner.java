package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.optimization.OptimizationInputService;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.Snapshot;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import static com.icss.backend.modules.agent.task.TaskContracts.*;

@Service
public class TaskRunner {
    private final TaskRepository rows;
    private final TransactionTemplate tx;
    private final OptimizationInputService inputs;
    private final SemesterRepository semesters;
    private final TaskPlanner planner;
    private final TaskTrials trials;
    private final WorkLeases leases;
    private final PolicyLibrary library;
    @Value("${agent.tasks.write:false}") private boolean workflowWrites;
    @Value("${schedule.optimization.enabled:false}") private boolean optimizationEnabled;
    private final boolean enabled,trial;
    private final Map<UUID,AtomicBoolean> stops=new ConcurrentHashMap<>();
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(2,2,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16),r->{var t=new Thread(r,"agent-workspace");t.setDaemon(true);return t;});

    public TaskRunner(TaskRepository rows,TransactionTemplate tx,OptimizationInputService inputs,
                      SemesterRepository semesters,TaskPlanner planner,TaskTrials trials,WorkLeases leases,PolicyLibrary library,
                      @Value("${agent.tasks.enabled:false}") boolean enabled,@Value("${agent.tasks.trial:false}") boolean trial) {
        this.rows=rows;this.tx=tx;this.inputs=inputs;this.semesters=semesters;
        this.planner=planner;this.trials=trials;this.leases=leases;this.library=library;this.enabled=enabled;this.trial=trial;
    }
    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        if(!enabled || !leases.agentEnabled || leases.enabled)return;
        for(var interrupted:rows.interrupted())tx.executeWithoutResult(status->{
            var t=rows.get(interrupted.id(),interrupted.actor(),true);
            if(t.active() || t.state==State.PAUSING)pause(t,"服务重启，未完成的步骤将在恢复后重新执行");
        });
    }
    void recoverExpired() {
        for(var candidate:rows.expired())tx.executeWithoutResult(status->{
            var t=rows.get(candidate.id(),candidate.actor(),true);
            if(!rows.expired(t) || !t.active() && t.state!=State.PAUSING)return;
            if(t.state==State.PAUSING || t.failovers>=1 || (t.kind==Kind.TRIAL && (!trial || !rows.admin(candidate.actor(),false)))) {
                pause(t,"执行节点已中断或授权发生变化，请核对后手动继续");
                return;
            }
            t.failovers++;t.revoke();t.state=State.QUEUED;
            rows.save(t,"task.reassigned","执行节点中断，已撤销旧运行。接管后从"+label(t.stage)+"继续");
            dispatch(t,candidate.actor());
        });
    }
    @PreDestroy public void shutdown() {
        stops.forEach((run,flag)->{flag.set(true);trials.stop(run);});
        executor.shutdownNow();
    }
    private void pause(Task task,String reason) {
        task.revoke();task.state=State.PAUSED;
        rows.save(task,"task.paused",reason);
    }
    private void afterCommit(Runnable action) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {action.run();}
        });
    }
    public void stop(UUID run) {
        afterCommit(()->{
            var flag=stops.get(run);
            if(flag!=null){flag.set(true);trials.stop(run);}
        });
    }
    private record Lease(UUID id,long actor,UUID run,long revision) {
        boolean owns(Task t){return t.runId.equals(run) && revision==t.revision;}
    }
    public void dispatch(Task t,long actor) {
        leases.reserve("TASK",t.id,t.runId.toString());
        var lease=new Lease(t.id,actor,t.runId,t.revision);
        if(executor.getQueue().remainingCapacity()==0)throw invalid("任务队列已满，请稍后重试");
        afterCommit(()->{
            var stop=new AtomicBoolean();
            stops.put(lease.run(),stop);
            leases.watch("TASK",lease.id(),lease.run().toString(),()->{stop.set(true);trials.stop(lease.run());});
            try {executor.execute(()->execute(lease,stop));}
            catch(RejectedExecutionException e) {
                leases.finish(lease.run().toString());
                stops.remove(lease.run());
                var separate=new TransactionTemplate(Objects.requireNonNull(tx.getTransactionManager()));
                separate.setPropagationBehavior(TransactionTemplate.PROPAGATION_REQUIRES_NEW);
                separate.executeWithoutResult(status->{
                    var task=rows.get(lease.id(),lease.actor(),true);
                    if(lease.owns(task))pause(task,"任务队列已满，请恢复重试");
                });
            }
        });
    }
    private Task update(Lease lease,Consumer<Task> action) {
        return tx.execute(status->{
            var task=rows.get(lease.id(),lease.actor(),true);
            if(!lease.owns(task) || !task.active())return null;
            action.accept(task);
            return task;
        });
    }
    static boolean retryable(Exception failure) {
        return failure instanceof org.springframework.dao.TransientDataAccessException
            || failure instanceof org.springframework.web.client.ResourceAccessException
            || failure instanceof BusinessException && failure.getMessage()!=null && failure.getMessage().startsWith("规划服务暂不可用");
    }
    private void execute(Lease lease,AtomicBoolean stopped) {
        try {
            int transitions=0;
            while(!stopped.get()) {
                if(++transitions>32)throw invalid("这次计划没有取得足够进展，先停下来核对目标。");
                try {
                    Task task=update(lease,t->{
                        t.state=State.RUNNING;
                        rows.save(t,"step.started",label(t.stage));
                    });
                    if(task==null)return;
                    var semester=SemesterAccess.readable(semesters.findByCode(task.semesterCode).orElseThrow());
                    long sid=semester.getId();
                    if(task.kind==Kind.TRIAL) {
                        SemesterAccess.writable(semester);
                        if(!trial || !rows.admin(lease.actor(),false))throw invalid("试排权限或开关已变化");
                    }
                    switch(task.stage) {
                        case PLAN -> {
                            TaskPlanner.checkSemester(task.goal,semester,java.time.LocalDate.now());
                            TaskPlanner.safeGoal(task.goal);
                            var parsed=TaskWorkflow.parse(task.goal,task.kind);
                            var flow=parsed==null && task.kind==Kind.REPORT && task.goal.matches("(?s).*(?:分别|同时|每类|分开|各自).*")
                                    ?TaskWorkflow.compound(task.goal,planner):parsed;
                            if(flow!=null) {
                                if(flow.steps.stream().anyMatch(s->s.type()==TaskWorkflow.Type.OPERATION) &&
                                        (!workflowWrites || !optimizationEnabled))
                                    throw invalid("未开放业务写入，无法执行包含正式变更的组合任务");
                                update(lease,t->{
                                    t.flow=flow;
                                    next(t,Stage.WORKFLOW,String.join(" → ",flow.steps.stream().map(TaskWorkflow::label).toList()));
                                });
                                continue;
                            }
                            var plan=task.kind==Kind.REPORT?planner.plan(task.goal):null;
                            update(lease,t->{
                                t.plan=plan;
                                next(t,Stage.CHECK,plan==null?"读取已保存课表 → 核对约束 → 独立试排 → 复核差异 → 等待确认":
                                        "读取教学任务和已保存位置 → 筛选 → 分组核对 → 生成只读报告");
                            });
                        }
                        case WORKFLOW -> step(lease,task,sid);
                        case CHECK -> {
                            TaskPlanner.checkSemester(task.goal,semester,java.time.LocalDate.now());
                            if(task.kind==Kind.REPORT) {
                                var report=tx.execute(status->planner.analyze(sid,task.plan));
                                update(lease,t->{
                                    t.report=report;t.stage=Stage.DONE;t.state=State.COMPLETED;
                                    t.summary="已核对 "+report.examined()+" 项，符合条件 "+report.rows().size()+" 项。未修改任何业务数据";
                                    t.checkpoint(false);
                                    rows.save(t,"task.completed",t.summary);
                                });
                                return;
                            }
                            update(lease,t->{
                                var current=SemesterAccess.writable(semesters.findByIdForUpdate(sid).orElseThrow());
                                if(t.flow!=null && t.flow.steps.get(t.flow.cursor-1).requireEmpty()){
                                    var prior=t.flow.results.get(t.flow.cursor-2);
                                    if(!planner.analyze(sid,prior.plan()).rows().isEmpty())throw invalid("检查结果已变化，停止试排，请重新执行检查");
                                }
                                var frozen=inputs.captureTrial(current,"task-"+t.id,TrialPolicy.parse(TaskWorkflow.target(t)).remaining(),t.className,t.locks);
                                t.baseline=inputs.fingerprint(sid);
                                rows.store(t,frozen);
                                t.checkpoint(false);
                                long missing=frozen.catalog().stream().filter(f->f.teacherName().isBlank()).count();
                                if(missing>0)rows.save(t,"input.warning",missing+" 项未登记教师，无法核对其真实教师冲突，请在发布前检查");
                                next(t,Stage.STRATEGY,"参排 "+frozen.catalog().size()+" 项，待补入 "+frozen.request().requestedCourseIds().size()
                                        +" 项。基线 "+t.baseline.substring(0,10)+"，规则版本 "+frozen.rules().version());
                            });
                        }
                        case STRATEGY -> {
                            TaskPlanner.safeGoal(task.goal);
                            var original=checked(task,sid);
                            var choice=TaskPlanner.teacherChoice(TaskWorkflow.target(task),original.catalog());
                            if(choice!=null) {
                                update(lease,t->{
                                    t.teacherChoice=choice;t.state=State.NEEDS_INPUT;
                                    rows.save(t,"task.blocked","请核对“"+choice.alias()+"”的完整姓名，当前要求尚未生效");
                                });
                                return;
                            }
                            var compiled=inputs.compileTrial(original);
                            if(!compiled.issues().isEmpty())throw invalid("尚未纳入求解。"+String.join("；",compiled.issues()));
                            trials.build(compiled);
                            update(lease,t->{
                                rows.replace(t,compiled);
                                next(t,Stage.SOLVE,"沿用系统约束排序，已校验合法时段。生效要求 "+compiled.effectiveRequirements().rules().size()
                                        +" 条，保护公共课、导入锁和范围外安排");
                            });
                        }
                        case SOLVE -> search(lease,task,sid,stopped);
                        case VERIFY -> {
                            var verified=checked(task,sid);
                            trials.recheck(verified,sid);
                            update(lease,t->preview(t,verified));
                            return;
                        }
                        default -> {return;}
                    }
                } catch(Exception transientFailure) {
                    if(stopped.get())return;
                    if(!retryable(transientFailure))throw transientFailure;
                    var attempt=update(lease,t->{
                        if(t.repairs>=2||!Set.of(Stage.PLAN,Stage.WORKFLOW,Stage.CHECK,Stage.STRATEGY).contains(t.stage)
                                ||t.flow!=null&&t.flow.gate!=null)throw invalid("本轮核对暂时无法完成，已保留进度，没有重放已确认的操作。");
                        t.repairs++;
                        rows.save(t,"step.retry","读取数据或规划时遇到临时故障，正在从上次完成的位置重新核对");
                    });
                    if(attempt==null)return;
                    Thread.sleep(250L*attempt.repairs);
                }
            }
        } catch(Exception e) {
            update(lease,t->{
                t.state=e instanceof BusinessException?State.NEEDS_INPUT:State.FAILED;
                rows.save(t,"task.blocked",e instanceof BusinessException?e.getMessage():"步骤未完成，正式课表未修改。可从当前步骤重试");
            });
        } finally {
            leases.finish(lease.run().toString());
            stops.remove(lease.run());
            tx.executeWithoutResult(status->{
                var t=rows.get(lease.id(),lease.actor(),true);
                if(lease.owns(t) && t.state==State.PAUSING)pause(t,"已安全停止，恢复时从 "+label(t.stage)+" 继续");
            });
        }
    }
    /** Each round ends at a persisted checkpoint. Never hold a DB lock across a solve. */
    private void search(Lease lease,Task task,long sid,AtomicBoolean stopped) throws Exception {
        var original=checked(task,sid);
        var policy=TrialPolicy.parse(TaskWorkflow.target(task));
        int round=1+(int)task.attempts.stream().filter(it->it.revision()==task.revision).count();
        var previous=original.candidates().isEmpty()?null:original.candidates().get(0);
        var parent=task.checkpoints.stream().filter(cp->Objects.equals(task.parent,cp.revision())
                && cp.candidate() && task.baseline.equals(cp.baseline()) && Objects.equals(cp.className(),task.className)
                && Objects.equals(cp.locks(),task.locks)).findFirst();
        var seed=previous!=null?previous:parent.map(cp->rows.snapshot(task,cp.revision()).candidates().get(0)).orElse(null);
        Snapshot candidate;
        try {
            candidate=trials.solve(original.withCandidates(List.of(),0,null),sid,lease.run(),stopped::get,
                    message->update(lease,t->rows.save(t,"solver.progress",message)),seed);
        }catch(BusinessException e){
            if(!e.getMessage().contains("未找到满足硬约束"))throw e;
            if(previous==null){
                if(policy.budget()>1 && task.repairs==0 && !stopped.get()){
                    update(lease,t->{
                        t.repairs++;
                        rows.save(t,"candidate.retry","这次还没找到符合硬约束的课表，保留所有要求，再独立试排一次");
                    });
                    return;
                }
                throw e;
            }
            update(lease,t->next(t,Stage.VERIFY,"这次没找到更好的可用课表，将重新核对之前保留的方案"));
            return;
        }
        if(stopped.get())return;
        trials.recheck(candidate,sid);
        var proposed=candidate.candidates().get(0);
        long overlaps=trials.overlap(candidate,proposed).unresolvedUnits();
        long prior=previous==null?0:trials.overlap(original,previous).unresolvedUnits();
        boolean prefer=policy.prefer(proposed,previous,overlaps,prior);
        var best=prefer?proposed:previous;
        String reason=previous==null?"本轮作为比较基准":prefer?"改善目标，保留这一版":"没有同时改善目标和保护指标，保留上一版";
        var blockers=policy.violations(best);
        boolean again=policy.another(round+task.repairs,best,prefer);
        var result=original.withCandidates(List.of(best),original.elapsedMillis()+candidate.elapsedMillis(),
                prefer?candidate.searchConclusion():original.searchConclusion());
        update(lease,t->{
            if(!Objects.equals(t.baseline,inputs.fingerprint(sid)))throw invalid("试排中数据发生变化，请重新核对后再试排");
            rows.replace(t,result);
            t.attempts.add(new TrialPolicy.Observation(t.revision,round,proposed.after().gaps(),proposed.after().eveningUnits(),
                proposed.moved(),overlaps,candidate.elapsedMillis(),prefer,reason));
            t.summary=result.searchConclusion();
            t.checkpoint(true);
            rows.save(t,"candidate.ready",reason+"。空档 "+proposed.after().gaps()+" 节，晚课 "+proposed.after().eveningUnits()+
                    " 节，移动 "+proposed.moved()+" 个课块");
            if(again){
                rows.save(t,"candidate.refine",blockers.isEmpty()?"还有改善空间，以已核验的方案为起点继续试排":
                        String.join("，",blockers)+"，继续尝试，暂不提交");
                if(t.mode==Collaboration.STEP)pause(t,"已保留当前结果，继续后将尝试改进");
            }else next(t,Stage.VERIFY,"保留方案已通过原生复核，总耗时 "+result.elapsedMillis()+" 毫秒");
        });
    }
    private void step(Lease lease,Task task,long sid) {
        var flow=task.flow;
        if(flow.cursor>=flow.steps.size()){
            update(lease,t->{
                t.stage=Stage.DONE;t.state=State.COMPLETED;
                t.summary="已完成 "+flow.steps.size()+" 个步骤，"+(flow.hasWrites()?"已确认操作可在业务记录查看":"未修改业务数据");
                t.checkpoint(false);rows.save(t,"task.completed",t.summary);
            });
            return;
        }
        int index=flow.cursor;
        var step=flow.steps.get(index);
        switch(step.type()) {
            case REPORT -> {
                var plans=new ArrayList<TaskPlanner.Plan>();
                for(int i=index;i<flow.steps.size();i++){
                    var item=flow.steps.get(i);
                    if(item.type()!=TaskWorkflow.Type.REPORT || (i>index && task.mode!=Collaboration.AUTO))break;
                    var plan=flow.queries.isEmpty()?planner.plan(item.text()):flow.queries.get(i);
                    if(flow.queries.isEmpty())plan.validate(item.text());else plan.validate(task.goal,true);
                    plans.add(plan);
                }
                var reports=tx.execute(status->plans.size()==1?List.of(planner.analyze(sid,plans.get(0))):planner.batch(sid,plans));
                update(lease,t->{
                    for(int i=0;i<plans.size();i++){
                        var report=reports.get(i);
                        var plan=plans.get(i);
                        var item=t.flow.steps.get(index+i);
                        String topic=item.text().matches(".*(?:数据|异常|缺失信息)$")?"参排任务中未登记教师的记录":item.text();
                        String summary=topic+"，核对了 "+report.examined()+" 条，符合条件的有 "+report.rows().size()+" 条";
                        t.plan=plan;t.report=report;
                        t.flow.add(new TaskWorkflow.Result(index+i,summary,plan,report.rows().size(),
                                report.rows().stream().limit(50).toList(),report.counts(),List.of(),null));
                        next(t,Stage.WORKFLOW,summary);
                    }
                });
            }
            case POLICY -> {
                var hits=library.citations(sid,step.text());
                String summary=hits.isEmpty()?"本学期制度库未检索到匹配条款，不据此推断规则":"列出 "+hits.size()+" 条制度依据，未自动改写约束";
                update(lease,t->{
                    t.flow.add(new TaskWorkflow.Result(index,summary,null,0,List.of(),Map.of(),hits,null));
                    next(t,Stage.WORKFLOW,summary);
                });
            }
            case OPERATION -> update(lease,t->{
                t.flow.gate=TaskWorkflow.Gate.create(step);
                t.state=State.NEEDS_INPUT;
                rows.save(t,"workflow.approval","先一起核对“"+step.action().label+"”，等你同意后我再往下做。");
            });
            case TRIAL -> {
                if(task.kind!=Kind.TRIAL)throw invalid("只读任务不能试排");
                if(step.requireEmpty() && flow.results.get(index-1).rowCount()>0)
                    throw invalid("上一步仍有 "+flow.results.get(index-1).rowCount()+" 项，请处理后重查或修改试排条件");
                update(lease,t->{
                    t.flow.cursor++;t.plan=null;t.report=null;
                    next(t,Stage.CHECK,"前置步骤完成，将按最新保存数据试排，正式应用仍需确认");
                });
            }
        }
    }
    private Snapshot checked(Task task,long sid) {
        if(!task.baseline.equals(inputs.fingerprint(sid)))throw invalid("基线已变化，请新建修订重新核对课表与规则");
        return rows.snapshot(task,task.revision);
    }
    void preview(Task t,Snapshot snapshot) {
        var c=snapshot.candidates().get(0);
        var overlap=trials.overlap(snapshot,c);
        TaskTrials.verifyScope(snapshot,c);
        var unmet=t.undo?List.<String>of():TrialPolicy.parse(TaskWorkflow.target(t)).violations(c);
        if(!unmet.isEmpty()){
            t.previewId=null;t.expiresAt=null;t.state=State.NEEDS_INPUT;t.stage=Stage.VERIFY;
            t.unmet=String.join("，",unmet)+"。我保留了试排结果，但没有开放发布。要修改要求，还是重新试排？";
            t.checkpoint(true);
            rows.save(t,"candidate.blocked",t.unmet);
            return;
        }
        t.unmet=null;
        t.stage=Stage.APPROVE;t.state=State.WAITING_APPROVAL;
        t.previewId=UUID.randomUUID();t.expiresAt=LocalDateTime.now().plusMinutes(15);
        t.summary=(t.undo?"撤销":"候选")+"已核验。已保存课表差异 "+c.formalChanges().size()+" 项，实际课节差异 "
                +c.actualSynchronization().size()+" 项，发布差异 "+c.publishedSynchronization().size()
                +" 项，待核对重合 "+overlap.unresolvedUnits()+" 节，等待确认";
        t.checkpoint(true);
        rows.save(t,"approval.required",t.summary);
    }
    private void next(Task t,Stage stage,String evidence) {
        Stage completed=t.stage;
        t.stage=stage;
        rows.save(t,"step.finished",evidence);
        if(t.mode==Collaboration.STEP || t.mode==Collaboration.KEY && (completed==Stage.PLAN || completed==Stage.STRATEGY))
            pause(t,"等待继续。下一步为"+label(stage));
    }
    static String label(Stage stage) {
        return switch(stage) {
            case PLAN -> "理解目标并制定计划";
            case WORKFLOW -> "按计划执行当前步骤";
            case CHECK -> "核对学期和数据";
            case STRATEGY -> "编译要求并检查合法时段";
            case SOLVE -> "在独立快照中求解";
            case VERIFY -> "复核候选和正式基线";
            case APPROVE -> "核对变更并确认";
            case DONE -> "查看成果";
        };
    }
}
