package com.icss.backend.modules.schedule.optimization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.service.impl.ScheduleSolverServiceImpl;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import com.icss.backend.modules.schedule.requirements.RequirementContracts.ParseContext;
import com.icss.backend.modules.schedule.requirements.RequirementContracts.ScopeType;

/** Reads B/W/current representations and freezes solver facts without registering tasks. */
@Service
public class OptimizationInputService {
    private final RequirementContextService contexts;
    private final ManualScheduleEntryRepository entries;
    private final LessonRepository lessons;
    private final TeachingTaskRepository tasks;
    private final ScheduleJobRepository jobs;
    private final RequirementPreparationRepository requirements;
    private final OptimizationPreparationRepository optimizations;
    private final ScheduleRuleService rules;
    private final RequirementParserClient parser;
    private final AgentPendingActionRepository actions;
    private final ObjectProvider<ScheduleSolverServiceImpl> solver;
    private final ObjectMapper mapper;
    private final JdbcTemplate jdbc;
    public OptimizationInputService(RequirementContextService contexts,ManualScheduleEntryRepository entries,LessonRepository lessons,
            TeachingTaskRepository tasks,ScheduleJobRepository jobs,RequirementPreparationRepository requirements,
            OptimizationPreparationRepository optimizations,ScheduleRuleService rules,RequirementParserClient parser,
            AgentPendingActionRepository actions,ObjectProvider<ScheduleSolverServiceImpl> solver,ObjectMapper mapper,JdbcTemplate jdbc) {
        this.contexts=contexts;this.entries=entries;this.lessons=lessons;this.tasks=tasks;this.jobs=jobs;this.requirements=requirements;
        this.optimizations=optimizations;this.rules=rules;this.parser=parser;this.actions=actions;this.solver=solver;this.mapper=mapper;this.jdbc=jdbc;
    }
    public List<PlacementDTO> savedPositions(long semesterId) {
        return entries.findBySemesterIdOrderBySortOrderAscIdAsc(semesterId).stream().map(e->{var p=new PlacementDTO();p.setCourseId(e.getCourseId());p.setClassName(e.getClassName());p.setDay(e.getDay());p.setStartUnit(e.getStartUnit());p.setSpan(e.getSpanUnits());return p;}).toList();
    }
    public String fingerprint(long semester) {
        return contexts.hash(Arrays.asList(actions.snapshot(semester),jdbc.queryForList("SELECT * FROM semester_management_state ORDER BY id"),jdbc.queryForList("SELECT t.* FROM teacher t WHERE t.name IN (SELECT COALESCE(NULLIF(TRIM(c.teacher_name),''),'unknown') FROM course c WHERE c.semester_id=? AND c.is_active=1) ORDER BY t.id",semester),
                jdbc.queryForList("SELECT p.* FROM schedule_plan p WHERE p.semester_id=? ORDER BY p.id",semester),
                jdbc.queryForList("SELECT i.* FROM schedule_plan_item i JOIN schedule_plan p ON p.id=i.plan_id WHERE p.semester_id=? ORDER BY i.id",semester),
                jdbc.queryForList("SELECT * FROM historical_timetable_entry ORDER BY id")));
    }
    public Snapshot capture(Semester semester,OptimizationContracts.Prepare request) {
        return capture(semester,request,false);
    }

    /** Internal only. The caller cannot supply a task list, positions or budget through the public optimization API. */
    public Snapshot captureTrial(Semester semester,String session,String requirements,String scope,Set<Long> locks) {
        return capture(semester,new Prepare(session,UUID.randomUUID().toString(),semester.getCode(),Mode.INSERT,
                scope,Set.of(),locks,true,1200,60000L,requirements,null),true);
    }

