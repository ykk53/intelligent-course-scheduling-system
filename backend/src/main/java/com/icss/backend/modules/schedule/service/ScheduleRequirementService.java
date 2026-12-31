package com.icss.backend.modules.schedule.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.RequirementPreparation;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.requirements.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.time.LocalDateTime;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementContracts.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

/** Database-backed confirmation. Model calls are deliberately outside all transaction callbacks. */
@Service
public class ScheduleRequirementService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.beans.factory.ObjectProvider<com.icss.backend.modules.schedule.optimization.ScheduleOptimizationService> optimizations;
    @jakarta.persistence.PersistenceContext
    private jakarta.persistence.EntityManager entityManager;
    private final RequirementPreparationRepository preparations;
    private final SemesterRepository semesters;
    private final ScheduleJobRepository jobs;
    private final RequirementContextService contexts;
    private final RequirementParserClient parser;
    private final ObjectProvider<ScheduleService> schedules;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final boolean enabled;
    public ScheduleRequirementService(RequirementPreparationRepository preparations,SemesterRepository semesters,
            ScheduleJobRepository jobs,RequirementContextService contexts,RequirementParserClient parser,
            ObjectProvider<ScheduleService> schedules,TransactionTemplate tx,ObjectMapper mapper,
            @Value("${schedule.requirements.enabled:false}") boolean enabled) {
        this.preparations=preparations;this.semesters=semesters;this.jobs=jobs;this.contexts=contexts;
        this.parser=parser;this.schedules=schedules;
        this.tx=new TransactionTemplate(Objects.requireNonNull(tx.getTransactionManager()));
        this.tx.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.mapper=mapper;this.enabled=enabled;
    }
    public View prepare(Prepare input) {
        requireEnabled();long actor=actor(true);
        if(input==null || input.run()==null || input.baseline()==null || input.run().getSemester()==null
                || input.run().getSpecialRequirements()==null || input.run().getSpecialRequirements().isBlank()
                || input.run().getSpecialRequirements().length()>1000 || input.run().getPreparationId()!=null
                || input.run().getConfirmedRequirements()!=null)throw invalid("请填写最多1000字的特殊要求及完整工作台安排");
        String text=input.run().getSpecialRequirements().trim();
        if(RequirementCompiler.fragments(text).size()>24)throw invalid("要求片段不能超过24条");
        validateOptions(input.run());
        var initial=tx.execute(status->{var semester=semester(input.run().getSemester(),false);notRunning(semester);
            var context=contexts.load(semester,input.baseline());
            input.baseline().setPlacements(contexts.validateBaseline(context,semester,input.baseline()));
            return contexts.load(semester,input.baseline());});
        var selected=initial.candidates().stream().filter(c->c.type()==ScopeType.ALL || !c.name().isBlank() && text.contains(c.name())).limit(160).toList();
        Parsed parsed=input.manualRules()==null?parser.parse(new ParseContext(text,RequirementCompiler.fragments(text),selected,initial.timeRules())):input.manualRules();
        var editable=RequirementCompiler.editable(parsed,initial.candidates(),text,input.manualRules()!=null);
        for(var relaxation:parsed.relaxations())if(relaxation.evidenceText()==null || relaxation.evidenceText().isBlank() || !text.contains(relaxation.evidenceText()))throw invalid("常规放宽缺少原文依据");
        if(input.manualRules()!=null)editable=editable.stream().map(e->new EditableRule(e.id(),e.suggestion(),e.scopeRef(),e.priorityClass(),e.weightStrength(),e.windows(),"USER_EDIT",e.suggestedPriority(),
                e.priorityClass()==Priority.MUST?"NOT_APPLICABLE":e.suggestion().weightStrength()==null?"SERVER_DEFAULT":"USER_EDIT")).toList();
        final var confirmedEdits=editable;
        return tx.execute(status->{
            // OpenEntityManagerInView can otherwise replay entities loaded before the external model call.
            if(entityManager!=null)entityManager.clear();
            var semester=semester(input.run().getSemester(),true);notRunning(semester);
            var context=contexts.load(semester,input.baseline());
            if(!context.fingerprint().equals(initial.fingerprint()))throw stale();
            var snapshot=compile(text,input.run(),input.baseline(),confirmedEdits,parsed.relaxations(),parsed.coverage(),context,semester)
                    .withAudit(1,input.manualRules()==null?"MODEL_PARSED":"MANUAL_ENTRY",List.of());
            preparations.deleteRetainedUnconsumed(actor,semester.getId(),LocalDateTime.now().minusDays(7));
            var row=new RequirementPreparation();row.setId(UUID.randomUUID().toString());row.setActorId(actor);row.setSemesterId(semester.getId());
            row.setRevision(1);row.setStatus(snapshot.issues().isEmpty()?"READY":"NEEDS_INPUT");row.setSnapshotJson(json(snapshot));
            row.setInputFingerprint(context.fingerprint());row.setExpiresAt(LocalDateTime.now().plusMinutes(30));
            row.setCreatedAt(LocalDateTime.now());row.setUpdatedAt(row.getCreatedAt());preparations.saveAndFlush(row);
            return view(row,snapshot);
        });
    }
    public View get(String id) {
        long actor=actor(false);
        return tx.execute(status->{var semester=semesters.findByIdForUpdate(ownedSemester(id,actor)).orElseThrow(()->invalid("学期不存在"));
            SemesterAccess.readable(semester);
            var row=ownedLocked(id,actor);var snapshot=read(row);
            if(Set.of("READY","NEEDS_INPUT").contains(row.getStatus())) {
                if(row.getExpiresAt().isBefore(LocalDateTime.now()))row.setStatus("EXPIRED");
                else if(!RequirementSet.POLICY.equals(snapshot.policyVersion()) || !fingerprintMatches(semester,snapshot.baseline(),row.getInputFingerprint()))row.setStatus("INVALIDATED");
                preparations.save(row);
            }
            return view(row,snapshot);
        });
    }
    public View revise(String id,Revise request) {
        if(request==null || !request.cancel())requireEnabled();long actor=actor(true);
        if(request==null || request.changes()==null || request.changes().size()>24)throw invalid("修改要求参数无效");
        return tx.execute(status->{var semester=semesters.findByIdForUpdate(ownedSemester(id,actor)).orElseThrow(()->invalid("学期不存在"));
            var row=ownedLocked(id,actor);var old=read(row);
            if(row.getRevision()!=request.expectedRevision() || "CONSUMED".equals(row.getStatus()) || "CANCELLED".equals(row.getStatus()))throw stale();
            if(request.cancel()){row.setStatus("CANCELLED");row.setRevision(row.getRevision()+1);row.setUpdatedAt(LocalDateTime.now());preparations.save(row);return view(row,old);}
            if(!RequirementSet.POLICY.equals(old.policyVersion()))throw stale();
            SemesterAccess.writable(semester);notRunning(semester);
            var context=contexts.load(semester,old.baseline());
            // Expiry may be renewed only by a new validated revision. Changed business data needs a new preparation.
            if(!row.getInputFingerprint().equals(context.fingerprint()))throw stale();
            Map<String,Change> changes=new HashMap<>();
            for(var change:request.changes())if(change==null || change.ruleId()==null || changes.putIfAbsent(change.ruleId(),change)!=null)throw invalid("重复或缺失规则标识");
            Set<String> known=new HashSet<>();var edits=new ArrayList<EditableRule>();
            for(var e:old.rules()) {
                known.add(e.id());var c=changes.get(e.id());
                if(c==null){edits.add(e);continue;}
                if(c.priorityClass()==null || c.windows()==null)throw invalid("请提供类别与时间窗口");
                edits.add(new EditableRule(e.id(),e.suggestion(),c.scopeRef(),c.priorityClass(),c.priorityClass()==Priority.MUST?null:c.weightStrength(),c.windows(),
                        c.priorityClass()!=e.priorityClass()?"USER_EDIT":e.priorityOrigin(),e.suggestedPriority(),
                        c.priorityClass()==Priority.MUST?"NOT_APPLICABLE":!Objects.equals(c.weightStrength(),e.weightStrength())?"USER_EDIT":e.strengthOrigin()));
            }
            if(!known.containsAll(changes.keySet()))throw invalid("修改包含不存在的规则");
            var relaxations=old.relaxations();
            if(request.regularWeightChoices()!=null && !request.regularWeightChoices().isEmpty()) {
                var knownGoals=relaxations.stream().map(Relaxation::kind).collect(java.util.stream.Collectors.toSet());
                if(!knownGoals.containsAll(request.regularWeightChoices().keySet()))throw invalid("常规放宽修改缺少原文依据");
                relaxations=relaxations.stream().map(r->new Relaxation(r.kind(),request.regularWeightChoices().getOrDefault(r.kind(),r.choice()),r.evidenceText(),r.reason())).toList();
            }
            var snapshot=compile(old.sourceText(),old.run(),old.baseline(),edits,relaxations,old.coverage(),context,semester)
                    .withAudit(row.getRevision()+1,"USER_REVISED",old.revisions());
            row.setRevision(row.getRevision()+1);row.setConfirmedRevision(null);row.setSnapshotJson(json(snapshot));row.setStatus(snapshot.issues().isEmpty()?"READY":"NEEDS_INPUT");
            row.setExpiresAt(LocalDateTime.now().plusMinutes(30));row.setUpdatedAt(LocalDateTime.now());preparations.saveAndFlush(row);return view(row,snapshot);
        });
    }
    public Map<String,String> consume(ScheduleRunRequest request) {
        long actor=actor(true);
        if(request==null || request.getPreparationId()==null || request.getRevision()==null || request.getRevision()<1 || request.getRequestId()==null)
            throw invalid("请确认当前版本的特殊要求");
        try{if(!UUID.fromString(request.getRequestId()).toString().equals(request.getRequestId()))throw new IllegalArgumentException();}
        catch(IllegalArgumentException e){throw invalid("启动请求编号无效");}
        String requestHash=contexts.hash(Arrays.asList(request.getPreparationId(),request.getRevision(),request.getSemester()));
        if(request.getConstraints()!=null || request.getDateRange()!=null || request.getSpecialRequirements()!=null)
            throw invalid("确认启动只接受准备编号、版本、学期和请求编号");
        return tx.execute(status->{
            if(!enabled) {
                var receipt=preparations.findByActorIdAndRequestId(actor,request.getRequestId()).orElse(null);
                if(receipt!=null && requestHash.equals(receipt.getRequestFingerprint()))return Map.of("taskId",receipt.getTaskId(),"preparationId",receipt.getId());
                requireEnabled();
            }
            var semester=semester(request.getSemester(),true);
            var previous=preparations.findByActorIdAndRequestId(actor,request.getRequestId()).orElse(null);
            if(previous!=null) {
                if(!requestHash.equals(previous.getRequestFingerprint()))throw invalid("同一请求编号不能用于不同启动内容");
                return Map.of("taskId",previous.getTaskId(),"preparationId",previous.getId());
            }
            var row=ownedLocked(request.getPreparationId(),actor);var snapshot=read(row);
            if(!RequirementSet.POLICY.equals(snapshot.policyVersion()))throw stale();
            if(!semester.getId().equals(row.getSemesterId()) || row.getRevision()!=request.getRevision()
                    || !"READY".equals(row.getStatus()) || row.getExpiresAt().isBefore(LocalDateTime.now()))throw stale();
            notRunning(semester);
            var context=contexts.load(semester,snapshot.baseline());
            if(!context.fingerprint().equals(row.getInputFingerprint()))throw stale();
            var rechecked=compile(snapshot.sourceText(),snapshot.run(),snapshot.baseline(),snapshot.rules(),snapshot.relaxations(),snapshot.coverage(),context,semester);
            if(!rechecked.issues().isEmpty())throw new BusinessException(4002,String.join("；",rechecked.issues()));
            schedules.getObject().saveSchedule(snapshot.baseline());
            var run=mapper.convertValue(snapshot.run(),ScheduleRunRequest.class);run.setPreparationId(row.getId());run.setConfirmedRequirements(rechecked.compiled());
            var task=schedules.getObject().runSmartSchedule(run);
            row.setStatus("CONSUMED");row.setConfirmedRevision(row.getRevision());row.setTaskId(task.get("taskId"));
            row.setRequestId(request.getRequestId());row.setRequestFingerprint(requestHash);row.setUpdatedAt(LocalDateTime.now());
            // The committed baseline and synchronized native tasks become the solve dependency version.
            row.setInputFingerprint(contexts.load(semester,snapshot.baseline()).fingerprint());preparations.saveAndFlush(row);
            return Map.of("taskId",row.getTaskId(),"preparationId",row.getId());
        });
    }
    /** Called in the existing publication transaction, after acquiring the semester lock. */
    public void verifyPublication(String preparationId,Semester semester) {
        if(preparationId==null)return;
        var row=preparations.findForUpdate(preparationId).orElseThrow(ScheduleRequirementService::stale);
        if(!"CONSUMED".equals(row.getStatus()) || !row.getSemesterId().equals(semester.getId())
                || !RequirementSet.POLICY.equals(read(row).policyVersion())
                || !row.getInputFingerprint().equals(contexts.load(semester,read(row).baseline()).fingerprint()))
            throw new BusinessException(4002,"排课期间要求依赖数据已变化，结果未发布，请重新准备");
    }
    public String resultFingerprint(String preparationId,Semester semester) {
        var row=preparations.findById(preparationId).orElseThrow(ScheduleRequirementService::stale);
        return contexts.load(semester,read(row).baseline()).fingerprint();
    }
    public void savePublishedReport(String preparationId,PublishedReport report) {
        var row=preparations.findForUpdate(preparationId).orElseThrow(ScheduleRequirementService::stale);
        if(!"CONSUMED".equals(row.getStatus()) || !Objects.equals(row.getTaskId(),report.taskId()))throw stale();
        row.setSnapshotJson(json(read(row).withReport(report)));row.setUpdatedAt(LocalDateTime.now());preparations.saveAndFlush(row);
    }
    private boolean fingerprintMatches(Semester semester,ScheduleSaveRequest baseline,String expected) {
        if(baseline.getSourceTaskId()!=null && !baseline.getSourceTaskId().isBlank()) {
            long sourceId;
            try{sourceId=Long.parseLong(baseline.getSourceTaskId());}catch(NumberFormatException error){return false;}
            var source=jobs.findById(sourceId).orElse(null);
            // A transactional rule-service exception would mark the enclosing state-refresh transaction rollback-only.
            // Detect the native invalidated source before invoking that validating proxy.
            if(source==null || !"completed".equals(source.getStatus()) || !semester.getId().equals(source.getSemester().getId()))return false;
        }
        try{return expected!=null && expected.equals(contexts.load(semester,baseline).fingerprint());}
        catch(BusinessException error){if(Set.of(4002,4004).contains(error.getCode()))return false;throw error;}
    }
    public Map<String,Object> report(String taskId) {
        if(optimizations!=null && optimizations.getObject().hasReport(taskId))return optimizations.getObject().report(taskId);
        long actor=actor(false);
        return tx.execute(status->{
            var row=preparations.findByTaskId(taskId).orElseThrow(()->new BusinessException(4004,"此任务没有特殊要求报告"));
            if(row.getActorId()!=actor)throw new BusinessException(4030,"无权访问此要求报告");
            semesters.findByIdForUpdate(row.getSemesterId()).orElseThrow(()->new BusinessException(4004,"学期不存在"));
            var job=jobs.findById(Long.parseLong(taskId)).orElseThrow(()->new BusinessException(4004,"排课任务不存在"));
            SemesterAccess.readable(job.getSemester());
            try {
                var summary=job.getResultSummaryJson()==null?mapper.createObjectNode():mapper.readTree(job.getResultSummaryJson());
                var snapshot=read(row);var published=snapshot.publishedReport();
                String fingerprint=published==null?summary.path("requirementsResultFingerprint").asText():published.fingerprint();
                boolean changed=!"completed".equals(job.getStatus()) || !fingerprintMatches(job.getSemester(),snapshot.baseline(),fingerprint);
                Map<String,Object> result=new LinkedHashMap<>();result.put("taskId",taskId);result.put("status",job.getStatus());result.put("preparationId",row.getId());
                result.put("confirmedRevision",row.getConfirmedRevision());result.put("entries",published==null?summary.path("requirementsReport"):published.entries());result.put("resultPlanId",published==null?summary.path("resultPlanId"):published.planId());
                result.put("regularAdjustments",published==null?summary.path("regularAdjustments"):published.regularAdjustments());
                result.put("currentArrangementsChanged",changed);result.put("message",changed?"原求解结果报告，当前安排或相关输入已改变":"该报告仅说明本次求解结果，后续手工修改需重新核验");return result;
            }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new BusinessException(5000,"要求报告读取失败");}
        });
    }
    private Snapshot compile(String text,ScheduleRunRequest run,ScheduleSaveRequest baseline,List<EditableRule> edits,
            List<Relaxation> relaxations,List<Coverage> coverage,RequirementContextService.Context context,Semester semester) {
        var result=RequirementCompiler.compile(edits,relaxations,context.candidates(),coverage,context.timeRules());
        var issues=new ArrayList<>(result.issues());
        if(context.courses().isEmpty())issues.add("范围没有参与排课的教学任务，要求不能生效");
        if(issues.isEmpty()) {
            var options=com.icss.backend.modules.schedule.solver.ScheduleSolveOptions.fromConstraints(run.getConstraints());
            issues.addAll(options.isFixImportedPositions()?contexts.preflight(context,semester,baseline,result.rules(),options)
                    :contexts.preflight(context,semester,baseline,result.rules()));
        }
        return new Snapshot(text,run,baseline,List.copyOf(edits),relaxations,coverage,context.candidates(),result.rules(),List.copyOf(issues),context.timeRules(),RequirementSet.POLICY,context.fingerprint());
    }
    private Semester semester(String code,boolean lock) {
        if(code==null || code.isBlank())throw invalid("请选择学期");
        return SemesterAccess.writable((lock?semesters.findByCodeForUpdate(code):semesters.findByCode(code)).orElseThrow(()->invalid("学期不存在")));
    }
    private void notRunning(Semester semester){if(jobs.existsBySemesterIdAndStatusIn(semester.getId(),List.of("pending","running")))throw new BusinessException(4002,"当前学期正在排课，请完成后再准备");}
    private Long ownedSemester(String id,long actor){return preparations.findOwnedSemesterId(id,actor).orElseThrow(()->new BusinessException(4004,"准备记录不存在或无权访问"));}
    private RequirementPreparation ownedLocked(String id,long actor){var row=preparations.findForUpdate(id).orElseThrow(()->new BusinessException(4004,"准备记录不存在"));if(row.getActorId()!=actor)throw new BusinessException(4030,"无权访问此准备记录");return row;}
    private View view(RequirementPreparation row,Snapshot snapshot){return new View(row.getId(),row.getRevision(),row.getStatus(),row.getExpiresAt(),snapshot,row.getTaskId(),row.getConfirmedRevision());}
    private Snapshot read(RequirementPreparation row){try{return mapper.readValue(row.getSnapshotJson(),Snapshot.class);}catch(Exception e){throw new BusinessException(5000,"要求快照读取失败");}}
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(Exception e){throw new BusinessException(5000,"要求快照保存失败");}}
    private void requireEnabled(){if(!enabled)throw new BusinessException(4105,"特殊要求功能尚未启用，输入和工作台已保留");}
    private static long actor(boolean admin){var s=AuthContext.get();if(s==null || s.getUserId()==null)throw new BusinessException(4010,"请先登录");if(admin && !s.getRoles().contains("ADMIN"))throw new BusinessException(4030,"仅管理员可准备和启动排课");return s.getUserId();}
    private static void validateOptions(ScheduleRunRequest run){var supported=com.icss.backend.modules.schedule.solver.ScheduleSolveOptions.CONSTRAINT_NAMES;if(run.getConstraints()!=null && (run.getConstraints().size()>supported.size() || run.getConstraints().stream().anyMatch(s->s==null || !supported.contains(s))))throw invalid("存在不支持的常规排课选项");com.icss.backend.modules.schedule.solver.ScheduleSolveOptions.fromConstraints(run.getConstraints());}
    private static BusinessException invalid(String message){return new BusinessException(4001,message);}
    private static BusinessException stale(){return new BusinessException(4002,"准备记录、规则版本或输入数据已变化，请重新准备并确认");}
}
