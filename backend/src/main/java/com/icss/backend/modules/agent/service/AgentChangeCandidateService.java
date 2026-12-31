package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.schedule.dto.BatchMoveRequest;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;
import java.util.stream.Collectors;

/** Resolves only observed rows to native business previews. Never grants execution authority. */
@Service
public class AgentChangeCandidateService {
    @org.springframework.beans.factory.annotation.Autowired
    private com.icss.backend.modules.schedule.optimization.OptimizationCompatibilityGuard optimizationGuard;
    private final AgentRuntimeContexts contexts;
    private final AgentReadTools readers;
    private final AgentDraftCandidateService draftCandidates;
    private final SemesterRepository semesters;
    private final LessonRepository lessons;
    private final ClassGroupRepository classes;
    private final TimeslotService timeslots;
    private final ScheduleRuleService rules;
    private final ScheduleSolverService solver;
    private final ObjectMapper mapper;
    private final com.icss.backend.modules.agent.repository.AgentPendingActionRepository snapshots;
    public AgentChangeCandidateService(AgentRuntimeContexts contexts,AgentReadTools readers,AgentDraftCandidateService draftCandidates,
            SemesterRepository semesters,LessonRepository lessons,ClassGroupRepository classes,TimeslotService timeslots,
            ScheduleRuleService rules,ScheduleSolverService solver,ObjectMapper mapper,
            com.icss.backend.modules.agent.repository.AgentPendingActionRepository snapshots) {
        this.contexts=contexts;this.readers=readers;this.draftCandidates=draftCandidates;this.semesters=semesters;
        this.lessons=lessons;this.classes=classes;this.timeslots=timeslots;this.rules=rules;this.solver=solver;this.mapper=mapper;
        this.snapshots=snapshots;
    }

    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=8)
    public RuntimeToolResult check(AgentRuntimeContexts.Context context,JsonNode input) {
        var result=checkRead(context,input);
        context.remember("check_change_candidates",input,mapper.valueToTree(result));
        return result;
    }
    private RuntimeToolResult checkRead(AgentRuntimeContexts.Context context,JsonNode input) {
        contexts.require(context.ref);context.countRead("check_change_candidates");
        var prepared=prepare(context,input);
        String evidence=context.register(Map.of("kind","check_change_candidates","source_ref",prepared.sourceRef(),
                "source_version",prepared.sourceVersion(),"scope",prepared.scope()));
        String ref=context.registerCandidate(new AgentRuntimeContexts.Context.ChangeCandidate(prepared.sourceRef(),prepared.sourceVersion(),
                input.toString(),prepared.actionJson(),prepared.summary(),evidence));
        return new RuntimeToolResult("ok",prepared.sourceRef(),List.of(evidence),prepared.scope(),prepared.sourceVersion(),
                Map.of("candidate_ref",ref,"summary",prepared.summary(),"requires_confirmation",true),List.of(),List.of(),false,null,null);
    }

    /** Called again under the final local transaction, without spending model tool budget. */
    public Prepared revalidate(AgentRuntimeContexts.Context context,AgentRuntimeContexts.Context.ChangeCandidate candidate) {
        contexts.require(context.ref);
        try {
            Prepared fresh=prepare(context,mapper.readTree(candidate.inputJson()));
            if(!fresh.sourceVersion().equals(candidate.sourceVersion()) || !fresh.actionJson().equals(candidate.actionJson()))
                throw new BusinessException(4091,"候选或来源已变化，请重新预览");
            return fresh;
        } catch(com.fasterxml.jackson.core.JsonProcessingException error) {throw new BusinessException(4402,"候选记录无效");}
    }
    @Transactional(readOnly=true)
    public String savedPreviewRestriction(String code) {
        if (optimizationGuard==null) return "";
        var semester=semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在"));
        try { optimizationGuard.requireSupportedLessonWrite(semester); }
        catch (BusinessException e) { if(e.getCode()==4105) return e.getMessage(); throw e; }
        return "";
    }
    public record Prepared(String sourceRef,String sourceVersion,Map<String,Object> scope,String actionJson,String summary) { }
    @Transactional(readOnly=true)
    public boolean canPreview(String code) {
        return semesters.findByCode(code).filter(semester->semester.getDeletedAt()==null && Integer.valueOf(1).equals(semester.getNeedsSchedule())).isPresent();
    }

    private Prepared prepare(AgentRuntimeContexts.Context context,JsonNode input) {
        var selection=AgentChangeSelection.parse(context,context.writeSemester,input);
        var semester=SemesterAccess.writable(semesters.findByCode(context.writeSemester)
                .orElseThrow(()->new BusinessException(4004,"学期不存在")));
        var business=businessSnapshot(context,selection.scope(),semester.getId());
        AgentTaskContinuation.validateBusinessVersion(context,business.version());
        Map<String,Object> payload=new LinkedHashMap<>();payload.put("semesterCode",context.writeSemester);
        List<Map<String,Object>> moves=new ArrayList<>();List<String> summaries=new ArrayList<>();String type;
        if("draft".equals(selection.scope().get("source"))) {
            var checked=draftCandidates.verify(context,context.writeSemester,input);
            type="draft_lesson_change";payload.put("draftSlot",checked.slot());payload.put("draftId",checked.draftId());payload.put("expectedVersion",checked.draftVersion());
            for(var move:checked.moves())moves.add(Map.of("courseId",move.courseId(),"targetDay",move.targetDay(),
                    "targetStart",move.targetStart(),"targetSpan",move.sourceSpan()));
            try {
                var plan=mapper.readTree(checked.nativePlanJson());
                for(var move:plan.path("moves"))summaries.add(move.path("courseName").asText()+"（"+move.path("classNames").asText()+"）："
                        +move.path("sourceTime").asText()+" → "+move.path("targetTime").asText());
                for(var warning:plan.path("warnings"))summaries.add("提示："+warning.asText());
            } catch(com.fasterxml.jackson.core.JsonProcessingException error) {throw new BusinessException(4402,"候选记录无效");}
        } else {
            if(optimizationGuard!=null) optimizationGuard.requireSupportedLessonWrite(semester);
            type="lesson_batch";payload.put("simultaneous",true);
            verifySaved(context,selection.moves().get(0).original());
            var classNames=classes.findBySemesterId(semester.getId()).stream().collect(Collectors.toMap(row->row.getId(),row->row.getClassName()));
            List<Lesson> assigned=lessons.findAssignedBySemesterId(semester.getId());
            var requests=new ArrayList<BatchMoveRequest>();
            for(var move:selection.moves()) {
                var original=move.original();
                Set<String> observed=context.observedCourseRows(selection.sourceRef(),original.courseId()).stream()
                        .map(AgentRuntimeContexts.Context.ObservedRow::className).collect(Collectors.toSet());
                var lesson=resolveSaved(context,original,semester.getId(),classNames,assigned);
                var target=timeslots.getTimeslot(lesson.getId(),move.targetDay(),move.targetStart());
                requests.add(new BatchMoveRequest(lesson.getId(),lesson.getTimeslot().getId(),target.id()));
                moves.add(Map.of("lessonId",lesson.getId(),"sourceTimeslotId",lesson.getTimeslot().getId(),"targetTimeslotId",target.id()));
                summaries.add(lesson.getTeachingTask().getCourse().getCourseName()+"（"+String.join("、",observed.stream().sorted().toList())+"）："
                        +original.day()+"第"+original.startPeriod()+"节起，连续"+original.periodCount()+"节 → "+day(move.targetDay())+"第"+move.targetStart()+"节起，连续"+original.periodCount()+"节");
            }
            var check=solver.checkBatchMoves(semester.getId(),requests);
            if(!check.isValid())throw new BusinessException(4002,String.join("，",check.getViolations()));
        }
        payload.put("moves",moves);
        String summary="调课预览（尚未执行）：\n"+String.join("\n",summaries)+"\n请核对后使用确认按钮执行。";
        var action=new LinkedHashMap<String,Object>();action.put("type",type);action.put("status","awaiting_confirmation");action.put("summary",summary);action.put("payload",payload);
        try {return new Prepared(selection.sourceRef(),selection.sourceVersion(),selection.scope(),mapper.writeValueAsString(action),summary);}
        catch(com.fasterxml.jackson.core.JsonProcessingException error){throw new BusinessException(4402,"候选保存失败");}
    }
    public record BusinessSnapshot(String sourceRef,String version) { }
    public record ResolvedSaved(Lesson lesson,BusinessSnapshot snapshot,AgentRuntimeContexts.Context.ObservedRow sourceRow,String rowRef,List<Map<String,Object>> dependencyRows) { }
    public record GroupSlots(String sourceRef,String sourceVersion,Map<String,Object> scope,String businessVersion,
                             List<Map<String,Object>> options,List<Map<String,Object>> dependencyRows,List<String> affectedClasses) { }

    /** Two explicitly selected teaching-task types; all alternatives are checked simultaneously. */
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=8)
    public GroupSlots groupAlternatives(AgentRuntimeContexts.Context context,String source,List<String> refs,String part,int limit) {
        if(refs.size()!=2 || new HashSet<>(refs).size()!=2)throw new BusinessException(4001,"联合查询必须提供两个不同的本轮课节引用");
        var originals=refs.stream().map(ref->context.requireRow(source,ref)).toList();
        var first=originals.get(0);String code=Objects.toString(first.scope().get("semester_code"),"");
        var selection=context.rememberedTaskSelection();
        if(selection.isEmpty() && context.userInput().matches("(?s).*(?:理论课.*实验课|实验课.*理论课).*一起.*")
                && !context.userInput().matches("(?s).*(?:不是|不要|别调|别移|不调|不移|只调|只移).{0,5}(?:理论|实验).*")
                && first.scope().get("course_name") instanceof String explicitTitle && context.userInput().contains(explicitTitle)
                && context.userInput().contains(first.className())) {
            selection=Map.of("task_type","both","scope",Map.of("semester_code",code,"source","saved","draft_slot",0,"class_name",first.className(),"course_name",explicitTitle));
            context.rememberTaskSelection(selection);
        }
        if(!"both".equals(selection.get("task_type")) || !(selection.get("scope") instanceof Map<?,?> chosen)
                || !code.equals(chosen.get("semester_code")) || !"saved".equals(chosen.get("source"))
                || !Objects.equals(first.className(),chosen.get("class_name")) || !(chosen.get("course_name") instanceof String title) || title.isBlank()
                || originals.stream().anyMatch(row->!row.scope().equals(first.scope()) || !row.className().equals(first.className()) || !row.sourceVersion().equals(first.sourceVersion()))
                || originals.get(0).courseId().equals(originals.get(1).courseId()))throw new BusinessException(4002,"请先明确同一课程的理论与实验一起调整，并重新读取该课程");
        var query=mapper.createObjectNode();query.put("semester_code",code);query.put("source","saved");query.put("course_name",title);query.put("class_name","");query.put("limit",12);
        var exposed=new ArrayList<Map<String,Object>>();String completeSource=null;
        for(int page=0;page<3;page++) {
            var read=readers.execute(context,"read_timetable",query);
            if(!"ok".equals(read.status()) || read.sourceRef()==null || !read.sourceVersion().equals(first.sourceVersion()))throw new BusinessException(4091,"联合查询来源已变化，请重新读取");
            completeSource=read.sourceRef();
            exposed.addAll(mapper.convertValue(read.facts().get("placements"),new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){}));
            if(!read.truncated())break;
            if(page==2 || read.nextCursor()==null)throw new BusinessException(4002,"同名课程范围过大，请按教学任务缩小联合查询");
            query.put("source_ref",completeSource);query.put("cursor",read.nextCursor());
        }
        context.retainTaskClass(code,first.className());
        var resolved=new ArrayList<ResolvedSaved>();var kinds=new HashSet<String>();
        for(var original:originals) {
            var row=exposed.stream().filter(item->Objects.equals(((Number)item.get("course_id")).longValue(),original.courseId())
                    && original.className().equals(item.get("class_name")) && original.day().equals(item.get("day"))
                    && Objects.equals(original.startPeriod(),((Number)item.get("start_period")).intValue())
                    && Objects.equals(original.periodCount(),((Number)item.get("period_count")).intValue())).findFirst().orElseThrow(()->new BusinessException(4091,"联合课节已变化"));
            if(!title.equals(row.get("course_name")))throw new BusinessException(4002,"联合任务课程名称不匹配");
            kinds.add(Objects.toString(row.get("task_type"),""));
            resolved.add(observedSavedLesson(context,completeSource,Objects.toString(row.get("row_ref"))));
        }
        if(!kinds.equals(Set.of("theory","experimental_practical")))throw new BusinessException(4002,"联合查询须完整包含理论与实验任务");
        String stableSource=completeSource;
        resolved.sort(Comparator.comparing(item->exposed.stream().filter(row->item.rowRef().equals(row.get("row_ref"))).findFirst().orElseThrow().get("task_type").equals("theory")?0:1));
        var semester=semesters.findByCode(code).orElseThrow();var all=lessons.findAssignedBySemesterId(semester.getId());
        var moving=resolved.stream().map(item->item.lesson().getId()).collect(Collectors.toSet());
        var rules=first.rules();
        List<List<int[]>> targets=new ArrayList<>();
        for(var item:resolved) {
            var target=new ArrayList<int[]>();var lesson=item.lesson();int span=item.sourceRow().periodCount();
            for(int day=1;day<=5;day++)for(int start=1;start+span-1<=rules.totalPeriods();start++) {
                if(!rules.isLegalStart(start,span) || !matchesPart(rules,start,span,part)
                        || lesson.getTimeslot().getDayOfWeek()==day && lesson.getTimeslot().getPeriodNumber()==start)continue;
                boolean busy=false;
                for(var other:all)if(!moving.contains(other.getId()) && other.getTimeslot()!=null && other.getTimeslot().getDayOfWeek()==day
                        && overlaps(start,span,other.getTimeslot().getPeriodNumber(),other.getSpanUnits()==null?1:other.getSpanUnits())
                        && (sameTeacher(lesson,other) || !Collections.disjoint(lesson.getClassGroupIdSet(),other.getClassGroupIdSet()))) {busy=true;break;}
                if(!busy)target.add(new int[]{day,start});
            }
            targets.add(target);
        }
        var pairs=new ArrayList<int[]>();
        for(var left:targets.get(0))for(var right:targets.get(1))if(left[0]!=right[0] || !overlaps(left[1],resolved.get(0).sourceRow().periodCount(),right[1],resolved.get(1).sourceRow().periodCount()))
            pairs.add(new int[]{left[0],left[1],right[0],right[1]});
        pairs.sort(Comparator.comparingInt((int[] p)->p[0]==p[2] && p[1]+resolved.get(0).sourceRow().periodCount()==p[3]?0:p[0]==p[2]?1:2)
                .thenComparingInt(p->p[0]).thenComparingInt(p->p[1]).thenComparingInt(p->p[2]).thenComparingInt(p->p[3]));
        List<Map<String,Object>> options=new ArrayList<>();long until=System.nanoTime()+3_000_000_000L;int checks=0;
        for(var pair:pairs) {
            if(options.size()>=limit || ++checks>32 || System.nanoTime()>until)break;
            var requests=new ArrayList<BatchMoveRequest>();var moves=new ArrayList<Map<String,Object>>();var labels=new ArrayList<String>();
            try {
                for(int i=0;i<2;i++) {
                    var item=resolved.get(i);int day=pair[i*2],start=pair[i*2+1];var target=timeslots.getTimeslot(item.lesson().getId(),day,start);
                    requests.add(new BatchMoveRequest(item.lesson().getId(),item.lesson().getTimeslot().getId(),target.id()));
                    moves.add(Map.of("row_ref",item.rowRef(),"course_id",item.sourceRow().courseId(),"target_day",day,"target_start",start,"period_count",item.sourceRow().periodCount()));
                    labels.add((i==0?"理论":"实验/实践")+"："+day(day)+" 第"+start+"–"+(start+item.sourceRow().periodCount()-1)+"节");
                }
                if(!solver.checkBatchMoves(semester.getId(),requests).isValid())continue;
                options.add(Map.of("moves",List.copyOf(moves),"label",String.join("；",labels),"part",part.equals("daytime")?"白天":part,
                        "period_count",resolved.stream().mapToInt(item->item.sourceRow().periodCount()).sum(),"other_courses_moved",0));
            }catch(BusinessException rejected) {if(rejected.getCode()==4091)throw rejected;}
        }
        var affected=resolved.stream().flatMap(item->context.observedCourseRows(stableSource,item.sourceRow().courseId()).stream()).map(AgentRuntimeContexts.Context.ObservedRow::className).distinct().sorted().toList();
        return new GroupSlots(stableSource,first.sourceVersion(),resolved.get(0).sourceRow().scope(),resolved.get(0).snapshot().version(),List.copyOf(options),List.copyOf(exposed),affected);
    }
    private static boolean overlaps(int a,int aSpan,int b,int bSpan){return a<b+bSpan && b<a+aSpan;}
    private static boolean sameTeacher(Lesson a,Lesson b){return a.getTeachingTask()!=null && b.getTeachingTask()!=null && a.getTeachingTask().getTeacher()!=null && b.getTeachingTask().getTeacher()!=null && Objects.equals(a.getTeachingTask().getTeacher().getId(),b.getTeachingTask().getTeacher().getId());}
    private static boolean matchesPart(com.icss.backend.modules.system.dto.ScheduleRules rules,int start,int span,String part){
        int first=rules.partOf(start),last=rules.partOf(start+span-1);
        return switch(part){case "daytime"->first<2 && last<2;case "morning"->first==0 && last==0;case "afternoon"->first==1 && last==1;case "evening"->first==2 && last==2;default->true;};
    }
    BusinessSnapshot businessSnapshot(AgentRuntimeContexts.Context context,Map<String,Object> scope,Long semesterId) {
        String domain=scope.get("semester_code")+":business";
        String timetable=scope.get("semester_code")+":"+scope.get("source")+("draft".equals(scope.get("source"))?":"+scope.get("draft_slot"):"");
        context.linkDomains(timetable,domain);
        String version=snapshots.snapshot(semesterId);
        String ref=context.source(domain,"native-business",version,null);
        if(ref==null)throw new BusinessException(4091,"实际课节、资源或规则已变化，请重新读取");
        return new BusinessSnapshot(ref,version);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=8)
    public ResolvedSaved observedSavedLesson(AgentRuntimeContexts.Context context,String sourceRef,String rowRef) {
        contexts.require(context.ref);
        var original=context.requireRow(sourceRef,rowRef);
        if(!"saved".equals(original.scope().get("source")))throw new BusinessException(4002,"当前可用时段查询仅支持已保存且对应实际课节的课表");
        String code=Objects.toString(original.scope().get("semester_code"),"");
        if(!context.semesters.contains(code))throw new BusinessException(4030,"学期不在本轮可读范围");
        var semester=SemesterAccess.readable(semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在")));
        var snapshot=businessSnapshot(context,original.scope(),semester.getId());verifySaved(context,original);
        solver.verifySavedCoverage(semester.getId());
        var names=classes.findBySemesterId(semester.getId()).stream().collect(Collectors.toMap(row->row.getId(),row->row.getClassName()));
        var assigned=lessons.findAssignedBySemesterId(semester.getId());
        try {return new ResolvedSaved(resolveSaved(context,original,semester.getId(),names,assigned),snapshot,original,rowRef,List.of());}
        catch(RuntimeToolArgumentException error) {
            if(!error.safeCode().equals("complete_course_required"))throw error;
            // Availability depends on the complete same native course. Read that
            // bounded dependency locally; no guessed identity or execution authority.
            var query=mapper.valueToTree(Map.of("semester_code",code,"source","saved","course_id",original.courseId(),"class_name","","limit",12));
            var complete=readers.execute(context,"read_timetable",query);
            if(!complete.status().equals("ok") || complete.sourceRef()==null || complete.truncated())throw error;
            var placements=mapper.valueToTree(complete.facts()).path("placements");
            for(var row:placements)if(original.className().equals(row.path("class_name").asText()) && row.path("course_id").asLong()==original.courseId()
                    && original.day().equals(row.path("day").asText()) && row.path("start_period").asInt()==original.startPeriod() && row.path("period_count").asInt()==original.periodCount()) {
                String ref=row.path("row_ref").asText();var effective=context.requireRow(complete.sourceRef(),ref);
                var lesson=resolveSaved(context,effective,semester.getId(),names,assigned);
                if(original.className().equals(original.scope().get("class_name")))context.retainTaskClass(code,original.className());
                var exposed=mapper.convertValue(placements,new com.fasterxml.jackson.core.type.TypeReference<List<Map<String,Object>>>(){});
                return new ResolvedSaved(lesson,snapshot,effective,ref,List.copyOf(exposed));
            }
            throw error;
        }
    }
    private void verifySaved(AgentRuntimeContexts.Context context,AgentRuntimeContexts.Context.ObservedRow original) {
        var query=mapper.createObjectNode();
        for(String key:List.of("semester_code","source","class_name","teacher_name","course_name","course_id","day"))
            if(original.scope().containsKey(key))query.set(key,mapper.valueToTree(original.scope().get(key)));
        query.put("source_ref",original.sourceRef());var fresh=readers.verifySnapshot(context,query);
        if(!"ok".equals(fresh.status()) || !original.sourceRef().equals(fresh.sourceRef()) || !original.sourceVersion().equals(fresh.sourceVersion()))
            throw new BusinessException(4091,"课表来源已变化，请重新读取");
    }
    private Lesson resolveSaved(AgentRuntimeContexts.Context context,AgentRuntimeContexts.Context.ObservedRow original,Long semesterId,
                                Map<Long,String> names,List<Lesson> assigned) {
        if(!original.rules().equals(rules.getLessonRules(semesterId)))throw new BusinessException(4002,"实际课节规则与保存课表不同，请重新保存课表");
        Set<String> observed=context.observedCourseRows(original.sourceRef(),original.courseId()).stream()
                .map(AgentRuntimeContexts.Context.ObservedRow::className).collect(Collectors.toSet());
        var matched=assigned.stream().filter(row->row.getTeachingTask()!=null && row.getTeachingTask().getCourse()!=null
                && original.courseId().equals(row.getTeachingTask().getCourse().getId()) && row.getTimeslot()!=null
                && original.day().equals(day(row.getTimeslot().getDayOfWeek())) && Objects.equals(original.startPeriod(),row.getTimeslot().getPeriodNumber())
                && Objects.equals(original.periodCount(),row.getSpanUnits())
                && row.getClassGroupIdSet().stream().map(names::get).collect(Collectors.toSet()).equals(observed)
                && (row.getTeachingTask().getClassAssignments()==null || row.getTeachingTask().getClassAssignments().isEmpty()
                    || row.getTeachingTask().getClassAssignments().stream().map(assignment->assignment.getClassGroup()==null?null:assignment.getClassGroup().getClassName())
                        .collect(Collectors.toSet()).equals(observed))).toList();
        if(matched.size()!=1 || observed.contains(null))throw new RuntimeToolArgumentException(RuntimeToolArgumentException.Reason.COMPLETE_COURSE_REQUIRED);
        return matched.get(0);
    }
    private static String day(Integer value) {return value==null || value<1 || value>7?"":List.of("周一","周二","周三","周四","周五","周六","周日").get(value-1);}
}
