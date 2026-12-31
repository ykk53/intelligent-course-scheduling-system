package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.repository.ScheduleJobRepository;
import com.icss.backend.modules.schedule.service.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Bounded native readers; none creates an action or starts, undoes or confirms a job. */
@Service
public class AgentSupplementaryReadTools {
    public static final Set<String> TOOLS=Set.of("find_available_slots","read_task_progress","read_change_history");
    private final AgentRuntimeContexts contexts;
    private final AgentChangeCandidateService rows;
    private final AlternativeSlotService alternatives;
    private final ScheduleSolverService solver;
    private final ScheduleChangeLogService history;
    private final ScheduleJobRepository jobs;
    private final SemesterRepository semesters;
    private final ObjectMapper mapper;
    public AgentSupplementaryReadTools(AgentRuntimeContexts contexts,AgentChangeCandidateService rows,AlternativeSlotService alternatives,
            ScheduleSolverService solver,ScheduleChangeLogService history,ScheduleJobRepository jobs,SemesterRepository semesters,ObjectMapper mapper) {
        this.contexts=contexts;this.rows=rows;this.alternatives=alternatives;this.solver=solver;this.history=history;
        this.jobs=jobs;this.semesters=semesters;this.mapper=mapper;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=8)
    public RuntimeToolResult execute(AgentRuntimeContexts.Context context,String tool,JsonNode input) {
        var result=executeRead(context,tool,input);
        context.remember(tool,input,mapper.valueToTree(result));
        return result;
    }
    private RuntimeToolResult executeRead(AgentRuntimeContexts.Context context,String tool,JsonNode input) {
        contexts.require(context.ref);context.countRead(tool);
        if(!TOOLS.contains(tool) || input==null || !input.isObject())throw new BusinessException(4001,"读取工具参数无效");
        Set<String> keys=switch(tool) {
            case "find_available_slots"->Set.of("source_ref","row_ref","row_refs","preferred_day","preferred_start","limit","avoid_friday_afternoon","required_part");
            case "read_task_progress"->Set.of("semester_code","task_id");
            default->Set.of("semester_code","limit");
        };
        input.fieldNames().forEachRemaining(key->{if(!keys.contains(key))throw new BusinessException(4001,"未知读取参数");});
        if(tool.equals("find_available_slots")) {
            String source=text(input,"source_ref"),rowRef=text(input,"row_ref");
            if (context.pageFocus.containsKey("day")) context.checkFocusedRow(context.requireRow(source,rowRef));
            String requestedPart=input.path("required_part").asText("any");
            if(!Set.of("any","morning","afternoon","evening","daytime").contains(requestedPart))throw new BusinessException(4001,"时段筛选无效");
            if(input.has("row_refs") && (!input.path("row_refs").isArray() || input.path("row_refs").size()>2))throw new BusinessException(4001,"联合课节引用无效");
            if(input.path("row_refs").isArray() && !input.path("row_refs").isEmpty()) {
                if (context.pageFocus.containsKey("day")) throw new BusinessException(4002,"本轮只选择了一个课节");
                var refs=new ArrayList<String>();for(var ref:input.path("row_refs")){if(!ref.isTextual() || ref.asText().isBlank())throw new BusinessException(4001,"联合课节引用无效");refs.add(ref.asText());}
                if(!refs.contains(rowRef))throw new BusinessException(4001,"主课节必须属于联合查询");
                var group=rows.groupAlternatives(context,source,refs,requestedPart,integer(input,"limit",3,1,5));
                var facts=new LinkedHashMap<String,Object>();facts.put("joint",true);facts.put("options",group.options());facts.put("exhaustive",false);
                facts.put("row_ref",refs.get(0));facts.put("required_part",requestedPart);facts.put("time_part_filter_applied",!requestedPart.equals("any"));
                facts.put("placements",group.dependencyRows());facts.put("read_dependency",true);facts.put("affected_classes",group.affectedClasses());facts.put("validation_version",group.businessVersion());
                facts.put("requires_candidate_check",true);facts.put("other_courses_moved",0);
                facts.put("scope_note","两部分同时移动核验，其他课位置保持；本次未搜索其他课腾位，有限结果不证明全局无解");
                facts.put("message",group.options().isEmpty()?"本次有限直接联合移动搜索未找到通过校验的备选；未将单课结果冒充联合方案":"理论与实验已联合校验；这些备选无需移动其他课程，选定后仍须预览和按钮确认");
                String proof=context.register(Map.of("kind",tool,"source_ref",group.sourceRef(),"source_version",group.sourceVersion(),"scope",group.scope(),"facts_digest",digest(facts)));
                return new RuntimeToolResult(group.options().isEmpty()?"empty":"ok",group.sourceRef(),List.of(proof),group.scope(),group.sourceVersion(),facts,List.of(),List.of(),false,null,null);
            }
            var resolved=rows.observedSavedLesson(context,source,rowRef);var lesson=resolved.lesson();
            var original=resolved.sourceRow();source=original.sourceRef();rowRef=resolved.rowRef();
            int day=integer(input,"preferred_day",0,0,5),start=integer(input,"preferred_start",0,0,18),limit=integer(input,"limit",3,1,5);
            JsonNode avoid=input.get("avoid_friday_afternoon");if(avoid!=null && !avoid.isBoolean())throw new BusinessException(4001,"避开周五下午参数无效");
            String part=input.path("required_part").asText("any");
            String nativePart=switch(part){case "morning"->"上午";case "afternoon"->"下午";case "evening"->"晚上";case "daytime"->"白天";default->"";};
            var found=nativePart.isEmpty()?alternatives.findAlternatives(lesson.getId(),day==0?null:day,start==0?null:start,limit,avoid==null || avoid.booleanValue())
                    :alternatives.findAlternatives(lesson.getId(),day==0?null:day,start==0?null:start,limit,avoid==null || avoid.booleanValue(),nativePart);
            var nativeSource=resolved.snapshot();
            List<Map<String,Object>> options=found.stream().map(slot->{
                Map<String,Object> option=new LinkedHashMap<>();option.put("day",slot.getDayOfWeek());option.put("start",slot.getStartUnit());
                option.put("period_count",slot.getSpan());option.put("label",slot.getLabel());option.put("part",List.of("上午","下午","晚上").get(original.rules().partOf(slot.getStartUnit())));option.put("reason",slot.getReason());return option;
            }).toList();
            Map<String,Object> facts=Map.of("options",options,"exhaustive",false,"requires_candidate_check",true,"row_ref",rowRef,
                    "course_name",Objects.toString(lesson.getTeachingTask().getCourse().getCourseName(),""),"period_count",original.periodCount(),
                    "preference_mode","ranking_only","scope_note","只核验该课移动，偏好不是硬筛选；节次偏好仅在同时指定星期时生效，不代表全表无冲突",
                    "message",found.isEmpty()?"有限搜索未找到已核验备选，不代表全局无可用时段":"只列出当前原生校验通过的有限备选，生成预览前仍须重新校验");
            var enriched=new LinkedHashMap<String,Object>(facts);enriched.put("required_part",part);enriched.put("time_part_filter_applied",!nativePart.isEmpty());facts=enriched;
            enriched.put("validation_version",nativeSource.version());
            enriched.put("search_preferences",Map.of("preferred_day",day,"preferred_start",start,"avoid_friday_afternoon",avoid==null || avoid.booleanValue()));
            enriched.put("affected_classes",context.observedCourseRows(source,original.courseId()).stream().map(AgentRuntimeContexts.Context.ObservedRow::className).distinct().sorted().toList());
            if(!resolved.dependencyRows().isEmpty()){enriched.put("placements",resolved.dependencyRows());enriched.put("read_dependency",true);}
            String evidence=context.register(Map.of("kind",tool,"source_refs",List.of(source,nativeSource.sourceRef()),
                    "source_version",nativeSource.version(),"scope",original.scope(),"facts_digest",digest(facts)));
            return new RuntimeToolResult(found.isEmpty()?"empty":"ok",source,List.of(evidence),original.scope(),original.sourceVersion(),facts,List.of(),List.of(),false,null,null);
        }
        String code=text(input,"semester_code");if(!context.semesters.contains(code))throw new BusinessException(4030,"学期不在本轮可读范围");
        var semester=SemesterAccess.readable(semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在")));
        Map<String,Object> scope=new LinkedHashMap<>(Map.of("semester_code",code));Map<String,Object> facts;String version;
        if(tool.equals("read_task_progress")) {
            var raw=input.get("task_id");if(raw!=null && !raw.isTextual())throw new BusinessException(4001,"任务编号无效");
            String id=raw==null?"":raw.asText();
            if(!id.isEmpty() && !id.matches("[1-9][0-9]{0,17}"))throw new BusinessException(4001,"任务编号无效");
            var job=id.isEmpty()?jobs.findFirstBySemesterIdAndCreatedByOrderByCreatedAtDesc(semester.getId(),context.snapshot.actor()).orElse(null)
                    :jobs.findById(Long.parseLong(id)).orElseThrow(()->new BusinessException(4004,"任务不存在"));
            if(job==null) {
                String source=context.source(code+":"+tool+":latest-owned","latest-owned",digest(List.of(code,"no-owned-task")),null);
                if(source==null)return RuntimeToolResult.failure("stale","native_read_changed");
                String proof=context.register(Map.of("kind",tool,"source_ref",source,"source_version",digest(List.of(code,"no-owned-task")),"scope",Map.copyOf(scope)));
                return new RuntimeToolResult("empty",source,List.of(proof),Map.copyOf(scope),digest(List.of(code,"no-owned-task")),
                        Map.of("reason","no_owned_task","message","未找到本人在此学期创建的任务；查询其他已有任务需提供编号"),List.of(),List.of(),false,null,null);
            }
            if(job.getSemester()==null || !semester.getId().equals(job.getSemester().getId()))throw new BusinessException(4030,"任务不属于所选学期");
            id=job.getId().toString();
            var result=solver.getTaskStatus(id);scope.put("task_id",id);
            facts=new LinkedHashMap<>();facts.put("status",result.getStatus());facts.put("progress",result.getProgress());
            facts.put("elapsed_seconds",result.getElapsedSeconds());facts.put("timeout_seconds",result.getTimeoutSeconds());
            Integer count=snapshotCount(job.getResultSummaryJson());
            facts.put("placement_count",count);facts.put("result_snapshot_available",count!=null);
            facts.put("progress_kind","running".equals(result.getStatus())?"elapsed_time_estimate":"completed".equals(result.getStatus())?"completed":"unavailable");
            facts.put("failure_details_available",result.getErrorMessage()!=null && !result.getErrorMessage().isBlank());
            facts.put("created_by_current_user",job.getCreatedBy()==null?null:Objects.equals(job.getCreatedBy(),context.snapshot.actor()));
            facts.put("message","仅查询任务状态。运行中进度是原服务按耗时计算的估计，不代表实际完成百分比；数量仅取任务自身快照，不以当前课表代替。错误详情请查看任务面板");
            version=digest(facts);
        } else {
            int limit=integer(input,"limit",10,1,20);scope.put("limit",limit);
            var latest=history.listRecent(code,50);
            version=digest(latest);
            var records=latest.stream().limit(limit).map(item->{
                Map<String,Object> record=new LinkedHashMap<>();record.put("id",item.id());record.put("type",item.actionType());
                String summary=Objects.toString(item.summary(),"");record.put("summary",summary.substring(0,Math.min(summary.length(),350)));
                record.put("actor_name",item.actorName());record.put("status",item.status());record.put("created_at",Objects.toString(item.createdAt(),""));
                record.put("undone_at",Objects.toString(item.undoneAt(),""));return record;
            }).toList();
            boolean totalKnown=latest.size()<50,complete=totalKnown && records.size()==latest.size();
            facts=new LinkedHashMap<>();facts.put("records",records);facts.put("returned_count",records.size());
            facts.put("exhaustive",complete);facts.put("visible_total_count",totalKnown?latest.size():null);
            facts.put("coverage_scope","所选学期当前可读的系统调课审计，不代表系统之外或已删除的历史");
            facts.put("actor_name_definition","记录原创建人，不表示撤销操作人");
            facts.put("message",complete?"已覆盖该学期当前全部可读审计记录；草稿调整沿用方案版本，不进入此列表":"仅返回最近有限条记录；不能据此断言没有其他可读记录，草稿调整不进入此列表");
        }
        String domain=code+":"+tool+(tool.equals("read_task_progress")?":"+scope.get("task_id"):"");
        String source=context.source(domain,digest(scope),version,null);
        if(source==null)return RuntimeToolResult.failure("stale","native_read_changed");
        String evidence=context.register(Map.of("kind",tool,"source_ref",source,"source_version",version,"scope",Map.copyOf(scope)));
        return new RuntimeToolResult("ok",source,List.of(evidence),Map.copyOf(scope),version,facts,List.of(),List.of(),false,null,null);
    }
    private String text(JsonNode input,String key) {
        var value=input.get(key);if(value==null || !value.isTextual() || value.asText().isBlank() || value.asText().length()>100)throw new BusinessException(4001,"读取参数缺失或无效");
        return value.asText();
    }
    private int integer(JsonNode input,String key,int fallback,int min,int max) {
        var value=input.get(key);if(value==null)return fallback;
        if(!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue()<min || value.intValue()>max)throw new BusinessException(4001,"读取数量或时间参数无效");
        return value.intValue();
    }
    private String digest(Object value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception error){throw new BusinessException(5000,"读取摘要生成失败");}
    }
    private Integer snapshotCount(String json) {
        if(json==null || json.isBlank())return null;
        try {var placements=mapper.readTree(json).path("placements");return placements.isArray()?placements.size():null;}
        catch(com.fasterxml.jackson.core.JsonProcessingException error){throw new BusinessException(5000,"任务结果快照无效");}
    }
}
