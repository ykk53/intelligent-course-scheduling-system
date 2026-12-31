package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.service.ScheduleAnalysisService;
import com.icss.backend.modules.schedule.service.ScheduleService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;

/** Reuses business readers and metrics; never routes through chat or executes writes. */
@Service
public class AgentReadTools {
    public static final Map<String,String> METRIC_GLOSSARY=Map.of(
            "hard_constraint","硬约束是必须满足、不可让步的可行性条件；例如假设要求周五必须完全无课。“尽量少排”不是硬约束",
            "soft_preference","软偏好是在硬约束满足后尽量优化、允许权衡让步的目标；“尽量”“最好”表达软偏好，不保证一定达到。概念举例不代表本系统已登记规则",
            "class_blocks","按班级的一条课程排课记录算一个课块，包含该课程自身连续节数；相邻不同课程不合并成一个课块",
            "class_periods","所选班级课块的连续节数累加；多条记录重合时仍分别计数，不是实际上课钟点",
            "occupied_periods","所选范围实际占用的不同节次的并集，重合节次只计一次；与班级课时总量不同");
    private static final Set<String> TIMETABLE_KEYS = Set.of("semester_code", "source", "class_name", "teacher_name", "day", "source_ref", "cursor", "limit", "draft_slot", "course_name", "course_id");
    private final SemesterRepository semesters;
    private final CourseRepository courses;
    private final ScheduleService schedules;
    private final ScheduleAnalysisService analyses;
    private final EntityResolutionService entities;
    private final ObjectMapper mapper;
    private final com.icss.backend.modules.schedule.service.ScheduleExclusionService exclusions;
    private final com.icss.backend.modules.schedule.service.ScheduleDraftService drafts;

