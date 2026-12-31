package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.optimization.*;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;
import static com.icss.backend.modules.agent.task.TaskContracts.*;
import com.icss.backend.modules.agent.task.TaskContracts.View;
import com.icss.backend.modules.agent.task.TaskContracts.Preference;

@Service
public class TaskService {
    private final TaskRepository rows;
    private final TaskRunner runner;
    private final TaskTrials trials;
    private final SemesterRepository semesters;
    private final OptimizationInputService inputs;
    private final ScheduleOptimizationService optimization;
    private final RequirementContextService hashes;
    @Value("${agent.tasks.library:false}") private boolean library;
    private final boolean enabled,trial,write;

    public TaskService(TaskRepository rows,TaskRunner runner,TaskTrials trials,SemesterRepository semesters,
                       OptimizationInputService inputs,ScheduleOptimizationService optimization,
                       RequirementContextService hashes,AgentProperties properties,
                       @Value("${agent.tasks.enabled:false}") boolean enabled,
                       @Value("${agent.tasks.trial:false}") boolean trial,
                       @Value("${agent.tasks.write:false}") boolean write) {
        this.rows=rows;this.runner=runner;this.trials=trials;this.semesters=semesters;
        this.inputs=inputs;this.optimization=optimization;this.hashes=hashes;
        this.enabled=enabled && properties.isEnabled();this.trial=this.enabled && trial;
        this.write=this.trial && write && optimization.enabled();
    }
    private long actor() {
        var user=AuthContext.get();
        if(user==null || user.getUserId()==null)throw new BusinessException(4010,"请先登录");
        return user.getUserId();
    }
    private boolean admin(boolean lock) {
        return AuthContext.get().getRoles().contains("ADMIN") && rows.admin(actor(),lock);
    }
    private void requireEnabled() {
        if(!enabled)throw new BusinessException(4105,"任务工作台尚未开启");
    }
    public Preference preference() {
        requireEnabled();
        return rows.preference(actor());
    }
    @Transactional
    public Preference changePreference(Preference value) {
        requireEnabled();
        if(value!=null)TaskPlanner.safeGoal(value.trialText());
        rows.preference(actor(),value);
        return rows.preference(actor());
    }
    public Capabilities tools() {
        actor();
        if(!enabled)return new Capabilities(false,false,false,List.of());
        boolean canTrial=trial && admin(false);
        var tools=new ArrayList<Tool>();
        tools.add(new Tool("read_tasks","核对教学任务、教师登记和参排状态","READ","所选学期"));
        tools.add(new Tool("group_tasks","按班级、教师或课程汇总，定位到原页面","READ","已筛选任务"));
        if(canTrial) {
            tools.add(new Tool("solve_candidate","按原生规则试排，至多 1200 个课块","WORKSPACE","已保存课表"));
            tools.add(new Tool("validate_candidate","核验硬约束、比较位置、模拟移动与交换","READ","本人候选"));
            tools.add(new Tool("branch_candidate","选择历史课位、交换或移动后重新核验","WORKSPACE","本人同基线候选"));
            tools.add(new Tool("review_changes","核对发布与撤销前的位置变化","READ","本人当前候选"));
            tools.add(new Tool("import_trial","预检教学任务、独立试排与历史比较","WORKSPACE","上传文件"));
            if(write) for(var action:Operation.Action.values())
                tools.add(new Tool(action.name(),action.label,"CONFIRM",action.scope()));
            if(write)tools.add(new Tool("apply_change_set","确认后同步已保存课表、实际课节和发布版本","CONFIRM","当前修订"));
        }
        if(library)tools.add(new Tool("read_policies","按学期检索已发布的制度条款与出处","READ","所选学期"));
        tools.add(new Tool("compose_steps","连续核对多个问题，逐步保留结果","READ","当前任务"));
        return new Capabilities(true,canTrial,canTrial && write,tools,library);
    }
    private Semester semester(String code,boolean lock) {
        return SemesterAccess.readable((lock?semesters.findByCodeForUpdate(code):semesters.findByCode(code)).orElse(null));
    }
    long dialogActor(String term) {
        requireEnabled();
        long owner=actor();
        semester(term,false);
        return owner;
    }
    private void authorize(Task t,boolean execute) {
        if(t.kind==Kind.TRIAL && (!admin(false) || execute && !trial))
            throw new BusinessException(4030,"当前账号或服务未开放试排");
    }
    private Task owned(UUID id,boolean lock) {
        requireEnabled();
        var t=rows.get(id,actor(),lock);
        authorize(t,false);
        semester(t.semesterCode,false);
        return t;
    }
    @Transactional
    public Task create(Create request) {
        requireEnabled();
        var t=new Task();
        t.id=UUID.randomUUID();t.runId=UUID.randomUUID();t.kind=request.kind();t.goal=request.goal().trim();
        TaskPlanner.safeGoal(t.goal);
        t.mode=Objects.requireNonNullElse(request.mode(),Collaboration.AUTO);
        t.className=Objects.toString(request.className(),"").trim();t.locks=Objects.requireNonNullElse(request.locks(),Set.of());
        t.semesterCode=request.semesterCode();t.sessionId=request.sessionId();
        authorize(t,true);
        var semester=semester(t.semesterCode,false);
        if(t.kind==Kind.TRIAL)SemesterAccess.writable(semester);
        var created=rows.create(t,actor(),semester.getId(),request.requestId(),hashes.hash(request));
        if(created.id.equals(t.id)) {
            t.summary="目标已登记。学期 "+t.semesterCode+"，仅使用已保存数据";
            t.checkpoint(false);
            rows.save(t,"plan.created",t.summary);
            runner.dispatch(t,actor());
            return t;
        }
        return created;
    }
    public List<String> nextTerms() {
        requireEnabled();
        if(!trial || !admin(false))throw new BusinessException(4030,"未开放试排");
        var next=TaskPlanner.nextStart(java.time.LocalDate.now());
        return semesters.findAll().stream().filter(term->term.getDeletedAt()==null && Integer.valueOf(1).equals(term.getNeedsSchedule())
                && next.equals(term.getStartDate())).map(Semester::getCode).sorted().toList();
    }
    public List<Header> list(String code,int offset) {
        requireEnabled();
        return rows.list(actor(),semester(code,false).getId(),offset,admin(false));
    }
    @Transactional(readOnly=true)
    public View view(UUID id) {
        var task=owned(id,false);
        return new View(task,rows.events(id,actor(),Math.max(0,task.sequence-200),200));
    }
    public List<Checkpoint> checkpoints(UUID id) {return owned(id,false).checkpoints;}
    public Artifact artifact(UUID id,long revision) {
        var task=owned(id,false);
        var cp=checkpoint(task,revision);
        if(!cp.candidate())throw invalid("修订尚未生成可用候选");
        return trials.artifact(cp,rows.snapshot(task,revision));
    }
    @Transactional(readOnly=true)
    public TaskReview review(UUID id,long revision) {
        var t=owned(id,false);
        if(t.kind!=Kind.TRIAL || revision!=t.revision || !checkpoint(t,revision).candidate())
            throw invalid("只能核对当前试排候选");
        var term=semester(t.semesterCode,false);
        String expected=t.applied?t.appliedBaseline:t.baseline;
        if(expected==null)throw invalid("旧版任务缺少应用后快照，请通过原撤销预览复核");
        if(expected.equals(inputs.fingerprint(term.getId())))
            return new TaskReview(false,t.applied,List.of(),List.of(),List.of(),List.of());
        var old=rows.snapshot(t,revision);
        Snapshot now;
        try {
            now=inputs.captureTrial(term,"task-"+id,"","",Set.of());
        } catch(BusinessException blocked) {
            return TaskReview.compare(old,null,t.applied,inputs.savedPositions(term.getId()));
        }
        return TaskReview.compare(old,now,t.applied,now.baselines().saved());
    }
    public record EventBatch(List<Event> events,boolean finished) {}
    public EventBatch events(UUID id,long after) {
        var t=owned(id,false);
        var batch=rows.events(id,actor(),after,200);
        boolean finished=!t.active() && t.state!=State.PAUSING && batch.size()<200;
        return new EventBatch(batch,finished);
    }
    private Checkpoint checkpoint(Task t,Long revision) {
        return t.checkpoints.stream().filter(p->Objects.equals(p.revision(),revision)).findFirst()
                .orElseThrow(()->invalid("未找到指定修订"));
    }
    @Transactional
    public Task command(UUID id,String operation,Command c) {
        requireEnabled();
        long actor=actor();
        var t=rows.get(id,actor,true);
        boolean approval=operation.equals("approve") || operation.equals("undo");
        var semester=semester(t.semesterCode,approval);
        authorize(t,false);
        if(!rows.first(t,c,hashes.hash(List.of(operation,c))))return t;
        if(approval) {
            if(!write || t.kind!=Kind.TRIAL || !admin(true))throw new BusinessException(4030,"未开放正式课表写入");
            SemesterAccess.writable(semester);
            if(operation.equals("undo"))undo(t,c,semester);
            else approve(t,c,semester);
            return t;
        }
        if(operation.equals("messages") && "QUESTION".equals(c.action())) {
            String evidence=switch(t.stage) {
                case STRATEGY -> "先检查合法时段，避免把教师禁排或固定位置冲突带入求解";
                case SOLVE -> "使用系统现有约束层序，在独立快照中试排。计算完成后还要核验位置和硬约束";
                case VERIFY -> "候选必须与正式基线一致，数据变化后需重算";
                case APPROVE -> "已通过原生规则复核，确认前正式数据保持不变。选择课块可模拟其他时段，不能从结果推断唯一选址原因";
                default -> TaskRunner.label(t.stage);
            };
            if(t.state==State.NEEDS_INPUT || t.state==State.FAILED)evidence=t.summary;
            if(c.courseId()!=null) {
                if(!checkpoint(t,t.revision).candidate())throw invalid("请等待本次试排完成");
                evidence=trials.simulate(rows.snapshot(t,t.revision),semester.getId(),c);
            }
            rows.note(t,"question.answered","R"+t.revision+" · "+evidence);
            return t;
        }
        if(t.applied || t.state==State.CANCELLED)throw invalid("任务已结束，正式应用后请通过撤销预览处理");
        if(operation.equals("revisions") && "VARIANT".equals(c.action())) {
            variant(t,c,semester);
            return t;
        }
        switch(operation) {
            case "control" -> control(t,c);
            case "restore","revisions","messages" -> revise(t,operation,c);
            default -> throw invalid("不支持的任务操作");
        }
        return t;
    }
    private void control(Task t,Command c) {
        switch(Objects.toString(c.action(),"")) {
            case "CANCEL" -> {
                if(t.state==State.COMPLETED)throw invalid("已完成任务不能取消");
                runner.stop(t.runId);t.revoke();t.state=State.CANCELLED;
                rows.save(t,"task.cancelled","后续步骤已取消，既有确认操作保持生效，未应用的候选仅供回看");
            }
            case "PAUSE" -> {
                if(!t.active())throw invalid("当前没有可暂停的计算");
                t.state=State.PAUSING;runner.stop(t.runId);
                rows.save(t,"task.pausing","停止派发后续步骤，等待当前计算安全退出");
            }
            case "RESUME" -> {
                authorize(t,true);
                if(!Set.of(State.PAUSED,State.NEEDS_INPUT,State.FAILED).contains(t.state))
                    throw invalid("当前状态无法恢复");
                if(t.stage==Stage.WORKFLOW && t.flow!=null && t.flow.gate!=null) {
                    if(!write || !admin(true))throw invalid("未开放业务写入");
                    var receipt=rows.receipt(t,actor());
                    if(receipt==null || Set.of("PENDING","RUNNING","PAUSED").contains(receipt.state()))
                        throw invalid("请先完成当前步骤的业务确认");
                    if(!receipt.state().equals("APPLIED")) {
                        t.flow.gate=TaskWorkflow.Gate.create(t.flow.steps.get(t.flow.cursor));
                        rows.save(t,"workflow.approval","原操作未生效，请重新打开本步骤");
                        return;
                    }
                    t.flow.add(new TaskWorkflow.Result(t.flow.cursor,"已回读确认记录 "+receipt.id(),null,0,List.of(),Map.of(),List.of(),receipt.id()));
                    t.flow.gate=null;
                    rows.save(t,"workflow.applied","已确认业务操作，后续步骤重新读取已保存数据");
                }
                if(t.stage==Stage.WORKFLOW && t.state==State.NEEDS_INPUT && t.flow!=null && t.flow.cursor>0 &&
                        t.flow.cursor<t.flow.steps.size() && t.flow.steps.get(t.flow.cursor).requireEmpty()
                        && t.flow.results.get(t.flow.cursor-1).rowCount()>0) {
                    t.flow.results.remove(--t.flow.cursor);
                }
                t.repairs=0;t.revoke();t.state=State.QUEUED;
                rows.save(t,"task.resumed","从"+TaskRunner.label(t.stage)+"继续，重新核对输入");
                runner.dispatch(t,actor());
            }
            case "RECHECK" -> {
                authorize(t,true);
                if(t.kind!=Kind.TRIAL || t.state!=State.WAITING_APPROVAL)
                    throw invalid("仅可重新核对待确认候选");
                long sid=semester(t.semesterCode,true).getId();
                if(!t.baseline.equals(inputs.fingerprint(sid)))throw invalid("正式数据已改变，请先核对差异");
                var snapshot=rows.snapshot(t,t.revision);
                trials.recheck(snapshot,sid);
                t.revoke();
                runner.preview(t,snapshot);
            }
            case "MODE" -> {
                if(c.mode()==null)throw invalid("请选择协作方式");
                t.mode=c.mode();rows.save(t,"mode.changed","已切换协作方式，正式发布仍须确认");
            }
            default -> throw invalid("未知任务指令");
        }
    }
    private void variant(Task t,Command c,Semester term) {
        authorize(t,true);
        if(t.kind!=Kind.TRIAL || t.undo || t.state!=State.WAITING_APPROVAL)
            throw invalid("只能从当前待确认试排生成新候选");
        SemesterAccess.writable(semester(t.semesterCode,true));
        if(!t.baseline.equals(inputs.fingerprint(term.getId())))throw invalid("正式基线已变化，请重新试排");
        var current=rows.snapshot(t,t.revision);
        Snapshot source=null;
        if(c.checkpointId()!=null) {
            var cp=checkpoint(t,c.checkpointId());
            if(!cp.candidate() || cp.revision()==t.revision || !t.baseline.equals(cp.baseline()))
                throw invalid("只能选用相同基线下的历史候选");
            source=rows.snapshot(t,cp.revision());
        }
        var result=trials.variant(current,source,term.getId(),c);
        t.revoke();
        t.parent=t.revision++;
        rows.store(t,result);
        rows.save(t,"revision.created","从 R"+t.parent+" 建立修订，"+result.searchConclusion()+"。沿用原要求并已重新核验");
        runner.preview(t,result);
    }
    private void revise(Task t,String operation,Command c) {
        authorize(t,true);
        if(t.undo)throw invalid("撤销预览不能修改，请取消或确认");
        var parent=operation.equals("restore")?checkpoint(t,c.checkpointId()):checkpoint(t,t.revision);
        String goal=parent.goal();
        if(!operation.equals("restore")) {
            if(c.text()==null || c.text().isBlank())throw invalid("请提供完整目标或补充要求");
            goal=operation.equals("messages")?goal+"；"+c.text().trim():c.text().trim();
        }
        TaskPlanner.safeGoal(goal);
        if(goal.length()>1000)throw invalid("目标超过 1000 字，请精简后提交");
        var continued=TaskWorkflow.revised(t.flow,goal,t.kind);
        if(continued!=null)TaskPlanner.checkSemester(goal,semester(t.semesterCode,false),java.time.LocalDate.now());
        if(t.flow!=null && t.flow.gate!=null) {
            var receipt=rows.receipt(t,actor());
            if(receipt!=null && receipt.state().equals("APPLIED"))throw invalid("请先回读已生效操作");
        }
        boolean workflow=t.flow!=null || TaskWorkflow.wantsFlow(goal);
        t.flow=continued;
        runner.stop(t.runId);t.revoke();
        t.parent=parent.revision();t.revision++;t.goal=goal;
        t.className=operation.equals("revisions") && c.className()!=null?c.className().trim():parent.className();
        t.locks=operation.equals("revisions") && c.locks()!=null?c.locks():parent.locks();
        t.repairs=0;t.unmet=null;t.failovers=0;t.teacherChoice=null;t.baseline=null;t.report=null;t.plan=null;t.stage=continued==null?Stage.PLAN:Stage.WORKFLOW;t.state=State.QUEUED;
        t.summary="从 R"+t.parent+" 建立分支。旧预览已失效，保留历史成果，重新读取已保存数据";
        if(t.kind==Kind.TRIAL && operation.equals("restore") && "REUSE".equals(c.action())) {
            if(!parent.candidate() || !Objects.equals(parent.baseline(),inputs.fingerprint(semester(t.semesterCode,true).getId())))
                throw invalid("原候选已失效，请从该修订重新试排");
            var prior=rows.snapshot(t,parent.revision());
            trials.recheck(prior,semester(t.semesterCode,false).getId());
            t.baseline=parent.baseline();
            rows.store(t,prior);
            rows.save(t,"revision.created","复用 R"+t.parent+" 的已验证候选，基线及要求未变，跳过重新求解。旧预览已失效");
            runner.preview(t,prior);
            return;
        }
        if(!workflow && t.kind==Kind.TRIAL && !goal.equals(parent.goal()) && parent.baseline()!=null
                && t.locks.equals(parent.locks()) && t.className.equals(parent.className())
                && parent.baseline().equals(inputs.fingerprint(semester(t.semesterCode,true).getId()))) {
            TaskPlanner.checkSemester(t.goal,semester(t.semesterCode,false),java.time.LocalDate.now());
            t.stage=Stage.STRATEGY;
            t.baseline=parent.baseline();
            rows.store(t,TaskTrials.retarget(rows.snapshot(t,parent.revision()),t.goal));
            t.summary="从 R"+t.parent+" 复用未变的学期、范围和课程快照，重新编译完整目标。旧授权已失效";
        } else if(!workflow && t.kind==Kind.TRIAL && goal.equals(parent.goal()) && parent.baseline()!=null) {
            t.stage=Stage.CHECK;
            t.summary="从 R"+t.parent+" 返回数据核对。目标未变，复用计划，重新读取范围、锁定位置和规则";
        }
        t.checkpoint(false);
        rows.save(t,"revision.created",t.summary);
        runner.dispatch(t,actor());
    }
    private void approve(Task t,Command c,Semester semester) {
        if(t.state!=State.WAITING_APPROVAL || t.previewId==null || !t.previewId.equals(c.previewId())
                || t.expiresAt==null || !t.expiresAt.isAfter(LocalDateTime.now()))throw invalid("预览已失效，请重新核对");
        var snapshot=rows.snapshot(t,t.revision);
        var candidate=snapshot.candidates().get(0);
        if(!candidate.hash().equals(c.candidateHash()))throw invalid("所选方案已变化");
        TaskTrials.verifyScope(snapshot,candidate);
        if(!t.undo && !TrialPolicy.parse(TaskWorkflow.target(t)).violations(candidate).isEmpty())
            throw invalid("当前方案不符合你的明确要求，不能发布");
        if(!t.baseline.equals(inputs.fingerprint(semester.getId()))) {
            t.revoke();t.state=State.NEEDS_INPUT;t.stage=Stage.VERIFY;
            rows.save(t,"baseline.changed","正式数据或规则已改变，旧预览已失效。请从此修订重新试排");
            return;
        }
        var result=optimization.applyTrial(semester,t.baseline,snapshot,c.candidateHash());
        t.revoke();t.applied=true;t.state=State.COMPLETED;t.stage=Stage.DONE;
        t.appliedBaseline=result.resultFingerprint();
        t.resultTaskId=result.resultTaskId();t.preparationId=result.preparationId();
        rows.save(t,"task.completed",(result.undo()?"已恢复原保存课表":"已正式应用")+"，保存记录、实际课节和发布版本已回读一致。版本 "
                +result.planVersion()+"，已排 "+result.scheduled()+" 项，待排 "+result.remaining()+" 项");
    }
    private void undo(Task t,Command c,Semester semester) {
        if(!t.applied || t.undo || t.preparationId==null)throw invalid("没有可撤销的正式结果");
        var request=new Undo("task-"+t.id,c.requestId().toString(),1);
        var inverse=optimization.undo(t.preparationId,request);
        // Keep only the task-bound preview. The generic confirmation endpoint must not retain authority.
        optimization.cancel(inverse.preparationId(),new Cancel(request.sessionId(),inverse.revision()));
        t.revoke();t.parent=t.revision++;t.undo=true;t.applied=false;
        t.baseline=inputs.fingerprint(semester.getId());
        t.goal="恢复正式应用前的已保存课表";
        rows.store(t,inverse.snapshot());
        runner.preview(t,inverse.snapshot());
    }
}