    private Snapshot capture(Semester semester,Prepare initial,boolean trial) {
        if(actions.solving(semester.getId()))throw invalid("该学期正在排课，请完成后再优化");
        var saved=new ScheduleSaveRequest();saved.setSemester(semester.getCode());saved.setSourceTaskId(semester.getScheduleSourceTaskId());
        saved.setPlacements(savedPositions(semester.getId()));
        var baseline=initial.workbench()==null?saved:initial.workbench();
        if(!Objects.equals(saved.getSourceTaskId(),baseline.getSourceTaskId()))throw invalid("工作台来源与当前已保存课表不同，请先保存已应用方案");
        var context=contexts.load(semester,baseline);
        if(baseline.getPlacements()==null || baseline.getPlacements().size()>20000 || !semester.getCode().equals(baseline.getSemester())
                || baseline.getSourceDraftId()!=null || baseline.getSourceDraftSlot()!=null || baseline.getSourceDraftVersion()!=null
                || baseline.getParticipatingCourseIds()!=null || baseline.getConfirmedParticipationCourseIds()!=null || baseline.getExclusionsVersion()!=null)
            throw invalid("请先保存已应用草稿，优化仅接受当前完整工作台");
        if(baseline.getRulesVersion()!=null && !baseline.getRulesVersion().equals(context.timeRules().version()))throw invalid("工作台规则版本已变化，请重新加载");
        var b=OptimizationTimetable.canonical(ManualScheduleValidator.normalize(saved.getPlacements(),context.courses(),semester.getId(),context.timeRules()));
        var w=OptimizationTimetable.canonical(ManualScheduleValidator.normalize(baseline.getPlacements(),context.courses(),semester.getId(),context.timeRules()));
        var nativeTasks=contexts.generate(context,semester);
        var persisted=tasks.findBySemesterIdWithDetails(semester.getId());
        if(persisted.stream().filter(t->t.getCourse()!=null).collect(Collectors.groupingBy(t->t.getCourse().getId(),Collectors.counting())).values().stream().anyMatch(n->n>1))throw invalid("存在一门课程对应多个教学任务，请先整理登记");
        var taskIds=persisted.stream().filter(t->t.getCourse()!=null).collect(Collectors.toMap(t->t.getCourse().getId(),TeachingTask::getId));
        List<TaskFact> catalog=nativeTasks.stream().map(l->{var c=l.getTeachingTask().getCourse();Map<String,Long> classes=new TreeMap<>();l.getTeachingTask().getClassAssignments().forEach(a->classes.put(a.getClassGroup().getClassName(),a.getClassGroup().getId()));
            return new TaskFact(c.getId(),taskIds.get(c.getId()),c.getCourseName(),c.getSubjectCode(),c.getTeachingClass(),Objects.toString(c.getTeacherName(),""),l.getTeacherId(),c.getCampus(),c.isTheoryLabBound(),l.getSpanUnits(),classes,c.getWeeksText(),c.getLocation(),c.isTheoryLabDifferentDay(),c.getPublicImportId(),c.getPublicDay(),c.getPublicStartUnit(),c.isImportPositionLocked(),c.getTaskTimeText(),c.getTaskHourType());}).toList();
        if(catalog.size()>1200)throw invalid("参与课块超过优化硬上限1200，请缩小课程范围");
        var already=OptimizationTimetable.positions(w).keySet();
        var request=trial ? trialScope(initial,catalog,already) : initial;
        if(catalog.stream().noneMatch(f->f.classes().containsKey(request.className())))throw invalid("目标班级不是本学期唯一有效登记名，请明确选择");
        if(!context.courses().keySet().containsAll(request.lockedCourseIds()) || !already.containsAll(request.lockedCourseIds()))throw invalid("只能锁定当前工作台已有课程");
        if(request.mode()==Mode.BALANCE && !request.requestedCourseIds().isEmpty())throw invalid("班级均衡不能混入待排任务");
        if(!trial && request.mode()==Mode.INSERT && request.requestedCourseIds().isEmpty())throw invalid("请明确选择需要补入的教学任务");
        for(long id:request.requestedCourseIds()) {
            var f=catalog.stream().filter(t->t.courseId()==id).findFirst().orElseThrow(()->invalid("待排任务已删除、排除或不属于本学期"));
            if(already.contains(id) || !trial && !f.classes().containsKey(request.className()))throw invalid("请选择目标班级当前待排池中的任务");
        }
        for(var pair:TheoryLabBindingSupport.pairs(context.courses().values()))if(pair.bound(context.timeRules()) && (request.requestedCourseIds().contains(pair.theory().getId()) || request.requestedCourseIds().contains(pair.lab().getId()))
                && !request.requestedCourseIds().containsAll(Set.of(pair.theory().getId(),pair.lab().getId())))throw invalid("待排绑定理论实验必须整组选择");
        var actualLessons=lessons.findBySemesterIdWithDetails(semester.getId());
        var actual=new ArrayList<PlacementDTO>();Set<Long> actualCourseIds=new HashSet<>();
        for(var l:actualLessons) {
            if(l.getTimeslot()==null)continue;long id=l.getTeachingTask().getCourse().getId();
            if(!context.courses().containsKey(id) || !actualCourseIds.add(id))throw invalid("实际课节存在停用或重复任务，无法唯一同步");
            var f=catalog.stream().filter(t->t.courseId()==id).findFirst().orElseThrow();
            var actualNames=Arrays.stream(Objects.toString(l.getClassGroupNames(),"").split(",")).map(String::trim).filter(n->!n.isBlank()).collect(Collectors.toSet());
            if(!actualNames.isEmpty() && !actualNames.equals(f.classes().keySet()))throw invalid("实际课节与课程的合班登记不一致，无法解释同步范围，请先整理任务");
            String actualTeacher=l.getTeachingTask().getTeacher()==null?"":Objects.toString(l.getTeachingTask().getTeacher().getName(),"");
            if(!f.teacherName().isBlank() && !f.teacherName().equals(actualTeacher))throw invalid("实际课节与课程教师登记不一致，请先整理任务");
            for(String name:f.classes().keySet()){var p=new PlacementDTO();p.setCourseId(id);p.setClassName(name);p.setDay(OptimizationTimetable.DAYS.get(l.getTimeslot().getDayOfWeek()-1));p.setStartUnit(l.getTimeslot().getPeriodNumber());p.setSpan(l.getSpanUnits());actual.add(p);}
        }
        List<PlacementDTO> published=jdbc.query("SELECT t.course_id,c.class_name,i.day_of_week,i.start_unit,i.span_units FROM schedule_plan_item i JOIN schedule_plan p ON p.id=i.plan_id JOIN teaching_task t ON t.id=i.teaching_task_id JOIN class_group c ON c.id=i.class_group_id WHERE p.semester_id=? AND p.is_latest=1 ORDER BY t.course_id,c.class_name",(r,n)->{var p=new PlacementDTO();p.setCourseId(r.getLong(1));p.setClassName(r.getString(2));p.setDay(OptimizationTimetable.DAYS.get(r.getInt(3)-1));p.setStartUnit(r.getInt(4));p.setSpan(r.getInt(5));return p;},semester.getId());
        ManualScheduleValidator.normalize(actual,context.courses(),semester.getId(),context.timeRules());ManualScheduleValidator.normalize(published,context.courses(),semester.getId(),context.timeRules());
        var inherited=inherit(saved.getSourceTaskId(),semester.getId());
        if(inherited.rules().stream().anyMatch(r->!context.courses().keySet().containsAll(r.courseIds())))throw invalid("源特殊要求范围已变化，请重新整理要求");
        ScheduleSolveOptions options=new ScheduleSolveOptions();
        if(saved.getSourceTaskId()!=null) {
            var job=jobs.findById(Long.parseLong(saved.getSourceTaskId())).orElseThrow(()->invalid("来源任务不存在"));
            try {
                var stored=mapper.readTree(Objects.toString(job.getConstraintsJson(),"[]"));
                var names=stored.isObject()?stored.path("options"):stored;
                if(!names.isArray())throw invalid("来源评分配置损坏，请重新整理");
                List<String> selections=new ArrayList<>();
                for(var name:names){if(!name.isTextual())throw invalid("来源评分配置损坏，请重新整理");selections.add(name.asText());}
                options=ScheduleSolveOptions.fromConstraints(selections);
            } catch(Exception e){throw invalid("来源评分配置损坏，请重新整理");}
        }
        return new Snapshot(VERSION,request,new Baselines(b,w,OptimizationTimetable.canonical(actual),OptimizationTimetable.canonical(published),saved.getSourceTaskId(),request.workbench()!=null,contexts.hash(w)),context.timeRules(),rules.getCurrentRules(),catalog,
                context.slots().stream().map(t->new Slot(t.getId(),t.getDayOfWeek(),t.getPeriodNumber())).toList(),context.preferences().stream().map(p->new Preference(p.getTeacher().getId(),p.getDayOfWeek(),p.getPeriodLabel(),p.getPreferenceLevel())).toList(),
                inherited,inherited,options,solver.getObject().loadHistoricalPreferences(semester),List.of(),List.of(),null,null,null,0,null);
    }
    static Prepare trialScope(Prepare initial,List<TaskFact> catalog,Set<Long> saved) {
        String scope=Objects.toString(initial.className(),"").trim();
        Set<Long> pending=new TreeSet<>(), locked=new TreeSet<>(initial.lockedCourseIds());
        String first=catalog.stream().flatMap(f->f.classes().keySet().stream()).sorted().findFirst()
                .orElseThrow(()->invalid("本学期没有可参排的教学任务"));
        for(var f:catalog) {
            boolean inScope=scope.isEmpty() || f.classes().keySet().equals(Set.of(scope));
            if(saved.contains(f.courseId())) {
                if(!inScope)locked.add(f.courseId());
            } else if(inScope) {
                if(f.publicImportId()!=null || Boolean.TRUE.equals(f.importPositionLocked()))
                    throw invalid("固定课程缺少已保存位置，请先核对导入课表");
                pending.add(f.courseId());
            }
        }
        if(!scope.isEmpty() && catalog.stream().noneMatch(f->f.classes().keySet().equals(Set.of(scope))))
            throw invalid("未找到该班独立课块。限定班级时不移动涉及其他班级的合班课");
        return new Prepare(initial.sessionId(),initial.requestId(),initial.semesterCode(),Mode.INSERT,
                scope.isEmpty()?first:scope,pending,locked,scope.isEmpty(),catalog.size(),
                initial.budgetMillis(),initial.requirementsText(),null);
    }