    public AgentReadTools(SemesterRepository semesters, CourseRepository courses, ScheduleService schedules,
                          ScheduleAnalysisService analyses, EntityResolutionService entities, ObjectMapper mapper) {
        this(semesters,courses,schedules,analyses,entities,mapper,null);
    }
    public AgentReadTools(SemesterRepository semesters, CourseRepository courses, ScheduleService schedules,
                          ScheduleAnalysisService analyses, EntityResolutionService entities, ObjectMapper mapper,
                          com.icss.backend.modules.schedule.service.ScheduleDraftService drafts) {
        this(semesters,courses,schedules,analyses,entities,mapper,drafts,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public AgentReadTools(SemesterRepository semesters, CourseRepository courses, ScheduleService schedules,
                          ScheduleAnalysisService analyses, EntityResolutionService entities, ObjectMapper mapper,
                          com.icss.backend.modules.schedule.service.ScheduleDraftService drafts,
                          com.icss.backend.modules.schedule.service.ScheduleExclusionService exclusions) {
        this.semesters = semesters; this.courses = courses; this.schedules = schedules;
        this.analyses = analyses; this.entities = entities; this.mapper = mapper; this.drafts=drafts;this.exclusions=exclusions;
    }

    /** Only the actual new user turn may select a different identity, verified natively. */
    @Transactional(readOnly=true,timeout=8)
    public void confirmUserIdentity(AgentRuntimeContexts.Context context,String input) {
        confirmUserIdentity(context,input,Map.of(),List.of(),Map.of());
    }
    @Transactional(readOnly=true,timeout=8)
    public void confirmUserIdentity(AgentRuntimeContexts.Context context,String input,Object responseContext,
            List<Map<String,String>> recentMessages,Map<String,Object> queryTask) {
        String normalized=input.trim().replace('：',':').replaceFirst("[。！!]$","");
        if(context.identityGuards().isEmpty())return;
        var affirmative=AgentIdentityConfirmation.affirmed(context,input,responseContext,recentMessages,queryTask);
        if(!affirmative.isEmpty()) {
            confirmRegisteredIdentity(context,Objects.toString(affirmative.get("entity_type")),Objects.toString(affirmative.get("semester_code")),Objects.toString(affirmative.get("canonical_name")));
            return;
        }
        if(AgentQueryMemory.acknowledgementWithoutChoice(input))return;
        var declaration=java.util.regex.Pattern.compile("^(?:确认)?(班级|教师|老师|课程)(?:名称)?(?:叫做|叫|是|名为|:)[ ]*(.+)$").matcher(normalized);
        String type="",target=normalized;
        if(declaration.matches()) {
            type=switch(declaration.group(1)){case "班级"->"class";case "课程"->"course";default->"teacher";};
            target=declaration.group(2).trim();
        } else {
            if(normalized.contains(":") && !normalized.matches("20\\d{2}-20\\d{2}-[12]:.+"))return;
            var types=context.identityGuards().stream().map(guard->Objects.toString(guard.get("entity_type"))).distinct().toList();
            if(types.size()!=1)return;type=types.get(0);
        }
        String selectedType=type,code="";
        var semesterPrefix=java.util.regex.Pattern.compile("^(20\\d{2}-20\\d{2}-[12]):(.*)$").matcher(target);
        if(semesterPrefix.matches()){code=semesterPrefix.group(1);target=semesterPrefix.group(2).trim();}
        var matching=context.identityGuards().stream().filter(guard->selectedType.equals(guard.get("entity_type"))).toList();
        if(code.isEmpty()) {
            var codes=matching.stream().map(guard->Objects.toString(guard.get("semester_code"))).distinct().toList();
            if(codes.size()!=1)return;code=codes.get(0);
        }
        String selectedCode=code;
        if(!context.semesters.contains(code) || matching.stream().noneMatch(guard->selectedCode.equals(guard.get("semester_code"))) || target.isBlank() || target.length()>100)return;
        confirmRegisteredIdentity(context,type,code,target);
    }
    private void confirmRegisteredIdentity(AgentRuntimeContexts.Context context,String type,String code,String target) {
        if(!context.semesters.contains(code) || context.identityGuards().stream().noneMatch(guard->code.equals(guard.get("semester_code")) && type.equals(guard.get("entity_type"))))return;
        String canonical=null;
        if(type.equals("course")) {
            var semester=SemesterAccess.readable(semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在")));
            String selected=normalizeCourse(target);
            var exact=courses.findBySemesterIdAndIsActive(semester.getId(),1).stream().filter(course->normalizeCourse(course.getCourseName()).equals(selected)).toList();
            if(exact.stream().map(Course::getCourseName).distinct().count()==1)canonical=exact.get(0).getCourseName();
        } else {
            var resolution=entities.resolveWithinSemester(type,target,code);
            if(resolution!=null && "resolved".equals(resolution.getStatus()) && resolution.getCanonicalName()!=null) {
                String full=resolution.getCanonicalName();
                // A resolver alias/fuzzy result is not a user's explicit choice of a registration.
                boolean exact=type.equals("class")?EntityResolutionService.classSpelling(full).equals(EntityResolutionService.classSpelling(target))
                        :EntityResolutionService.normalizedName(full).equals(EntityResolutionService.normalizedName(target));
                if(exact)canonical=full;
            }
        }
        if(canonical!=null)context.confirmIdentity(code,type,canonical);
    }

    @Transactional(readOnly=true,timeout=8)
    public Map<String,Object> pageFocus(String page, JsonNode input, String question) {
        if (!page.equals(input.path("semester").asText()) || page.isBlank())
            throw new BusinessException(4002,"页面学期已变化，请重新选择班级");
        var semester=SemesterAccess.readable(semesters.findByCode(page).orElseThrow(()->new BusinessException(4004,"学期不存在")));
        String group=input.path("className").asText();
        var registered=courses.findBySemesterIdAndIsActive(semester.getId(),1);
        var members=registered.stream().filter(c->Arrays.stream(Objects.toString(c.getClassGroup(),"").split("[;；]"))
                .map(String::trim).anyMatch(group::equals)).toList();
        if (members.isEmpty() || group.isBlank()) throw new BusinessException(4002,"班级信息已变化，请重新选择");
        var focus=new LinkedHashMap<String,Object>();
        focus.put("semester_code",page); focus.put("class_name",group);
        if (!input.has("courseId")) return focus;
        if (!input.path("courseId").isIntegralNumber()) throw new BusinessException(4002,"请选择有效的教学任务");
        var course=members.stream().filter(c->c.getId().equals(input.path("courseId").longValue())).findFirst()
                .orElseThrow(()->new BusinessException(4002,"教学任务已变化，请重新选择"));
        // Explicitly referring to another registered course overrides the page suggestion.
        if (registered.stream().anyMatch(c -> !Objects.equals(c.getCourseName(),course.getCourseName())
                && c.getCourseName()!=null && !c.getCourseName().isBlank() && question.contains(c.getCourseName())
                && !course.getCourseName().contains(c.getCourseName()))) return focus;
        focus.put("course_id",course.getId()); focus.put("course_name",course.getCourseName());
        focus.put("task_type",Objects.toString(course.getTeachingClass(),"").isBlank()?"unknown":
                com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.isExperimental(course)?"experimental_practical":"theory");
        if (input.has("day")) {
            var placements=schedules.getScheduleBySemester(page).getPlacements();
            var match=placements==null?Optional.<PlacementDTO>empty():placements.stream().filter(p->
                    course.getId().equals(p.getCourseId()) && group.equals(p.getClassName()) &&
                    input.path("day").asText().equals(p.getDay()) && input.path("startUnit").asInt(-1)==p.getStartUnit() &&
                    input.path("span").asInt(-1)==p.getSpan()).findFirst();
            if (match.isEmpty()) throw new BusinessException(4002,"选中位置与已保存课表不同。请先保存工作台，或移除课节引用后查询。");
            focus.put("day",match.get().getDay()); focus.put("start",match.get().getStartUnit()); focus.put("span",match.get().getSpan());
        }
        return focus;
    }

    /** Native bounded metadata only; not timetable content or model authority. */
    @Transactional(readOnly=true,timeout=8)
    public Map<String,Object> contextGuide(Set<String> readable,String input) {
        var catalogs=new ArrayList<Map<String,Object>>();var hints=new LinkedHashSet<String>();
        for(String code:readable.stream().sorted().limit(6).toList()) {
            var semester=SemesterAccess.readable(semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在")));
            var sources=new ArrayList<Map<String,Object>>();sources.add(Map.of("source","saved","label","已保存课表"));
            var published=schedules.getLatestPlanSchedule(code);
            if(published!=null && published.getPlanId()!=null && "published".equals(published.getStatus()))sources.add(planDescription(published));
            if(drafts!=null && Integer.valueOf(1).equals(semester.getNeedsSchedule()))for(var draft:drafts.list(code))if(draft.id()!=null)
                sources.add(Map.of("source","draft","draft_slot",draft.slot(),"name",Objects.toString(draft.name(),""),"valid",draft.valid()));
            catalogs.add(Map.of("semester_code",code,"sources",sources));
            for(var course:courses.findBySemesterIdAndIsActive(semester.getId(),1))for(String name:Arrays.asList(course.getCourseName(),course.getTeacherName(),course.getClassGroup()))
                if(name!=null && !name.isBlank() && input.contains(name) && hints.size()<12)hints.add(name);
        }
        return Map.of("source_catalog",catalogs,"registered_literal_names",List.copyOf(hints),"metric_glossary",METRIC_GLOSSARY,"metadata_only",true);
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ, timeout = 8)
    public RuntimeToolResult execute(AgentRuntimeContexts.Context context, String tool, JsonNode arguments) {
        var result=executeRead(context,tool,arguments);
        if(!context.identityGuards().isEmpty()) {
            var facts=new LinkedHashMap<>(result.facts());facts.put("authority_reset",true);
            result=new RuntimeToolResult(result.status(),result.sourceRef()!=null && context.hasSource(result.sourceRef())?result.sourceRef():null,
                    result.evidenceRefs().stream().filter(context::hasEvidence).toList(),result.scope(),result.sourceVersion(),facts,
                    result.missingFields(),result.candidates(),result.truncated(),result.nextCursor(),result.error());
        }
        context.remember(tool,arguments,mapper.valueToTree(result));
        return result;
    }
    private RuntimeToolResult executeRead(AgentRuntimeContexts.Context context,String tool,JsonNode arguments) {
        context.countRead(tool);
        if(tool.equals("compare_timetables")) {
            if(arguments==null || !arguments.isObject() || !arguments.path("left").isObject() || !arguments.path("right").isObject())
                throw new BusinessException(4001,"比较需要两个明确课表范围");
            arguments.fieldNames().forEachRemaining(name->{if(!Set.of("left","right").contains(name))throw new BusinessException(4001,"未知比较参数");});
            var left=read(context,"analyze_timetable",arguments.path("left"));
            if(left.status().equals("stale"))return left;
            var right=read(context,"analyze_timetable",arguments.path("right"));
            if(right.status().equals("stale"))return right;
            var compared=AgentTimetableComparison.compare(left,right,digest(Arrays.asList(left.sourceVersion(),right.sourceVersion(),left.scope(),right.scope())));
            if(!Boolean.TRUE.equals(compared.facts().get("comparison_available")))return compared;
            String evidence=context.register(Map.of("kind","compare_timetables","source_refs",List.of(left.sourceRef(),right.sourceRef()),
                    "source_version",compared.sourceVersion(),"scope",compared.scope(),"facts_digest",digest(compared.facts())));
            var refs=new ArrayList<>(compared.evidenceRefs());refs.add(evidence);
            return new RuntimeToolResult(compared.status(),null,List.copyOf(refs),compared.scope(),compared.sourceVersion(),compared.facts(),
                    compared.missingFields(),compared.candidates(),false,null,compared.error());
        }
        return read(context,tool,arguments);
    }

    /** Final local source validation; not another model-authorized operation. Never called by HTTP directly. */
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=8)
    public RuntimeToolResult verifySnapshot(AgentRuntimeContexts.Context context,JsonNode arguments) {
        return read(context,"analyze_timetable",arguments);
    }

    /** Same short repeatable-read transaction; a comparison is one bounded logical operation. */
    private RuntimeToolResult read(AgentRuntimeContexts.Context context,String tool,JsonNode arguments) {
        if(Set.of("read_timetable","analyze_timetable").contains(tool))arguments=context.resumedArguments(arguments);
        if (arguments == null || !arguments.isObject()) throw new BusinessException(4001, "工具参数无效");
        Set<String> allowed = switch(tool) {
            case "resolve_entities" -> Set.of("semester_code", "entity_type", "name");
            case "list_timetable_sources" -> Set.of("semester_code");
            case "read_rules_and_exclusions" -> Set.of("semester_code","source_ref","cursor","limit");
            default -> TIMETABLE_KEYS;
        };
        arguments.fieldNames().forEachRemaining(name -> {if (!allowed.contains(name)) throw new BusinessException(4001, "未知工具参数");});
        String code = text(arguments, "semester_code", "");
        if (!context.semesters.contains(code)) throw new BusinessException(4030, "学期不在本轮可读范围");
        var semester = SemesterAccess.readable(semesters.findByCode(code).orElseThrow(() -> new BusinessException(4004, "学期不存在")));
        if(tool.equals("read_rules_and_exclusions")) {
            if(exclusions==null)return RuntimeToolResult.failure("unavailable","exclusion_reader_unavailable");
            var saved=schedules.getScheduleBySemester(code);
            if(saved.getRules()==null)return RuntimeToolResult.failure("unavailable","missing_rule_snapshot");
            var taskCourses=courses.findBySemesterIdAndIsActive(semester.getId(),1);
            var settings=exclusions.snapshot(taskCourses);
            context.linkDomains(code+":saved",code+":rules");
            String savedVersion=digest(Arrays.asList(saved.getPlacements()==null?List.of():saved.getPlacements(),metadata(taskCourses),saved.getRules(),Map.of()));
            if(context.source(code+":saved","rules_dependency",savedVersion,null)==null)
                return RuntimeToolResult.failure("stale","saved_timetable_changed");
            var excluded=settings.courses().stream().filter(item->item.excluded()).toList();
            String version=digest(Arrays.asList(saved.getRules(),settings.version()));
            Map<String,Object> scope=Map.of("semester_code",code,"source","saved_rules_and_current_exclusions");
            String source=context.source(code+":rules",digest(scope),version,nullableText(arguments,"source_ref"));
            if(source==null)return RuntimeToolResult.failure("stale","rules_or_exclusions_changed");
            int cursor=number(arguments,"cursor",0,0,100000),limit=number(arguments,"limit",100,1,100);
            int from=Math.min(cursor,excluded.size()),to=Math.min(from+limit,excluded.size());
            boolean truncated=to<excluded.size();
            Map<String,Object> facts=new LinkedHashMap<>();facts.put("saved_rules",saved.getRules());
            facts.put("exclusions_source","current_task_settings");facts.put("exclusions_version",settings.version());
            facts.put("total_excluded",excluded.size());facts.put("excluded_courses",excluded.subList(from,to));facts.put("cursor",from);
            facts.put("automatic_excluded_count",excluded.stream().filter(item->item.automatic()).count());
            facts.put("manual_only_excluded_count",excluded.stream().filter(item->!item.automatic()).count());
            facts.put("exclusion_counts_scope","本学期全部当前有效教学任务，未受名单分页限制；手动数仅指非自动的排除项");
            facts.put("rule_scope",Map.of("allowCourseOverlap","保存课表快照中的班级重合开关，不表示允许教师冲突",
                    "allowCrossPeriod","保存课表快照中的跨上午/下午/晚上连课开关，不表示学校实际休息规定",
                    "automatic_exclusion","由现有每周排课范围规则计算","manual_exclusion","当前教学任务中的手动排除设置"));
            facts.put("limitations",List.of("仅系统保存的节次及重合/跨段规则与当前任务排除名单，不是学校政策文件", "不包含完整求解器软约束优先级或所有硬约束，不能据此宣布调整可行"));
            String evidence=context.register(Map.of("kind",tool,"source_ref",source,"source_version",version,"scope",scope,"truncated",truncated));
            return new RuntimeToolResult("ok",source,List.of(evidence),scope,version,facts,List.of(),List.of(),truncated,truncated?to:null,null);
        }
        if(tool.equals("list_timetable_sources")) {
            List<Map<String,Object>> available=new ArrayList<>();
            available.add(Map.of("source","saved","label","已保存课表"));
            var published=schedules.getLatestPlanSchedule(code);
            if(published!=null && published.getPlanId()!=null && "published".equals(published.getStatus()))available.add(planDescription(published));
            if(drafts!=null && Integer.valueOf(1).equals(semester.getNeedsSchedule())) {
                for(var draft:drafts.list(code)) {
                    String domain=code+":draft:"+draft.slot();context.linkDomains(domain,code+":draft_catalog");
                    if(!context.observeObject(domain,digest(Arrays.asList(draft.id(),draft.version(),draft.name(),draft.valid()))))
                        return RuntimeToolResult.failure("stale","draft_catalog_changed");
                    if(draft.id()==null)continue;
                    Map<String,Object> item=new LinkedHashMap<>();item.put("source","draft");item.put("draft_slot",draft.slot());
                    item.put("draft_id",draft.id());item.put("name",draft.name());item.put("version",draft.version());
                    item.put("valid",draft.valid());item.put("invalid_reason",draft.invalidReason());available.add(item);
                }
            }
            String version=digest(available);
            String catalogSource=context.source(code+":draft_catalog","source_catalog",version,null);
            if(catalogSource==null)return RuntimeToolResult.failure("stale","draft_catalog_changed");
            String evidence=context.register(Map.of("kind",tool,"scope",Map.of("semester_code",code),"source_ref",catalogSource,"source_version",version));
            return new RuntimeToolResult("ok",null,List.of(evidence),Map.of("semester_code",code),version,
                    Map.of("sources",available,"unsaved_workbench_available",false),List.of(),List.of(),false,null,null);
        }
        if (tool.equals("resolve_entities")) {
            String type = text(arguments, "entity_type", "");
            if(type.equals("course"))return resolveCourse(context,code,semester.getId(),text(arguments,"name",""));
            if (!Set.of("class", "teacher").contains(type)) throw new BusinessException(4001, "实体类型无效");
            EntityResolutionVO resolution = entities.resolveWithinSemester(type, text(arguments, "name", ""), code);
            Map<String,Object> fact = mapper.convertValue(resolution, new com.fasterxml.jackson.core.type.TypeReference<>() {});
            String version = digest(fact);
            String evidence = context.register(Map.of("kind", "entity_resolution", "semester_code", code, "source_version", version));
            if(!"resolved".equals(resolution.getStatus()))context.unresolvedIdentity(code,type,resolution.getQuery(),resolution.getCandidates().stream().map(EntityCandidateVO::getName).toList());
            String status = "ambiguous".equals(resolution.getStatus()) ? "ambiguous" : "resolved".equals(resolution.getStatus()) ? "ok" : "empty";
            return new RuntimeToolResult(status, null, List.of(evidence), Map.of("semester_code", code), version,
                    Map.of("resolution", fact), List.of(), candidates(resolution), false, null, null);
        }
        String sourceKind=text(arguments,"source","saved");
        if(!Set.of("saved","draft","latest_plan").contains(sourceKind))throw new BusinessException(4001,"课表来源无效");
        int draftSlot=number(arguments,"draft_slot",0,0,3);
        if(sourceKind.equals("draft") && draftSlot==0 || !sourceKind.equals("draft") && draftSlot!=0)
            throw new BusinessException(4001,"方案来源须明确指定1至3的位置，已保存来源不能指定方案位置");
        if(!context.sourceAllowed(code,sourceKind,draftSlot))return new RuntimeToolResult("unavailable",null,List.of(),Map.of("semester_code",code),null,
                Map.of("reason","requested_source_mismatch","allowed_sources",context.requestedSources().getOrDefault(code,Set.of())),List.of(),List.of(),false,null,
                Map.of("code","requested_source_mismatch","hint","仅可读取allowed_sources明确列出的用户来源；draft:N使用source=draft,draft_slot=N，saved:0使用已保存课表；目标不存在须说明缺失，不能换来源。"));
        String className = text(arguments, "class_name", "");
        String teacher = text(arguments, "teacher_name", "");
        int day = number(arguments, "day", 0, 0, 7);
        int cursor = number(arguments, "cursor", 0, 0, 100000);
        // Bound both row payloads and reference-enumerated model schemas. Complete
        // native metrics still cover the full selected snapshot; rows paginate.
        int limit = Math.min(12,number(arguments, "limit", 12, 1, 100));
        for (var filter : List.of(Map.entry("class", className), Map.entry("teacher", teacher))) {
            if (filter.getValue().isEmpty()) continue;
            var resolved = entities.resolveWithinSemester(filter.getKey(), filter.getValue(), code);
            if (!"resolved".equals(resolved.getStatus())) {
                context.unresolvedIdentity(code,filter.getKey(),filter.getValue(),resolved.getCandidates().stream().map(EntityCandidateVO::getName).toList());
                String status = "ambiguous".equals(resolved.getStatus()) ? "ambiguous" : "empty";
                String evidence = context.register(Map.of("kind", "entity_resolution", "semester_code", code, "query", filter.getValue(), "entity_type", filter.getKey(), "source_version", digest(resolved)));
                return new RuntimeToolResult(status, null, List.of(evidence), Map.of("semester_code", code), null,
                        Map.of("reason", "entity_not_resolved", "entity_type", filter.getKey(),"resolution",mapper.valueToTree(resolved)), List.of(), candidates(resolved), false, null, null);
            }
            if (filter.getKey().equals("class")) className = resolved.getCanonicalName(); else teacher = resolved.getCanonicalName();
        }
        if(context.identityBlocked(code))return new RuntimeToolResult("ambiguous",null,List.of(),Map.of("semester_code",code,"source",sourceKind,"draft_slot",draftSlot),null,
                Map.of("reason","identity_confirmation_required"),List.of(),List.of(),false,null,Map.of("code","identity_confirmation_required"));
        var courseMap = courses.findBySemesterIdAndIsActive(semester.getId(), 1).stream().collect(Collectors.toMap(Course::getId, item -> item));
        String courseName=text(arguments,"course_name","");
        Long courseId=null;
        if(arguments.hasNonNull("course_id")) {
            var id=arguments.path("course_id");
            if(!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue()<1 || id.longValue()>9007199254740991L)throw new BusinessException(4001,"课程编号无效");
            courseId=id.longValue();
        }
        String normalizedCourse=normalizeCourse(courseName);
        if(courseId!=null && !courseMap.containsKey(courseId) || !courseName.isEmpty() && courseMap.values().stream().noneMatch(item->normalizeCourse(item.getCourseName()).equals(normalizedCourse))) {
            context.unresolvedIdentity(code,"course",courseName,List.of());
            String evidence=context.register(Map.of("kind","entity_resolution","semester_code",code,"entity_type","course","source_version",digest(Arrays.asList(courseName,courseId))));
            return new RuntimeToolResult("empty",null,List.of(evidence),Map.of("semester_code",code),null,Map.of("reason","course_not_found"),List.of(),List.of(),false,null,null);
        }
        Long selectedCourse=courseId;
        String domain=code+":"+sourceKind+(sourceKind.equals("draft")?":"+draftSlot:"");
        com.icss.backend.modules.system.dto.ScheduleRules snapshotRules;
        List<PlacementDTO> all;
        Map<String,Object> sourceDetails=new LinkedHashMap<>();
        if(sourceKind.equals("draft")) {
            if(drafts==null)return RuntimeToolResult.failure("unavailable","draft_reader_unavailable");
            if(!Integer.valueOf(1).equals(semester.getNeedsSchedule()))return RuntimeToolResult.failure("unavailable","historical_semester_has_no_drafts");
            try {
                var draft=drafts.detail(code,draftSlot);
                context.linkDomains(domain,code+":draft_catalog");
                if(!context.observeObject(domain,digest(Arrays.asList(draft.id(),draft.version(),draft.name(),draft.valid()))))
                    return RuntimeToolResult.failure("stale","draft_identity_changed");
                if(!draft.valid()) {context.invalidateDomain(domain);return RuntimeToolResult.failure("stale","draft_invalid");}
                all=draft.placements()==null?List.of():draft.placements();snapshotRules=draft.rules();
                sourceDetails.put("draft_slot",draft.slot());sourceDetails.put("draft_id",draft.id());
                sourceDetails.put("draft_name",draft.name());sourceDetails.put("draft_version",draft.version());
                sourceDetails.put("participating_course_ids",draft.participatingCourseIds());
            }catch(BusinessException error) {
                if(error.getCode()==4002 || error.getCode()==4004) {
                    boolean previouslyRead=context.invalidateDomain(domain);
                    return RuntimeToolResult.failure(error.getCode()==4004 && !previouslyRead?"empty":"stale",error.getCode()==4004?"draft_not_found":"draft_invalid");
                }
                throw error;
            }
        } else if(sourceKind.equals("latest_plan")) {
            context.linkDomains(domain,code+":draft_catalog");
            var plan=schedules.getLatestPlanSchedule(code);
            if(plan==null || plan.getPlanId()==null || !"published".equals(plan.getStatus())){context.invalidateDomain(domain);return RuntimeToolResult.failure("unavailable","published_plan_not_found");}
            snapshotRules=plan.getRules();
            sourceDetails.put("plan_id",plan.getPlanId());sourceDetails.put("plan_version",plan.getVersionNo());sourceDetails.put("plan_name",Objects.toString(plan.getPlanName(),""));sourceDetails.put("plan_status",plan.getStatus());
            all=(plan.getPlacements()==null?List.<com.icss.backend.modules.schedule.dto.PlanPlacementDTO>of():plan.getPlacements()).stream().map(item->{
                var row=new PlacementDTO();row.setId(item.getId());row.setCourseId(item.getCourseId());row.setClassName(item.getClassName());
                row.setDay(item.getDay());row.setStartUnit(item.getStartUnit());row.setSpan(item.getSpan());return row;
            }).toList();
        } else {
            var saved=schedules.getScheduleBySemester(code);
            all=saved.getPlacements()==null?List.of():saved.getPlacements();snapshotRules=saved.getRules();
        }
        if(snapshotRules==null)return RuntimeToolResult.failure("unavailable","missing_rule_snapshot");
        // Include actual task metadata and rules, not just a plan version or page of rows.
        var metadata = metadata(new ArrayList<>(courseMap.values()));
        String version = digest(Arrays.asList(all, metadata, snapshotRules,sourceDetails));
        String finalClass = className, finalTeacher = teacher;
        var selected = all.stream()
                .filter(row -> selectedCourse==null || selectedCourse.equals(row.getCourseId()))
                .filter(row -> courseName.isEmpty() || courseMap.containsKey(row.getCourseId()) && normalizeCourse(courseMap.get(row.getCourseId()).getCourseName()).equals(normalizedCourse))
                .filter(row -> finalClass.isEmpty() || finalClass.equals(row.getClassName()))
                .filter(row -> finalTeacher.isEmpty() || courseMap.containsKey(row.getCourseId()) && finalTeacher.equals(courseMap.get(row.getCourseId()).getTeacherName()))
                .filter(row -> day == 0 || dayName(day).equals(row.getDay())).toList();
        Map<String,Object> scope = new LinkedHashMap<>(Map.of("semester_code", code, "source", sourceKind, "class_name", className, "teacher_name", teacher, "day", day));
        if(!courseName.isEmpty())scope.put("course_name",courseName);
        if(courseId!=null)scope.put("course_id",courseId);
        if(sourceKind.equals("draft"))scope.put("draft_slot",draftSlot);
        String source = context.source(domain, digest(scope), version, nullableText(arguments, "source_ref"));
        if(sourceKind.equals("draft"))scope.putAll(sourceDetails.entrySet().stream().filter(item->!item.getKey().equals("participating_course_ids")).collect(Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue)));
        if(sourceKind.equals("latest_plan"))scope.putAll(sourceDetails);
        if (source == null) return RuntimeToolResult.failure("stale", "source_changed");
        Map<String,Object> facts = new LinkedHashMap<>();
        facts.put("source_description",sourceKind.equals("latest_plan")?"服务器最新已发布求解方案，尚未保存到保存课表也可读取；不是工作台未保存拖拽":sourceKind.equals("draft")?"服务器已保存的方案草稿，可读取；工作台未保存拖拽不可见":"服务器已保存课表；工作台未保存拖拽不可见");
        facts.put("total_matching", selected.size()); facts.put("rules", snapshotRules);
        facts.put("clock_times_available",false);
        facts.put("course_overview",selected.stream().limit(12).map(row->placement(row,courseMap.get(row.getCourseId()),snapshotRules)).toList());
        facts.put("overview_truncated",selected.size()>12);
        facts.put("metric_glossary",METRIC_GLOSSARY);
        var counts=snapshotRules.periodCounts();
        facts.put("period_part_boundaries",Map.of("上午","1-"+counts.morning(),"下午",(counts.morning()+1)+"-"+(counts.morning()+counts.afternoon()),"晚上",(counts.morning()+counts.afternoon()+1)+"-"+snapshotRules.totalPeriods()));
        facts.put("metric_definitions",Map.of("itemCount","班级课块条目数，不是课时数","fridayAfternoonCount","周五在下午时段开始的课块条目数，不是课时数",
                "gapCount","同一上午/下午/晚上时段内首尾已占节次之间的空节数，不包含整天空闲或午休",
                "teacherOverlapCount","仅在所选记录中检查同一教师的时间重叠，未覆盖该教师其他班级的课",
                "dailyLoads","按星期统计班级课块/课时，不能把全周itemCount说成某天数量",
                "partLoads","classBlockCount是实际覆盖该时段的班级课块条目数，跨时段课块在各覆盖时段分别计数，各时段数不可相加当全天；classPeriodCount是该时段实际课时；跨时段课块不能按起始时段合并。occupiedPeriods为所选记录占用节次并集，longestConsecutivePeriodCount是该并集的最长连续节数；不代表教师其他班或全局可行性。未出现时段表示所选记录0节，不表示没有可用备选"));
        facts.put("limitations", List.of("仅服务器保存的课表或方案草稿，未读取工作台未保存内容", "指标为所选范围的描述性分析，不替代完整硬约束校验",
                "未提供实际上课钟点和休息安排；跨规则时段不证明占用了休息时间"));
        boolean truncated = false; Integer nextCursor = null;
        if (tool.equals("read_timetable")) {
            int from = Math.min(cursor, selected.size()), to = Math.min(from + limit, selected.size());
            facts.put("placements", selected.subList(from, to).stream().map(row -> {
                var value=placement(row, courseMap.get(row.getCourseId()), snapshotRules);
                boolean validPeriods=row.getStartUnit()!=null && row.getStartUnit()>0 && row.getSpan()!=null && row.getSpan()>0
                        && (long)row.getStartUnit()+row.getSpan()-1<=snapshotRules.totalPeriods();
                String rowRef=validPeriods && courseMap.containsKey(row.getCourseId())?context.registerRow(source,scope,row,snapshotRules):null;
                if(rowRef!=null)value.put("row_ref",rowRef);
                return value;
            }).toList());
            facts.put("cursor", from);facts.put("page_limit",limit);truncated = to < selected.size(); nextCursor = truncated ? to : null;
        }
        // The complete filtered snapshot is already available here. Its native
        // statistics do not depend on which presentation tool the model chose.
        if(analyses!=null) {
            var snapshot=analyses.analyzeSnapshot(selected, courseMap, snapshotRules, teacher, className);
            if(snapshot!=null) {
            com.fasterxml.jackson.databind.node.ObjectNode metrics=mapper.valueToTree(snapshot.metrics());
            // Source identity comes from the actual saved/draft scope above. The
            // generic VO defaults to status=saved even for snapshots of drafts.
            metrics.remove(List.of("issues","planId","planName","versionNo","status"));
            metrics.set("dailyLoads",mapper.valueToTree(snapshot.dailyLoads().stream().filter(load -> day==0 || load.day()==day).toList()));
            // A one-day query cannot establish whole-week free days or teaching days.
            if(day==0)metrics.set("distribution",mapper.valueToTree(snapshot.distribution()));
            facts.put("distribution_scope",day==0?"selected_full_week":"selected_day_only");
            facts.put("distribution_definition","teachingDayCount是所选记录的上课天数，不是实际往返次数；freeWeekdays只含周一至周五，freeDays含周末；连续空闲只在本周内计算，不跨周，也不表示教师其他课程空闲");
            facts.put("daily_consecutive_definition","dailyLoads.occupiedPeriods和longestConsecutivePeriodCount覆盖整天所选记录；partLoads的同名字段只覆盖该规则时段，不能当成整日最长连续节次。跨时段连续节次不代表实际作息钟点上连续或没有休息");
            facts.put("analysis", metrics);
            }
        }
        facts.put("read_coverage", Map.of("statistics_complete", facts.containsKey("analysis"),
                "rows_paginated", tool.equals("read_timetable"), "total_matching", selected.size(),
                "returned_rows", tool.equals("read_timetable") ? ((List<?>) facts.get("placements")).size() : 0));
        String evidence = context.register(Map.of("kind", tool, "source_ref", source, "source_version", version,
                "scope", scope, "total_matching", selected.size(), "truncated", truncated, "facts_digest", digest(facts)));
        return new RuntimeToolResult(selected.isEmpty() ? "empty" : "ok", source, List.of(evidence), scope, version,
                facts, List.of(), List.of(), truncated, nextCursor, null);
    }

    private String normalizeCourse(String text) {
        return java.text.Normalizer.normalize(text==null?"":text,java.text.Normalizer.Form.NFKC).replaceAll("\\s+","").toLowerCase(Locale.ROOT);
    }
    private Map<String,Object> planDescription(com.icss.backend.modules.schedule.dto.PlanScheduleVO plan) {
        var item=new LinkedHashMap<String,Object>();item.put("source","latest_plan");item.put("label","最新已发布求解方案");
        item.put("plan_id",plan.getPlanId());item.put("plan_version",plan.getVersionNo());item.put("plan_name",plan.getPlanName());item.put("rules",plan.getRules());return item;
    }
    private RuntimeToolResult resolveCourse(AgentRuntimeContexts.Context context,String code,long semester,String query) {
        if(query.isBlank())throw new BusinessException(4001,"请提供课程名称");
        var all=courses.findBySemesterIdAndIsActive(semester,1).stream().sorted(Comparator.comparing(Course::getId)).toList();
        String normalized=normalizeCourse(query);
        var exact=all.stream().filter(item->normalizeCourse(item.getCourseName()).equals(normalized)).toList();
        var matches=exact.isEmpty()?all.stream().filter(item->normalizeCourse(item.getCourseName()).contains(normalized)).toList():exact;
        String status=!exact.isEmpty() && exact.stream().map(Course::getCourseName).distinct().count()==1?"ok":matches.isEmpty()?"empty":"ambiguous";
        List<Map<String,Object>> candidates=matches.stream().limit(20).map(item->{
            Map<String,Object> value=new LinkedHashMap<>();value.put("course_id",item.getId());value.put("course_name",item.getCourseName());
            value.put("teacher_name",item.getTeacherName());value.put("class_names",item.getClassGroup());return value;
        }).toList();
        Map<String,Object> resolution=new LinkedHashMap<>();resolution.put("type","course");resolution.put("query",query);
        resolution.put("status",status.equals("ok")?"resolved":status.equals("empty")?"not_found":"ambiguous");
        resolution.put("matches",matches.size());resolution.put("candidates",candidates);
        if(status.equals("ok")){resolution.put("canonical_name",exact.get(0).getCourseName());if(exact.size()==1)resolution.put("course_id",exact.get(0).getId());else resolution.put("requires_task_selection",true);}
        if(!status.equals("ok"))context.unresolvedIdentity(code,"course",query,matches.stream().map(Course::getCourseName).toList());
        String version=digest(matches.stream().map(item->Arrays.asList(item.getId(),item.getCourseName(),item.getTeacherName(),item.getClassGroup())).toList());
        String evidence=context.register(Map.of("kind","entity_resolution","semester_code",code,"entity_type","course","source_version",version));
        return new RuntimeToolResult(status,null,List.of(evidence),Map.of("semester_code",code),version,Map.of("resolution",resolution),List.of(),candidates,matches.size()>20,null,null);
    }
    private List<List<Object>> metadata(List<Course> values) {
        return values.stream().sorted(Comparator.comparing(Course::getId)).map(course->Arrays.<Object>asList(
                course.getId(),course.getCourseName(),course.getTeacherName(),course.getClassGroup(),course.getCampus(),
                course.getDefaultLessonCount(),course.getWeeksText(),course.getTeachingClass())).toList();
    }
    private Map<String,Object> placement(PlacementDTO row, Course course, com.icss.backend.modules.system.dto.ScheduleRules rules) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("placement_id", row.getId()); result.put("course_id", row.getCourseId());
        result.put("class_name", row.getClassName()); result.put("day", row.getDay());
        result.put("start_period", row.getStartUnit()); result.put("period_count", row.getSpan());
        if(row.getStartUnit()!=null && row.getSpan()!=null) {
            result.put("period_parts",java.util.stream.IntStream.range(row.getStartUnit(),row.getStartUnit()+row.getSpan()).mapToObj(period -> partLabel(rules,period)).toList());
            int start=row.getStartUnit(),end=start+row.getSpan()-1;
            result.put("time_label",row.getDay()+" 第"+start+"节（"+partLabel(rules,start)+"）"+(start==end?"":"至第"+end+"节（"+partLabel(rules,end)+"）"));
        }
        result.put("course_name", course == null ? null : course.getCourseName());
        result.put("teacher_name", course == null ? null : course.getTeacherName());
        result.put("joint_classes",course==null?List.of():Arrays.stream(Objects.toString(course.getClassGroup(),"").split(";")).map(String::trim).filter(name->!name.isBlank()).distinct().toList());
        String teachingClass=course==null?"":Objects.toString(course.getTeachingClass(),"").trim();
        result.put("teaching_class",teachingClass);
        result.put("task_type",teachingClass.isEmpty()?"unknown":com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.isExperimental(course)?"experimental_practical":"theory");
        result.put("task_type_label",teachingClass.isEmpty()?"类型未登记":com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.isExperimental(course)?"实验/实践":"理论");
        result.put("campus", course == null ? null : course.getCampus()); return result;
    }
    private String partLabel(com.icss.backend.modules.system.dto.ScheduleRules rules,int period) {
        return switch(rules.partOf(period)){case 0->"上午";case 1->"下午";case 2->"晚上";default->"规则范围外";};
    }
    private List<Map<String,Object>> candidates(EntityResolutionVO resolution) {
        return resolution.getCandidates().stream().limit(20).map(item -> mapper.convertValue(item,
                new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {})).toList();
    }
    private String nullableText(JsonNode node, String key) { return node.path(key).isMissingNode() || node.path(key).isNull() ? null : text(node,key,""); }
    private String text(JsonNode node, String key, String fallback) {
        var value = node.path(key);
        if (value.isMissingNode()) return fallback;
        if (!value.isTextual() || value.asText().length() > 100) throw new BusinessException(4001,"工具文本参数无效");
        return value.asText().trim();
    }
    private int number(JsonNode node, String key, int fallback, int min, int max) {
        var value = node.path(key); if (value.isMissingNode()) return fallback;
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < min || value.intValue() > max) throw new BusinessException(4001,"工具数值参数无效");
        return value.intValue();
    }
    private String dayName(int day) {return new String[]{"", "周一", "周二", "周三", "周四", "周五", "周六", "周日"}[day];}
    private String digest(Object value) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8)));}
        catch (Exception error) {throw new BusinessException(5000,"来源摘要计算失败");}
    }
}
