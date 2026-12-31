package com.icss.backend.modules.schedule.optimization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.config.AgentProperties;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.repository.OptimizationPreparationRepository;
import com.icss.backend.modules.schedule.repository.OptimizationPreparationRepository.Row;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import jakarta.annotation.PreDestroy;
import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

/** Persistent revisions/authority; solver work runs after commit and outside database transactions. */
@Service
public class ScheduleOptimizationService {
    private final OptimizationPreparationRepository rows;
    private final SemesterRepository semesters;
    private final OptimizationInputService inputs;
    private final OptimizationApplicationService applications;
    private final OptimizationSearchService searches;
    private final OptimizationTimetable timetables;
    private final AgentPendingActionRepository actions;
    private final RequirementContextService hashes;
    private final ObjectMapper mapper;
    private final TransactionTemplate tx;
    private final JdbcTemplate jdbc;
    private final Validator validator;
    private final AgentProperties properties;
    private final boolean enabled;
    private final ThreadPoolExecutor executor=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(8),r->{var t=new Thread(r,"schedule-optimization");t.setDaemon(true);return t;});
    private final Map<String,AtomicBoolean> cancelled=new ConcurrentHashMap<>();
    public ScheduleOptimizationService(OptimizationPreparationRepository rows,SemesterRepository semesters,OptimizationInputService inputs,
            OptimizationApplicationService applications,OptimizationSearchService searches,OptimizationTimetable timetables,
            AgentPendingActionRepository actions,RequirementContextService hashes,ObjectMapper mapper,TransactionTemplate tx,JdbcTemplate jdbc,
            Validator validator,AgentProperties properties,@Value("${schedule.optimization.enabled:false}") boolean enabled) {
        this.rows=rows;this.semesters=semesters;this.inputs=inputs;this.applications=applications;this.searches=searches;this.timetables=timetables;
        this.actions=actions;this.hashes=hashes;this.mapper=mapper;this.tx=tx;this.jdbc=jdbc;this.validator=validator;this.properties=properties;this.enabled=enabled;
    }
    public boolean enabled(){return enabled;}
    @EventListener(ApplicationReadyEvent.class) public void recover(){if(enabled)tx.executeWithoutResult(s->{rows.interrupt();jdbc.update("UPDATE agent_pending_action SET status='CANCELLED' WHERE status='PENDING' AND action_type IN (?,?)",TYPE,UNDO);});}
    @PreDestroy public void shutdown(){cancelled.forEach((token,flag)->{flag.set(true);searches.cancel(token);});executor.shutdownNow();}
    public View prepare(Prepare raw){requireEnabled();long actor=actor(true);var request=normalize(raw);return queue(actor,request,null,null);}
    private View queue(long actor,Prepare request,String id,Long revision) {
        return tx.execute(status->{
            var semester=semester(request.semesterCode(),true);SemesterAccess.writable(semester);lockSettings();
            String requestHash=hashes.hash(request);var repeat=rows.request(actor,request.sessionId(),request.requestId());
            if(repeat.isPresent()){if(!requestHash.equals(repeat.get().requestHash()))throw invalid("同一请求编号不能携带不同内容");return view(repeat.get());}
            if(executor.getQueue().remainingCapacity()==0)throw invalid("优化队列已满，请稍后重试");
            var snapshot=inputs.capture(semester,request);rows.retireSession(actor,request.sessionId());actions.invalidate(actor,request.sessionId());
            var row=new Row(id==null?UUID.randomUUID().toString():id,revision==null?1:revision,revision==null?null:revision-1,actor,request.sessionId(),semester.getId(),request.requestId(),requestHash,Status.QUEUED,UUID.randomUUID().toString(),json(snapshot),inputs.fingerprint(semester.getId()),snapshot.baselines().workbenchHash(),null,null,null,LocalDateTime.now().plusMinutes(15));
            rows.insert(row);TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization(){@Override public void afterCommit(){submit(row);}});return view(row);
        });
    }
    private void submit(Row row) {
        var flag=new AtomicBoolean();cancelled.put(row.token(),flag);
        try{executor.execute(()->compute(row,flag));}catch(RejectedExecutionException e){cancelled.remove(row.token());finish(row,Status.FAILED,read(row),"CAPACITY","优化队列已满，请重新准备");}
    }
    private void compute(Row queued,AtomicBoolean flag) {
        Row running=tx.execute(status->{semesterById(queued.semester(),true);var r=rows.get(queued.id(),queued.revision(),true).orElse(null);if(r==null || r.status()!=Status.QUEUED)return null;rows.requireTransition(r,Status.RUNNING,r.snapshot(),null,null,null);return rows.get(r.id(),r.revision(),false).orElseThrow();});
        if(running==null){cancelled.remove(queued.token());return;}
        try {
            var compiled=inputs.compile(read(running));
            if(flag.get())return;
            if(!compiled.issues().isEmpty()){finish(running,Status.NEEDS_INPUT,compiled,"REQUIREMENTS","请明确或修改未支持的要求");return;}
            var result=searches.search(compiled,running.semester(),running.token(),flag::get);
            if(!flag.get())finish(running,result.candidates().isEmpty()?Status.NO_CANDIDATE:Status.READY,compiled.withCandidates(result.candidates(),result.elapsedMillis(),result.conclusion()),null,null);
        }catch(Exception error){if(!flag.get())finish(running,Status.FAILED,read(running),error instanceof BusinessException?"INPUT":"SEARCH",error instanceof BusinessException?error.getMessage():"本次优化计算未完成，课表未改变，请重新准备");}
        finally{cancelled.remove(queued.token());}
    }
    private void finish(Row expected,Status next,Snapshot snapshot,String code,String message) {
        tx.executeWithoutResult(status->{semesterById(expected.semester(),true);lockSettings();var row=rows.get(expected.id(),expected.revision(),true).orElse(null);
            if(row==null || row.status()!=expected.status() || !row.token().equals(expected.token()))return;
            if(!row.expires().isAfter(LocalDateTime.now()) || !row.inputHash().equals(inputs.fingerprint(row.semester()))){nextStale(row);return;}
            rows.transition(row,next,json(snapshot),code,message,null);
        });
    }
    public View get(String id,String session) {
        long actor=actor(false);return tx.execute(status->{var latest=owned(id,session,actor);semesterById(latest.semester(),true);var r=rows.get(id,latest.revision(),true).orElseThrow();
            if(Set.of(Status.QUEUED,Status.RUNNING,Status.READY,Status.NEEDS_INPUT).contains(r.status()) && (!r.expires().isAfter(LocalDateTime.now()) || !r.inputHash().equals(inputs.fingerprint(r.semester())))){stop(r);nextStale(r);r=rows.get(id,r.revision(),false).orElseThrow();}return view(r);});
    }
    public View current(String session){var row=rows.current(actor(false),session).orElse(null);return row==null?null:get(row.id(),session);}
    public View revise(String id,Revision change) {
        requireEnabled();long actor=actor(true);var request=normalize(change.request());
        var repeat=rows.request(actor,request.sessionId(),request.requestId());if(repeat.isPresent()){if(!hashes.hash(request).equals(repeat.get().requestHash()))throw invalid("同一请求编号内容已变化");return view(repeat.get());}
        var latest=tx.execute(status->{var r=owned(id,request.sessionId(),actor);semesterById(r.semester(),true);r=rows.get(id,r.revision(),true).orElseThrow();
            if(r.revision()!=change.expectedRevision() || r.status()==Status.APPLIED)throw invalid("优化版本已变化或已执行");
            if(!semesterById(r.semester(),false).getCode().equals(request.semesterCode()))throw invalid("修订不能切换学期");
            if(read(r).request().mode()!=request.mode())throw invalid("切换优化模式请创建新任务");
            stop(r);rows.retireSession(actor,r.session());actions.invalidate(actor,r.session());return r;});
        // The old authority is already retired even when capturing/parsing the new input fails.
        return queue(actor,request,id,latest.revision()+1);
    }
    public Map<String,Object> select(String id,Select selection) {
        requireEnabled();long actor=actor(true);return tx.execute(status->{var r=owned(id,selection.sessionId(),actor);semesterById(r.semester(),true);lockSettings();r=rows.get(id,r.revision(),true).orElseThrow();ready(r,selection.revision());
            var s=read(r);var c=candidate(s,selection.candidateId(),selection.candidateHash());
            var action=new Action(VERSION,s.undoOfId()==null?TYPE:UNDO,id,r.revision(),c.id(),c.hash(),build());String actionId=UUID.randomUUID().toString();
            actions.invalidate(actor,r.session());actions.insert(new AgentPendingActionRepository.Pending(actionId,actor,r.session(),r.semester(),json(action),actions.snapshot(r.semester()),"PENDING",r.expires(),null),action.type());
            Map<String,Object> reference=mapper.convertValue(action,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});reference.put("actionId",actionId);reference.put("sessionId",r.session());reference.put("semesterCode",s.request().semesterCode());reference.put("expiresAt",r.expires().toString());reference.put("summary",s.undoOfId()==null?"确认当前完整优化方案":"恢复优化前已保存课表");return reference;});
    }
    public AgentChatResponse confirm(AgentActionRequest request) {
        requireEnabled();long actor=actor(true);return tx.execute(status->{
            var pending=actions.find(request.getActionId(),false).orElseThrow(()->invalid("待确认优化不存在"));var a=action(pending.action());
            if(pending.actor()!=actor || !Objects.equals(request.getSessionId(),pending.session()))throw invalid("优化不属于当前用户或会话");
            var semester=semesterById(pending.semester(),true);SemesterAccess.writable(semester);if(!semester.getCode().equals(request.getSemesterCode()))throw invalid("优化学期不一致");lockSettings();
            var row=rows.get(a.preparationId(),a.revision(),true).orElseThrow(()->invalid("优化准备记录不存在"));
            var p=actions.find(pending.id(),true).orElseThrow();
            if("APPLIED".equals(p.status()))return read(p.result(),AgentChatResponse.class);
            if(!"PENDING".equals(p.status()) || !p.expires().isAfter(LocalDateTime.now()) || !build().equals(a.runtimeBuild()))throw invalid("优化确认已取消、过期或来自旧运行版本");
            if(row.actor()!=actor || !row.session().equals(p.session()) || row.semester()!=p.semester())throw invalid("优化归属不一致");
            ready(row,a.revision());var snapshot=read(row);var c=candidate(snapshot,a.candidateId(),a.candidateHash());
            if(request.getOptimizationRevision()==null || request.getOptimizationRevision()!=a.revision() || !c.hash().equals(request.getCandidateHash()))throw invalid("请使用当前完整方案的确认按钮");
            if(snapshot.baselines().hasWorkbench()) {
                var workbench=request.getWorkbench();if(workbench==null || workbench.getPlacements()==null || !snapshot.request().semesterCode().equals(workbench.getSemester())
                        || !Objects.equals(workbench.getSourceTaskId(),snapshot.baselines().sourceTaskId()) || workbench.getSourceDraftId()!=null || workbench.getSourceDraftSlot()!=null || workbench.getSourceDraftVersion()!=null || workbench.getParticipatingCourseIds()!=null || workbench.getConfirmedParticipationCourseIds()!=null || workbench.getExclusionsVersion()!=null)throw invalid("请重新提交当前完整工作台，已应用草稿需先保存");
                var normalized=com.icss.backend.modules.schedule.util.ManualScheduleValidator.normalize(workbench.getPlacements(),OptimizationTimetable.courses(snapshot,row.semester()),row.semester(),snapshot.rules());
                if(workbench.getRulesVersion()==null || !workbench.getRulesVersion().equals(snapshot.rules().version()) || !row.workbenchHash().equals(timetables.hash(normalized)))throw invalid("工作台在计算后已改变，请重新准备");
            }
            var receipt=applications.apply(row.id(),row.revision(),actor,row.inputHash(),semester,snapshot,c);
            rows.invalidateSemester(row.semester());var invalidated=rows.get(row.id(),row.revision(),false).orElseThrow();
            rows.requireTransition(invalidated,Status.APPLIED,json(snapshot.withReceipt(receipt)),null,null,Long.parseLong(receipt.resultTaskId()));
            if(snapshot.undoOfId()!=null)jdbc.update("UPDATE schedule_change_log SET status='UNDONE',undone_at=NOW(6),undone_by=? WHERE semester_id=? AND action_type=? AND status IN ('APPLIED','INVALIDATED') AND JSON_UNQUOTE(JSON_EXTRACT(payload_json,'$.preparationId'))=?",actor,row.semester(),AUDIT_TYPE,snapshot.undoOfId());
            jdbc.update("UPDATE agent_pending_action SET status='CANCELLED' WHERE semester_id=? AND status='PENDING' AND id<>?",row.semester(),p.id());
            var response=response(receipt.undo()?"已恢复优化前已保存课表；本次补入任务已返回待排池。":"已执行当前优化方案：补入"+receipt.inserted()+"项，当前已排"+receipt.scheduled()+"项，剩余待排"+receipt.remaining()+"项。");
            response.setSessionId(row.session());response.setVerification(Map.of("status","verified","optimizationReceipt",receipt));actions.finish(p.id(),"APPLIED",json(response));return response;
        });
    }
    public View cancel(String id,Cancel request) {
        long actor=actor(false);return tx.execute(status->{var r=owned(id,request.sessionId(),actor);semesterById(r.semester(),true);r=rows.get(id,r.revision(),true).orElseThrow();
            if(r.revision()!=request.revision())throw invalid("优化版本已变化");if(r.status()==Status.APPLIED)throw invalid("优化已执行，请预览撤销");
            if(r.status()!=Status.CANCELLED){stop(r);rows.requireTransition(r,Status.CANCELLED,r.snapshot(),null,null,null);actions.invalidate(actor,r.session());}return view(rows.get(id,r.revision(),false).orElseThrow());});
    }
    public AgentChatResponse cancelAction(AgentActionRequest request) {
        var p=actions.find(request.getActionId(),false).orElseThrow(()->invalid("预览不存在"));var a=action(p.action());
        if(!Objects.equals(p.session(),request.getSessionId()) || !semesterById(p.semester(),false).getCode().equals(request.getSemesterCode()))throw invalid("预览归属不一致");
        cancel(a.preparationId(),new Cancel(request.getSessionId(),a.revision()));return response("已取消本次优化，课表没有改变。");
    }
    /** This preview is reachable only inside the task approval transaction, never by a model/tool. */
    public Receipt applyTrial(Semester semester,String baseline,Snapshot snapshot,String candidateHash) {
        requireEnabled();
        if(!TransactionSynchronizationManager.isActualTransactionActive())throw invalid("任务确认需要事务");
        long actor=actor(true);
        lockSettings();
        if(!baseline.equals(inputs.fingerprint(semester.getId())))throw invalid("正式数据已变化，请重新试排");
        var request=snapshot.request();
        var choice=snapshot.candidates().stream().filter(c->c.hash().equals(candidateHash)).findFirst()
                .orElseThrow(()->invalid("该方案不属于当前试排"));
        String id=UUID.randomUUID().toString();
        var row=new Row(id,1,null,actor,request.sessionId(),semester.getId(),UUID.randomUUID().toString(),hashes.hash(request),
                Status.READY,UUID.randomUUID().toString(),json(snapshot),baseline,snapshot.baselines().workbenchHash(),
                null,null,null,LocalDateTime.now().plusMinutes(1));
        rows.insert(row);
        var reference=select(id,new Select(row.session(),1,choice.id(),choice.hash()));
        var confirmation=new AgentActionRequest();
        confirmation.setActionId((String)reference.get("actionId"));
        confirmation.setSemesterCode(semester.getCode());
        confirmation.setSessionId(row.session());
        confirmation.setOptimizationRevision(1L);
        confirmation.setCandidateHash(candidateHash);
        return (Receipt)confirm(confirmation).getVerification().get("optimizationReceipt");
    }

    public View undo(String id,Undo request) {
        requireEnabled();long actor=actor(true);return tx.execute(status->{var origin=owned(id,request.sessionId(),actor);var semester=semesterById(origin.semester(),true);lockSettings();origin=rows.get(id,request.revision(),true).orElseThrow();
            var original=read(origin);if(origin.actor()!=actor || origin.status()!=Status.APPLIED || original.receipt()==null || original.receipt().undo())throw invalid("该优化不能重复撤销");
            if(!original.receipt().resultFingerprint().equals(inputs.fingerprint(origin.semester())))throw invalid("应用后位置、课程或规则已变化，不能覆盖后续修改");
            var req=new Prepare(request.sessionId(),request.requestId(),semester.getCode(),Mode.BALANCE,original.request().className(),Set.of(),Set.of(),true,24,1000L,"",null);
            var repeat=rows.request(actor,request.sessionId(),request.requestId());if(repeat.isPresent())return view(repeat.get());
            var captured=inputs.capture(semester,req);
            var snapshot=new Snapshot(VERSION,req,captured.baselines(),original.rules(),captured.currentRules(),captured.catalog(),captured.slots(),captured.preferences(),original.inheritedRequirements(),original.inheritedRequirements(),original.solveOptions(),captured.history(),List.of(),List.of(),null,id,origin.revision(),0,"撤销将各当前表示统一恢复到优化前已保存课表B；未保存工作台W不恢复");
            var c=timetables.validate(snapshot,original.baselines().saved(),Set.of(),"恢复优化前已保存课表",origin.semester());snapshot=snapshot.withCandidates(List.of(c),0,snapshot.searchConclusion());
            rows.retireSession(actor,request.sessionId());actions.invalidate(actor,request.sessionId());var row=new Row(UUID.randomUUID().toString(),1,null,actor,request.sessionId(),origin.semester(),request.requestId(),hashes.hash(req),Status.READY,UUID.randomUUID().toString(),json(snapshot),inputs.fingerprint(origin.semester()),snapshot.baselines().workbenchHash(),null,null,null,LocalDateTime.now().plusMinutes(10));rows.insert(row);return view(row);
        });
    }
    public com.icss.backend.modules.schedule.service.ScheduleChangeLogService.UndoResult undoFromAudit(Long logId,Map<String,Object> payload,String sessionId) {
        if(!(payload.get("version") instanceof Number v) || v.intValue()!=VERSION || !(payload.get("preparationId") instanceof String id) || !(payload.get("revision") instanceof Number revision))throw invalid("优化审计版本无效");
        var origin=rows.get(id,revision.longValue(),false).orElseThrow(()->invalid("优化审计不存在"));
        String currentSession=sessionId==null || sessionId.isBlank()?origin.session():sessionId;
        if(!origin.session().equals(currentSession))throw invalid("请在原优化会话预览撤销，不能跨会话恢复执行权");
        var view=undo(id,new Undo(currentSession,UUID.randomUUID().toString(),revision.longValue()));
        var candidate=view.snapshot().candidates().get(0);var reference=select(view.preparationId(),new Select(currentSession,view.revision(),candidate.id(),candidate.hash()));
        return new com.icss.backend.modules.schedule.service.ScheduleChangeLogService.UndoResult(logId,AUDIT_TYPE,"恢复优化前已保存课表","已生成逆向完整预览，尚未修改课表；请查看原生优化卡并点击恢复确认按钮。",reference);
    }
    public void invalidateSession(String session) {long actor=actor(false);var row=rows.current(actor,session).orElse(null);if(row==null)return;tx.executeWithoutResult(status->{semesterById(row.semester(),true);stop(row);rows.retireSession(actor,session);actions.invalidate(actor,session);});}
    public boolean hasReport(String taskId){return taskId!=null && taskId.matches("[0-9]+") && jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='schedule_optimization_preparation'",Integer.class)>0 && rows.result(Long.parseLong(taskId)).isPresent();}
    public Map<String,Object> report(String taskId) {
        long actor=actor(false);var row=rows.result(Long.parseLong(taskId)).orElseThrow(()->new BusinessException(4004,"该任务没有优化报告"));
        if(row.actor()!=actor)throw new BusinessException(4030,"无权读取此优化报告");var s=read(row);boolean changed=s.receipt()==null || !s.receipt().resultFingerprint().equals(inputs.fingerprint(row.semester()));
        var result=new LinkedHashMap<String,Object>();result.put("taskId",taskId);result.put("resultKind","optimization");result.put("preparationId",row.id());result.put("revision",row.revision());result.put("confirmedRevision",row.revision());result.put("status","completed");result.put("currentArrangementsChanged",changed);result.put("snapshot",s);
        if(s.receipt()!=null){var solved=timetables.build(s,s.receipt().placements(),Set.of(),Set.of(),false);result.put("entries",s.effectiveRequirements().report(solved.getLessons(),solved.getTimeslots()));result.put("regularAdjustments",s.effectiveRequirements().adjustmentReport(solved.getLessons(),solved.getTimeslots()));result.put("resultPlanId",s.receipt().planId());}
        result.put("message",changed?"历史优化报告；当前安排或输入已变化，不恢复执行权":"本次优化结果及完整审计");return result;
    }
    public boolean handles(String actionId){if(actionId==null)return false;return actions.find(actionId,false).map(p->{try{var n=mapper.readTree(p.action());return Set.of(TYPE,UNDO).contains(n.path("type").asText());}catch(Exception e){return false;}}).orElse(false);}
    private Candidate candidate(Snapshot snapshot,String id,String hash){return snapshot.candidates().stream().filter(c->c.id().equals(id) && c.hash().equals(hash)).findFirst().orElseThrow(()->invalid("请选择服务器登记的当前候选"));}
    private void ready(Row row,long revision){if(row.revision()!=revision || rows.latest(row.id()).orElseThrow().revision()!=revision || row.status()!=Status.READY || !row.expires().isAfter(LocalDateTime.now()) || !row.inputHash().equals(inputs.fingerprint(row.semester())))throw invalid("优化版本已变化、过期或输入已改变，请重新准备");if(actions.solving(row.semester()))throw invalid("该学期正在排课，请完成后重新准备");}
    private Row owned(String id,String session,long actor){var row=rows.latest(id).orElseThrow(()->new BusinessException(4004,"优化任务不存在"));if(row.actor()!=actor || !Objects.equals(row.session(),session))throw new BusinessException(4030,"无权读取其他用户或会话的优化");return row;}
    private void nextStale(Row row){rows.requireTransition(row,Status.STALE,row.snapshot(),"INPUT_CHANGED","输入已变化，请重新准备",null);actions.invalidate(row.actor(),row.session());}
    private void stop(Row row){var flag=cancelled.get(row.token());if(flag!=null)flag.set(true);searches.cancel(row.token());}
    private Semester semester(String code,boolean lock){return (lock?semesters.findByCodeForUpdate(code):semesters.findByCode(code)).orElseThrow(()->invalid("学期不存在"));}
    private Semester semesterById(long id,boolean lock){return SemesterAccess.readable((lock?semesters.findByIdForUpdate(id):semesters.findById(id)).orElseThrow(()->invalid("学期不存在")));}
    private void lockSettings(){jdbc.queryForList("SELECT id FROM sys_schedule_settings WHERE id=1 FOR UPDATE");jdbc.queryForList("SELECT id FROM teacher ORDER BY id FOR UPDATE");}
    private long actor(boolean admin){var a=AuthContext.get();if(a==null || a.getUserId()==null)throw new BusinessException(4010,"请先登录");if(admin && !a.getRoles().contains("ADMIN"))throw new BusinessException(4030,"只有管理员可准备或执行优化");return a.getUserId();}
    private void requireEnabled(){if(!enabled)throw new BusinessException(4105,"课表智能优化尚未启用，原课表和修改已保留");}
    private Prepare normalize(Prepare r){if(r==null || !validator.validate(r).isEmpty())throw new BusinessException(4001,"优化参数不完整或超出范围");try{UUID.fromString(r.requestId());}catch(Exception e){throw invalid("请求编号格式无效");}return new Prepare(r.sessionId(),r.requestId(),r.semesterCode(),r.mode(),r.className(),r.requestedCourseIds()==null?Set.of():r.requestedCourseIds(),r.lockedCourseIds()==null?Set.of():r.lockedCourseIds(),r.allowCrossClass()==null?true:r.allowCrossClass(),r.maxMoves()==null?12:r.maxMoves(),r.budgetMillis()==null?60000:r.budgetMillis(),Objects.toString(r.requirementsText(),""),r.workbench());}
    private String build(){return properties.getLangchain().getRuntimeBuild()+"/optimization-v1";}
    private Action action(String value){var a=read(value,Action.class);if(a.version()!=VERSION || !Set.of(TYPE,UNDO).contains(a.type()))throw invalid("优化动作版本不兼容");return a;}
    private Snapshot read(Row row){var s=read(row.snapshot(),Snapshot.class);if(s.version()!=VERSION)throw invalid("优化快照版本不兼容");return s;}
    private <T>T read(String value,Class<T> type){try{return mapper.readValue(value,type);}catch(Exception e){throw invalid("优化记录读取失败");}}
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(Exception e){throw new BusinessException(5000,"优化记录保存失败");}}
    private View view(Row row){return new View(row.id(),row.revision(),row.status(),row.expires(),row.inputHash(),row.workbenchHash(),read(row),row.errorCode(),row.errorMessage());}
    private AgentChatResponse response(String text){var r=new AgentChatResponse();r.setProvider("local");r.setModel("rules");r.setCreatedAt(Instant.now().toEpochMilli());r.setAnswer(text);return r;}
    private static BusinessException invalid(String message){return new BusinessException(4002,message);}
}