    public RequirementSet inherit(String source,long semester) {
        if(source==null || source.isBlank())return RequirementSet.EMPTY;
        long id;try{id=Long.parseLong(source);}catch(NumberFormatException e){throw invalid("来源任务标识无效");}
        var optimization=optimizations.result(id);
        if(optimization.isPresent()) {
            if(optimization.get().semester()!=semester)throw invalid("优化来源学期不一致");
            return read(optimization.get().snapshot(),Snapshot.class).effectiveRequirements();
        }
        var job=jobs.findById(id).orElseThrow(()->invalid("来源任务已不存在，无法恢复规则"));
        if(!job.getSemester().getId().equals(semester))throw invalid("来源任务学期不一致");
            try {
                var metadata=mapper.readTree(Objects.toString(job.getConstraintsJson(),"[]"));
                if(metadata.path("resultKind").asText().equals("optimization-derived-solve")) {
                    if(metadata.path("contractVersion").asInt()!=1 || !metadata.has("effectiveRequirements"))throw invalid("继承要求版本不兼容");
                    return mapper.treeToValue(metadata.path("effectiveRequirements"),RequirementSet.class);
                }
            }catch(com.fasterxml.jackson.core.JsonProcessingException e){throw invalid("来源继承要求损坏");}
        if(job.getRequirementPreparationId()==null) {
            if(job.getSpecialRequirements()!=null && !job.getSpecialRequirements().isBlank())throw invalid("来源声明特殊要求但缺少结构记录，请重新整理");
            return RequirementSet.EMPTY;
        }
        var row=requirements.findById(job.getRequirementPreparationId()).orElseThrow(()->invalid("来源特殊要求审计缺失"));
        if(!row.getSemesterId().equals(semester))throw invalid("来源特殊要求范围不一致");
        return read(row.getSnapshotJson(),RequirementContracts.Snapshot.class).compiled();
    }
    /** Parsing and compilation run outside transaction/semester locks. */
    public Snapshot compile(Snapshot s) {
        return compile(s,false);
    }
    public Snapshot compileTrial(Snapshot s) {
        return compile(s,true);
    }
    private Snapshot compile(Snapshot s,boolean trial) {
        List<RequirementRule> facts=new ArrayList<>(s.inheritedRequirements().rules());List<String> issues=new ArrayList<>();
        var candidates=new ArrayList<RequirementContracts.Candidate>();Set<Long> all=s.catalog().stream().map(TaskFact::courseId).collect(Collectors.toSet());
        candidates.add(new RequirementContracts.Candidate("ALL",ScopeType.ALL,"","本学期全部参与任务",all,Set.of()));
        Map<String,Set<Long>> classCourses=new TreeMap<>(),teacherCourses=new TreeMap<>();
        for(var f:s.catalog()) {
            for(String cls:f.classes().keySet())classCourses.computeIfAbsent(cls,k->new TreeSet<>()).add(f.courseId());
            teacherCourses.computeIfAbsent(f.teacherName(),k->new TreeSet<>()).add(f.courseId());
            candidates.add(new RequirementContracts.Candidate("TASK:"+f.courseId(),ScopeType.TASK,f.name(),f.name()+" / "+Objects.toString(f.teachingClass(),"")+" / #"+f.courseId(),Set.of(f.courseId()),Set.of()));
        }
        classCourses.forEach((name,ids)->candidates.add(new RequirementContracts.Candidate("CLASS_NAME:"+name,ScopeType.CLASS,name,name,ids,Set.of())));
        teacherCourses.forEach((name,ids)->candidates.add(new RequirementContracts.Candidate("TEACHER:"+s.catalog().stream().filter(f->f.teacherName().equals(name)).map(TaskFact::teacherId).filter(Objects::nonNull).findFirst().orElse(-1L),ScopeType.TEACHER,name,name,ids,Set.of())));
        if(s.request().mode()==Mode.BALANCE)facts.add(new RequirementRule("optimization-balance",RequirementRule.Kind.DAILY_BALANCE,RequirementRule.Direction.PREFER,
                RequirementRule.Priority.SPECIAL,RequirementRule.Strength.NORMAL,"CLASS_NAME:"+s.request().className(),classCourses.get(s.request().className()),Set.of(),Set.of(),TimetableScorePolicy.SPECIAL_REQUIREMENTS,20,List.of("均衡"+s.request().className()+"每日课时"),"USER_REQUEST",null,"本次目标班级均衡"));
        String originalText=Objects.toString(s.request().requirementsText(),"").trim();
        String text=trial ? originalText : RequirementCompiler.fragments(originalText).stream().filter(fragment->!Set.of("改动更少","尽量少改动","尽量减少改动","尽量少影响其他班","尽量少影响其他班级").contains(fragment.replaceAll("[，,；;。\\s]",""))).collect(Collectors.joining());
        if(!text.isBlank()) {
            var selected=candidates.stream().filter(c->c.type()==ScopeType.ALL || !c.name().isBlank() && text.contains(c.name())).limit(160).toList();
            var nativeRules=trial ? TrialTimeRequirements.parse(text,candidates) : Optional.<RequirementContracts.Parsed>empty();
            var parsed=nativeRules.orElseGet(()->parser.parse(new ParseContext(text,RequirementCompiler.fragments(text),selected,s.rules())));
            var edits=RequirementCompiler.editable(parsed,candidates,text);var result=RequirementCompiler.compile(edits,parsed.relaxations(),candidates,parsed.coverage(),s.rules());
            issues.addAll(result.issues());
            // Split contributions of one rule share an id, but new and inherited rules must never share evidence.
            String prefix="additional-";
            var inheritedIds=facts.stream().map(RequirementRule::id).collect(Collectors.toSet());
            for(int n=2;!Collections.disjoint(inheritedIds,newRuleIds(prefix,result.rules()));n++)prefix="additional-"+n+"-";
            for(var r:result.rules().rules())facts.add(new RequirementRule(prefix+r.id(),r.kind(),r.direction(),r.priority(),r.strength(),r.scopeRef(),r.courseIds(),r.classIds(),r.cells(),r.level(),r.weight(),r.evidence(),r.origin(),r.suggestedPriority(),r.reason()));
            if(!result.rules().regularWeightChoices().isEmpty())issues.add("本次优化保留来源调权；请在重新排课时修改常规档位");
        }
        return new Snapshot(s.version(),s.request(),s.baselines(),s.rules(),s.currentRules(),s.catalog(),s.slots(),s.preferences(),s.inheritedRequirements(),new RequirementSet(facts,s.inheritedRequirements().regularWeightChoices()),s.solveOptions(),s.history(),issues,List.of(),null,null,null,0,null);
    }
    private static Set<String> newRuleIds(String prefix,RequirementSet rules) {
        return rules.rules().stream().map(r->prefix+r.id()).collect(Collectors.toSet());
    }
    private <T>T read(String value,Class<T> type){try{return mapper.readValue(value,type);}catch(Exception e){throw invalid("来源结构化要求损坏，请重新整理");}}
    private static BusinessException invalid(String message){return new BusinessException(4002,message);}
}
