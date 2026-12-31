package com.icss.backend.modules.schedule.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.course.repository.CourseRepository;
import com.icss.backend.modules.course.util.WeeklyScheduleScope;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.util.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.requirements.RequirementContracts.*;

/** Native context and preflight reuse save validation, lesson generation, binding and candidate logic. */
@Service
public class RequirementContextService {
    private final CourseRepository courses;
    private final TeacherRepository teachers;
    private final ClassGroupRepository classes;
    private final TeacherPreferenceRepository preferences;
    private final TimeslotRepository slots;
    private final TeachingTaskRepository tasks;
    private final ManualScheduleEntryRepository entries;
    private final LessonRepository lessons;
    private final ScheduleRuleService rules;
    private final ObjectMapper mapper;
    public RequirementContextService(CourseRepository courses,TeacherRepository teachers,ClassGroupRepository classes,
            TeacherPreferenceRepository preferences,TimeslotRepository slots,TeachingTaskRepository tasks,
            ManualScheduleEntryRepository entries,LessonRepository lessons,ScheduleRuleService rules,ObjectMapper mapper) {
        this.courses=courses;this.teachers=teachers;this.classes=classes;this.preferences=preferences;this.slots=slots;
        this.tasks=tasks;this.entries=entries;this.lessons=lessons;this.rules=rules;this.mapper=mapper;
    }
    public record Context(Map<Long,Course> courses,List<Teacher> teachers,List<ClassGroup> classes,List<TeacherPreference> preferences,
            List<Timeslot> slots,List<Candidate> candidates,ScheduleRules timeRules,String fingerprint) { }
    public Context load(Semester semester,ScheduleSaveRequest baseline) {
        var all=courses.findBySemesterIdAndIsActive(semester.getId(),1).stream().sorted(Comparator.comparing(Course::getId)).toList();
        var active=all.stream().filter(WeeklyScheduleScope::includes).collect(Collectors.toMap(Course::getId,c->c,(a,b)->a,LinkedHashMap::new));
        var teacherNames=active.values().stream().map(Course::getTeacherName).map(name->name==null || name.isBlank()?"unknown":name).collect(Collectors.toSet());
        var ts=teachers.findByIsActive(1).stream().filter(t->teacherNames.contains(t.getName())).sorted(Comparator.comparing(Teacher::getId)).toList();
        var cs=classes.findBySemesterId(semester.getId()).stream().sorted(Comparator.comparing(ClassGroup::getId)).toList();
        var ps=preferences.findBySemesterId(semester.getId()).stream().sorted(Comparator.comparing(TeacherPreference::getId)).toList();
        var ss=slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        if(baseline!=null && baseline.getSourceTaskId()!=null)rules.getSaveRules(semester,baseline.getSourceTaskId());
        var timeRules=baseline!=null && (baseline.getSourceTaskId()!=null || baseline.getPlacements()!=null && !baseline.getPlacements().isEmpty())
                ? rules.getSaveRules(semester,baseline.getSourceTaskId()):rules.getCurrentRules();
        var state=IncrementalScheduleSupport.snapshot(tasks.findBySemesterIdWithDetails(semester.getId()),
                entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()),lessons.findBySemesterIdWithDetails(semester.getId()),all);
        var fingerprint=hash(Arrays.asList(com.icss.backend.modules.schedule.solver.TimetableScorePolicy.VERSION,RequirementSet.POLICY,state,rules.getCurrentRules(),rules.getSavedRules(semester),semester.getScheduleSourceTaskId(),
                ts.stream().map(t->Arrays.asList(t.getId(),t.getName(),t.getIsActive())).toList(),
                cs.stream().map(c->Arrays.asList(c.getId(),c.getClassName(),c.getStudentCount())).toList(),
                ps.stream().map(p->Arrays.asList(p.getId(),p.getTeacher()==null?null:p.getTeacher().getId(),p.getDayOfWeek(),p.getPeriodLabel(),p.getPreferenceLevel())).toList(),
                ss.stream().map(s->Arrays.asList(s.getId(),s.getDayOfWeek(),s.getPeriodNumber())).toList(),baseline));
        return new Context(active,ts,cs,ps,ss,candidates(active,ts,cs),timeRules,fingerprint);
    }
    public List<PlacementDTO> validateBaseline(Context context,Semester semester,ScheduleSaveRequest baseline) {
        if(baseline==null || !semester.getCode().equals(baseline.getSemester()) || baseline.getPlacements()==null
                || baseline.getPlacements().size()>20000 || baseline.getSourceDraftId()!=null || baseline.getSourceDraftSlot()!=null || baseline.getSourceDraftVersion()!=null
                || baseline.getParticipatingCourseIds()!=null || baseline.getConfirmedParticipationCourseIds()!=null || baseline.getExclusionsVersion()!=null)
            throw new BusinessException(4001,"请先保存已应用草稿；启动基线必须是当前学期完整工作台安排");
        if(baseline.getRulesVersion()!=null && !baseline.getRulesVersion().equals(context.timeRules().version()))
            throw new BusinessException(4002,"工作台规则版本已变化，请重新加载");
        return ManualScheduleValidator.validate(baseline.getPlacements(),context.courses(),semester.getId(),context.timeRules());
    }
    public List<String> preflight(Context context,Semester semester,ScheduleSaveRequest baseline,RequirementSet requirements) {
        return preflight(context,semester,baseline,requirements,new com.icss.backend.modules.schedule.solver.ScheduleSolveOptions());
    }
    public List<String> preflight(Context context,Semester semester,ScheduleSaveRequest baseline,RequirementSet requirements,
            com.icss.backend.modules.schedule.solver.ScheduleSolveOptions options) {
        var complete=validateBaseline(context,semester,baseline);
        var generated=generate(context,semester);
        var fixed=complete.stream().map(p->{var e=new ManualScheduleEntry();e.setSemesterId(semester.getId());e.setCourseId(p.getCourseId());
            e.setClassName(p.getClassName());e.setDay(p.getDay());e.setStartUnit(p.getStartUnit());e.setSpanUnits(p.getSpan());return e;}).toList();
        IncrementalScheduleSupport.pin(generated,fixed,context.slots(),semester.getId(),context.timeRules());
        options.pinImportedPositions(generated);
        for(var rule:requirements.rules())if(rule.kind()==RequirementRule.Kind.SAME_COURSE_DAY || rule.kind()==RequirementRule.Kind.CONSECUTIVE) {
            var matching=generated.stream().filter(rule::matches).collect(Collectors.groupingBy(l->TimetableIdentity.courseKey(l.getTeachingTask().getCourse().getCourseName())
                    +(rule.kind()==RequirementRule.Kind.CONSECUTIVE?"|"+l.getTeacherId():""),Collectors.counting()));
            if(matching.values().stream().noneMatch(count->count>1))return List.of(rule.id()+"：所选范围没有适用的同课程任务关系，请修改范围或要求");
        }
        generated.forEach(l->l.setScheduleRules(context.timeRules()));
        var blocks=TheoryLabLessonSupport.combine(generated);
        ScheduleRuleSupport.attach(blocks,context.slots(),context.timeRules());
        try { requirements.attach(blocks,context.preferences());return List.of(); }
        catch(BusinessException conflict){return List.of(conflict.getMessage());}
    }
    /** Shared read-only task/class construction before the first formal solve. */
    public List<Lesson> generate(Context context,Semester semester) {
        var classMap=context.classes().stream().collect(Collectors.toMap(ClassGroup::getClassName,c->c,(a,b)->a));
        // A hand-created course may precede first solve/task/class synchronization. Keep preflight read-only.
        long transientId=-1;
        for(String name:context.courses().values().stream().flatMap(c->splitClasses(c).stream()).distinct().sorted().toList())
            if(!classMap.containsKey(name)){var c=new ClassGroup();c.setId(transientId--);c.setClassName(name);c.setStudentCount(0);classMap.put(name,c);}
        var generated=new ArrayList<Lesson>();
        for(var course:context.courses().values()) {
            TeachingTask task=new TeachingTask();task.setCourse(course);task.setSemester(semester);task.setWeeksText(course.getWeeksText());
            String teacherName=course.getTeacherName()==null || course.getTeacherName().isBlank()?"unknown":course.getTeacherName();
            var matching=context.teachers().stream().filter(t->Objects.equals(t.getName(),teacherName)).toList();
            if(matching.isEmpty() && (course.getTeacherName()==null || course.getTeacherName().isBlank())) {
                var placeholder=new Teacher();placeholder.setId(-1L);placeholder.setName("unknown");placeholder.setIsActive(1);
                matching=List.of(placeholder); // Existing first-solve registration remains the only writer.
            }
            if(matching.size()!=1)throw new BusinessException(4002,"课程“"+course.getCourseName()+"”缺少唯一有效教师");
            task.setTeacher(matching.get(0));
            List<TeachingTaskClass> assignments=new ArrayList<>();
            for(String name:splitClasses(course)) {
                var cls=classMap.get(name);if(cls==null)throw new BusinessException(4002,"课程班级登记缺失，请先整理课程");
                var a=new TeachingTaskClass();a.setClassGroup(cls);a.setTeachingTask(task);assignments.add(a);
            }
            task.setClassAssignments(assignments);generated.addAll(new LessonGenerator().generateForTask(task));
        }
        return generated;
    }
    private List<Candidate> candidates(Map<Long,Course> active,List<Teacher> ts,List<ClassGroup> cs) {
        List<Candidate> out=new ArrayList<>();
        out.add(new Candidate("ALL",ScopeType.ALL,"","本学期全部参与排课任务",Set.copyOf(active.keySet()),Set.of()));
        for(var teacher:ts) {
            var ids=active.values().stream().filter(c->Objects.equals(c.getTeacherName(),teacher.getName())).map(Course::getId).collect(Collectors.toSet());
            if(!ids.isEmpty())out.add(new Candidate("TEACHER:"+teacher.getId(),ScopeType.TEACHER,teacher.getName(),teacher.getName(),ids,Set.of()));
        }
        for(var cls:cs) {
            var ids=active.values().stream().filter(c->splitClasses(c).contains(cls.getClassName())).map(Course::getId).collect(Collectors.toSet());
            if(!ids.isEmpty())out.add(new Candidate("CLASS:"+cls.getId(),ScopeType.CLASS,cls.getClassName(),cls.getClassName(),ids,Set.of(cls.getId())));
        }
        var registered=cs.stream().map(ClassGroup::getClassName).collect(Collectors.toSet());
        for(String name:active.values().stream().flatMap(c->splitClasses(c).stream()).distinct().sorted().toList()) {
            if(registered.contains(name))continue;
            var ids=active.values().stream().filter(c->splitClasses(c).contains(name)).map(Course::getId).collect(Collectors.toSet());
            out.add(new Candidate("CLASS_NAME:"+name,ScopeType.CLASS,name,name,ids,Set.of()));
        }
        for(var course:active.values())out.add(new Candidate("TASK:"+course.getId(),ScopeType.TASK,course.getCourseName(),
                course.getCourseName()+" / "+Objects.toString(course.getTeachingClass(),"教学班未提供")
                        +" / "+(course.getTeachingClass()==null || course.getTeachingClass().isBlank()?"类型未提供":TheoryLabBindingSupport.isExperimental(course)?"实验/实践":"理论")
                        +" / "+Objects.toString(course.getTeacherName(),"")+" / "+Objects.toString(course.getClassGroup(),"")+" / 课程记录 #"+course.getId(),Set.of(course.getId()),Set.of()));
        return List.copyOf(out);
    }
    private static Set<String> splitClasses(Course c) {
        return Arrays.stream(Objects.toString(c.getClassGroup(),"").split(";")).map(String::trim).filter(s->!s.isEmpty()).collect(Collectors.toSet());
    }
    public String hash(Object value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsString(value).getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException("Cannot version requirements context",e);}
    }
}
