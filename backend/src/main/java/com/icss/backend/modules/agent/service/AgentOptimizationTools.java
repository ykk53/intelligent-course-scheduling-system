package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.optimization.*;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.util.TimetableIdentity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

/** Native optimization tools: reads or preparation metadata only; never confirms a formal write. */
@Service
public class AgentOptimizationTools {
    public static final Set<String> TOOLS=Set.of("read_optimization_scope","prepare_schedule_optimization","read_schedule_optimization","revise_schedule_optimization","select_schedule_optimization","cancel_schedule_optimization","prepare_schedule_optimization_undo");
    public static final Set<String> METADATA_TOOLS=Set.of("prepare_schedule_optimization","revise_schedule_optimization","select_schedule_optimization","cancel_schedule_optimization","prepare_schedule_optimization_undo");
    private static final Pattern POOL_INSERTION = Pattern.compile(
            "^(?:请|帮我|麻烦|先|只|仅)*把[^。！？?；;]*?(?:待排|未排)(?:的)?(?:教学任务|课程|课|任务)(?:都|全部|一起)?(?:补进|补入|排进|排入|安排进)课表");
    private static final Pattern TASK_COUNT = Pattern.compile(
            "([0-9]{1,9}|[一二两三四五六七八九十]{1,3})(?:门|项|个)(?=(?:待排|未排|课)|[,.。!！?？;；]|$)");
    private final ScheduleOptimizationService service;
    private final OptimizationInputService inputs;
    private final SemesterRepository semesters;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;
    private final RequirementContextService hashes;
    public AgentOptimizationTools(ScheduleOptimizationService service,OptimizationInputService inputs,SemesterRepository semesters,TransactionTemplate tx,ObjectMapper mapper,RequirementContextService hashes){this.service=service;this.inputs=inputs;this.semesters=semesters;this.tx=tx;this.mapper=mapper;this.hashes=hashes;}
    public RuntimeToolResult execute(AgentRuntimeContexts.Context context,String tool,JsonNode args) {
        if(!service.enabled())throw new BusinessException(4105,"优化功能尚未启用");
        Set<String> allowed=new HashSet<>(Set.of("semester_code"));
        switch(tool) {
            case "read_optimization_scope"->allowed.addAll(Set.of("class_name","mode"));
            case "prepare_schedule_optimization","revise_schedule_optimization"->{allowed.addAll(Set.of("class_name","mode","requested_course_ids","locked_course_ids","allow_cross_class","max_moves","requirements_text"));if(tool.equals("revise_schedule_optimization"))allowed.addAll(Set.of("preparation_id","revision"));}
            case "select_schedule_optimization"->allowed.addAll(Set.of("preparation_id","revision","candidate_id","candidate_hash"));
            case "read_schedule_optimization"->allowed.add("preparation_id");
            default->allowed.addAll(Set.of("preparation_id","revision"));
        }
        if(args==null || !args.isObject())throw new BusinessException(4001,"优化工具参数无效");
        args.fields().forEachRemaining(e->{String k=e.getKey();var v=e.getValue();if(!allowed.contains(k) || k.endsWith("_ids") && !v.isArray() || Set.of("revision","max_moves").contains(k) && !v.isIntegralNumber() || k.equals("allow_cross_class") && !v.isBoolean() || !k.endsWith("_ids") && !Set.of("revision","max_moves","allow_cross_class").contains(k) && !v.isTextual())throw new BusinessException(4001,"优化工具包含未知字段或错误类型");});
        context.countRead(tool);String code=args.path("semester_code").asText();
        if(!context.semesters.contains(code) || !code.equals(context.writeSemester) || context.identityBlocked(code))throw new BusinessException(4030,"优化必须使用当前页面学期及已核实实体");
        String session=context.snapshot.session();View view=null;Map<String,Object> facts=new LinkedHashMap<>();
        if(tool.equals("read_optimization_scope")) {
            String name=args.path("class_name").asText();
            Mode mode=readMode(args);
            if (!context.pickedPoolIds.isEmpty() && (mode!=Mode.INSERT || !name.equals(context.pickedPoolClass))) throw AgentChatChoices.stale();
            if(mode==Mode.BALANCE && isPoolInsertionRequest(TimetableIdentity.textKey(context.userInput())))throw new BusinessException(4002,"待排补入须使用INSERT模式");
            // Capture the working timetable before an INSERT has selected any pending course IDs.
            var request=new Prepare(session,UUID.randomUUID().toString(),code,Mode.BALANCE,name,Set.of(),Set.of(),true,12,60000L,"",context.optimizationWorkbench);
            var snapshot=tx.execute(status->inputs.capture(semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在")),request));
            var scheduled=OptimizationTimetable.positions(snapshot.baselines().workbench()).keySet();var tasks=snapshot.catalog().stream().filter(f->f.classes().containsKey(name)).toList();
            var visibleTasks=mode==Mode.BALANCE?tasks.stream().filter(f->scheduled.contains(f.courseId())).toList():tasks;
            var scope=new AgentRuntimeContexts.Context.OptimizationScope(mode,visibleTasks.stream().map(TaskFact::courseId).collect(Collectors.toUnmodifiableSet()));
            context.optimizationScopes.compute(name,(key,previous)->{
                if(previous!=null && previous.mode()!=mode)throw new BusinessException(4002,"本轮该班级已核验另一种优化模式");
                return scope;
            });
            facts.put("tasks",visibleTasks.stream().map(f->{Map<String,Object> row=new LinkedHashMap<>();row.put("course_id",f.courseId());row.put("course_name",f.name());row.put("teaching_class",Objects.toString(f.teachingClass(),""));row.put("teacher_name",f.teacherName());row.put("joint_classes",f.classes().keySet());row.put("period_count",f.defaultSpan());row.put("bound",f.bound());row.put("scheduled",scheduled.contains(f.courseId()));return row;}).toList());
            facts.put("source",snapshot.baselines().hasWorkbench()?"当前完整工作台":"已保存课表");
            facts.put("class_name",name);
            facts.put("mode",mode.name());
            if(mode==Mode.BALANCE) {
                facts.put("optimization_next",visibleTasks.isEmpty()?"empty":"prepare");
                facts.put("message",visibleTasks.isEmpty()?"该班当前没有已排课程可以均衡。":name+"的已排课程范围已核对，可以提交均衡计算。");
            } else {
                var pending=tasks.stream().filter(task->!scheduled.contains(task.courseId())).toList();
                var insertion=poolInsertion(context,name,pending);
                facts.put("pending_task_count",pending.size());
                facts.put("max_requested_tasks",MAX_REQUESTED_TASKS);
                if(insertion!=null) {
                    facts.put("insertion_next",insertion.next());
                    facts.put("insertion_limit",insertion.limit());
                    if (Set.of("choose_tasks","over_limit").contains(insertion.next()))
                        facts.put("pool_choices",poolChoices(snapshot,pending));
                }
                facts.put("message",insertion==null || insertion.message().isEmpty()
                        ? "当前班级有"+pending.size()+"项待排教学任务，单次最多选择"+MAX_REQUESTED_TASKS
                                +"项。理论与实验请按完整教学班区分，绑定任务须整组选择。"
                        : insertion.message());
            }
        } else if(tool.equals("prepare_schedule_optimization") || tool.equals("revise_schedule_optimization")) {
            String name=args.path("class_name").asText();var ids=ids(args,"requested_course_ids");var locks=ids(args,"locked_course_ids");
            Mode mode=readMode(args);
            var observedScope=context.optimizationScopes.get(name);
            if(observedScope==null || observedScope.mode()!=mode)throw new BusinessException(4002,"请先按本轮优化模式读取目标班级范围");
            var observed=observedScope.courseIds();
            if(!observed.containsAll(ids) || !context.optimizationScopes.values().stream().filter(scope->scope.mode()==mode).flatMap(scope->scope.courseIds().stream()).collect(Collectors.toSet()).containsAll(locks))throw new BusinessException(4002,"请使用本轮真实教学任务编号");
            if(mode==Mode.BALANCE && observed.isEmpty())throw new BusinessException(4002,"该班当前没有已排课程可以均衡");
            var nativeScope=tx.execute(status->inputs.capture(semesters.findByCode(code).orElseThrow(),new Prepare(session,UUID.randomUUID().toString(),code,Mode.BALANCE,name,Set.of(),Set.of(),true,12,60000L,"",context.optimizationWorkbench)));
            var scheduled=OptimizationTimetable.positions(nativeScope.baselines().workbench()).keySet();
            var pending=nativeScope.catalog().stream().filter(f->f.classes().containsKey(name) && !scheduled.contains(f.courseId())).toList();
            var insertion=mode==Mode.INSERT?poolInsertion(context,name,pending):null;
            if (!context.pickedPoolIds.isEmpty() && (mode!=Mode.INSERT || !name.equals(context.pickedPoolClass)
                    || !context.pickedPoolIds.equals(ids) || !pending.stream().map(TaskFact::courseId).collect(Collectors.toSet()).containsAll(ids)))
                throw AgentChatChoices.stale();
            boolean allPending=false;
            if(insertion!=null) {
                if(insertion.next().equals("named")) {
                    if(ids.size()>insertion.limit())throw new BusinessException(4002,"本次选择超出用户指定的补入数量");
                    if(!insertion.namedIds().containsAll(ids))throw new BusinessException(4002,"请只选择用户明确指定的待排课程");
                    var namedKeys=pending.stream().filter(task->insertion.namedIds().contains(task.courseId()))
                            .map(task->TimetableIdentity.courseKey(task.name())).collect(Collectors.toSet());
                    var chosenKeys=pending.stream().filter(task->ids.contains(task.courseId()))
                            .map(task->TimetableIdentity.courseKey(task.name())).collect(Collectors.toSet());
                    if(!namedKeys.equals(chosenKeys))throw new BusinessException(4002,"请核对所有明确指定的待排课程");
                } else {
                    if(!insertion.next().equals("prepare"))throw new BusinessException(4002,insertion.message());
                    allPending=ids.equals(pending.stream().map(TaskFact::courseId).collect(Collectors.toSet()));
                    if(!allPending)throw new BusinessException(4002,"本轮要求补入该班待排任务，请使用范围内完整的待排任务集合");
                }
            }
            Map<String,List<TaskFact>> sameName=pending.stream().filter(f->observed.contains(f.courseId())).collect(Collectors.groupingBy(f->TimetableIdentity.courseKey(f.name())));
            for(var group:sameName.values())if(group.stream().map(f->f.teachingClass()!=null && f.teachingClass().endsWith("A")?"lab":"theory").distinct().count()>1 && group.stream().anyMatch(f->ids.contains(f.courseId()))) {
                boolean all=group.stream().allMatch(f->ids.contains(f.courseId()));String user=context.userInput();
                boolean boundSelection=context.rememberedTaskSelection().get("scope") instanceof Map<?,?> selectedScope && name.equals(selectedScope.get("class_name")) && code.equals(selectedScope.get("semester_code")) && group.stream().allMatch(f->com.icss.backend.modules.schedule.util.TimetableIdentity.courseKey(f.name()).equals(com.icss.backend.modules.schedule.util.TimetableIdentity.courseKey(Objects.toString(selectedScope.get("course_name"),""))));
                boolean explicit=!context.pickedPoolIds.isEmpty() || (all?allPending || user.matches("(?s).*(全部|所有|一起|理论.*实验|实验.*理论).*"):user.matches("(?s).*(理论|实验|实践).*") || boundSelection);
                if(!explicit)throw new BusinessException(4002,"同一课程有理论与实验教学任务，请先明确理论、实验或一起补入，不能默认选择其中一项");
            }
            var request=new Prepare(session,UUID.nameUUIDFromBytes((context.requestId+"|"+tool+"|"+args).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),code,mode,name,ids,locks,args.path("allow_cross_class").asBoolean(true),args.path("max_moves").asInt(12),60000L,args.path("requirements_text").asText(""),context.optimizationWorkbench);
            view=tool.equals("prepare_schedule_optimization")?service.prepare(request):service.revise(args.path("preparation_id").asText(),new Revision(args.path("revision").asLong(),request));
        } else {
            String id=args.path("preparation_id").asText();view=service.get(id,session);if(!view.snapshot().request().semesterCode().equals(code))throw new BusinessException(4030,"优化记录学期不一致");
            switch(tool) {
                case "select_schedule_optimization"->{service.select(id,new Select(session,args.path("revision").asLong(),args.path("candidate_id").asText(),args.path("candidate_hash").asText()));facts.put("candidate_selected",true);}
                case "cancel_schedule_optimization"->view=service.cancel(id,new Cancel(session,args.path("revision").asLong()));
                case "prepare_schedule_optimization_undo"->view=service.undo(id,new Undo(session,UUID.nameUUIDFromBytes((context.requestId+"|undo|"+id).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString(),args.path("revision").asLong()));
                case "read_schedule_optimization"->{ }
                default->throw new BusinessException(4001,"不支持的优化工具");
            }
        }
        if(view!=null){facts.putAll(summary(view));context.optimizationTask=summary(view);}
        facts.put("side_effect",METADATA_TOOLS.contains(tool)?"preparation_metadata":"read_only");facts.put("formal_schedule_changed",false);
        Map<String,Object> scope=Map.of("semester_code",code,"source","optimization");String version=hashes.hash(facts);String proof=context.register(Map.of("kind",tool,"scope",scope,"source_version",version));
        var result=new RuntimeToolResult("ok",null,List.of(proof),scope,version,facts,List.of(),List.of(),false,null,null);context.remember(tool,args,mapper.valueToTree(result));return result;
    }
    public static Map<String,Object> summary(View view) {
        Map<String,Object> facts=new LinkedHashMap<>();facts.put("preparation_id",view.preparationId());facts.put("revision",view.revision());facts.put("status",view.status().name());facts.put("mode",view.snapshot().request().mode().name());facts.put("class_name",view.snapshot().request().className());facts.put("requirements_text",view.snapshot().request().requirementsText());facts.put("locked_course_ids",view.snapshot().request().lockedCourseIds());facts.put("requested_course_ids",view.snapshot().request().requestedCourseIds());
        facts.put("candidates",view.snapshot().candidates().stream().map(c->Map.of("candidate_id",c.id(),"candidate_hash",c.hash(),"label",c.label(),"moved",c.moved(),"inserted",c.inserted(),"remaining",c.remainingCourseIds().size(),"affected_classes",c.affectedClasses())).toList());
        facts.put("message",view.status()==Status.QUEUED || view.status()==Status.RUNNING?"优化已进入独立后台计算；正式课表未改变，完成后请查看原生方案卡并点击确认按钮":view.errorMessage()==null?Objects.toString(view.snapshot().searchConclusion(),"请查看完整原生方案卡，确认前不会修改课表"):view.errorMessage());return facts;
    }

    private static List<Map<String,Object>> poolChoices(Snapshot snapshot,List<TaskFact> pending) {
        var partners=new HashMap<Long,Long>();
        var courses=OptimizationTimetable.courses(snapshot,1L);
        for(var pair:com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.pairs(courses.values())) if(pair.bound(snapshot.rules())) {
            partners.put(pair.theory().getId(),pair.lab().getId());
            partners.put(pair.lab().getId(),pair.theory().getId());
        }
        return pending.stream().<Map<String,Object>>map(task -> {
            var row=new LinkedHashMap<String,Object>(); row.put("id",task.courseId()); row.put("name",task.name());
            row.put("kind",com.icss.backend.modules.schedule.util.TheoryLabBindingSupport.isExperimental(task.teachingClass())?"实验/实践":"理论");
            row.put("teacher",Objects.toString(task.teacherName(),"")); row.put("teachingClass",Objects.toString(task.teachingClass(),""));
            if(partners.containsKey(task.courseId())) row.put("partnerId",partners.get(task.courseId()));
            return row;
        }).toList();
    }

    private record PoolInsertion(String next,int limit,String message,Set<Long> namedIds) {
        PoolInsertion(String next,int limit,String message) { this(next,limit,message,Set.of()); }
    }

    private static Mode readMode(JsonNode args) {
        try {return Mode.valueOf(args.path("mode").asText());}
        catch(IllegalArgumentException error){throw new BusinessException(4001,"请指定BALANCE或INSERT优化模式");}
    }

    private static boolean isPoolInsertionRequest(String normalizedInput) {
        return POOL_INSERTION.matcher(normalizedInput).find();
    }

    /** Classifies selection after the model requests the native scope, never routes the chat. */
    private PoolInsertion poolInsertion(AgentRuntimeContexts.Context context,String className,List<TaskFact> pending) {
        if (!context.pickedPoolIds.isEmpty()) {
            if (!className.equals(context.pickedPoolClass) || !(context.optimizationSelection.get("limit") instanceof Number limit)
                    || !pending.stream().map(TaskFact::courseId).collect(Collectors.toSet()).containsAll(context.pickedPoolIds))
                throw AgentChatChoices.stale();
            return new PoolInsertion("named",limit.intValue(),"",context.pickedPoolIds);
        }
        String user=TimetableIdentity.textKey(context.userInput());
        boolean newPoolRequest=isPoolInsertionRequest(user) || user.matches(".*(?:先|只|本次|这次)(?:帮我)?补(?:入|进)?[一二两三四五六七八九十0-9]+(?:门|项|个)(?:课|课程|待排课)?[。！？?！]*");
        var prior=context.optimizationSelection;
        boolean sameChoice=className.equals(prior.get("class_name")) && context.writeSemester.equals(prior.get("semester_code"))
                && prior.get("limit") instanceof Number;
        if(!newPoolRequest && !sameChoice)return null;
        String taskText=user.replace(TimetableIdentity.textKey(className),"");
        int count=pending.size();
        var names=pending.stream().filter(task->mentionsCourse(taskText,task.name())).toList();
        if(!newPoolRequest && names.isEmpty() && !AgentQueryMemory.acknowledgementWithoutChoice(context.userInput()))return null;
        if(count==0)return new PoolInsertion("empty",0,"该班当前待排池为空，本轮无需创建补入方案。");
        int limit=newPoolRequest?Integer.MAX_VALUE:((Number)prior.get("limit")).intValue();
        var quantities=TASK_COUNT.matcher(taskText);
        while(quantities.find())limit=Math.min(limit,taskCount(quantities.group(1)));
        if(!names.isEmpty()) {
            long distinct=names.stream().map(task->TimetableIdentity.courseKey(task.name())).distinct().count();
            int effectiveLimit=Math.min(MAX_REQUESTED_TASKS,limit);
            if(distinct>effectiveLimit)return new PoolInsertion("choose_tasks",effectiveLimit,
                    "你指定的课程超过本次补入上限。请重新指定，最多选"+effectiveLimit+"项教学任务。");
            return new PoolInsertion("named",effectiveLimit,"",names.stream().map(TaskFact::courseId).collect(Collectors.toSet()));
        }
        if(Math.min(count,limit)>MAX_REQUESTED_TASKS)return new PoolInsertion("over_limit",MAX_REQUESTED_TASKS,
                "该班当前有"+count+"项待排教学任务。一次补入最多选择"+MAX_REQUESTED_TASKS
                        +"项，本轮未创建优化方案。请从待排池指定本次要补入的课程；同名任务请注明理论或实验/实践。");
        if(limit<count || !newPoolRequest)return new PoolInsertion("choose_tasks",limit,
                "该班当前有"+count+"项待排教学任务。请从待排池告诉我本次要补入的课程全名，最多选"+limit
                        +"项教学任务；同名任务请注明理论或实验/实践，绑定任务须整组选择。选定后我会生成方案供你确认。");
        return new PoolInsertion("prepare",count,"");
    }

    private boolean mentionsCourse(String input,String courseName) {
        String name=TimetableIdentity.courseKey(courseName);
        if(name.isBlank())return false;
        // Quoted names are exact, so 《课程10》 cannot also select 《课程1》.
        if(input.contains("《"))return input.contains("《"+name+"》");
        return name.length()>1 && input.contains(name);
    }

    private int taskCount(String number) {
        if(Character.isDigit(number.charAt(0)))return Integer.parseInt(number);
        int tens=number.indexOf('十');
        String digits="零一二三四五六七八九";
        number=number.replace('两','二');
        if(number.length()==1 && tens<0)return digits.indexOf(number.charAt(0));
        if(tens<0 || tens>1 || number.length()>tens+2)return Integer.MAX_VALUE;
        int leading=tens==0?1:digits.indexOf(number.charAt(0));
        int trailing=tens==number.length()-1?0:digits.indexOf(number.charAt(tens+1));
        return leading>0 && trailing>=0?leading*10+trailing:Integer.MAX_VALUE;
    }

    private Set<Long> ids(JsonNode args,String key){Set<Long> result=new TreeSet<>();for(var v:args.path(key)){if(!v.isIntegralNumber() || v.asLong()<=0)throw new BusinessException(4001,"教学任务编号类型无效");result.add(v.asLong());}return result;}
}
