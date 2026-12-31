package com.icss.backend.modules.schedule.optimization;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.service.RequirementContextService;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.*;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

/** One native construction/validation path for search, confirmation and post-write verification. */
@Service
public class OptimizationTimetable {
    public static final List<String> DAYS=List.of("周一","周二","周三","周四","周五");
    private final ScoreManager<TimetableSolution,BendableLongScore> scores;
    private final RequirementContextService hashes;
    public OptimizationTimetable(ScoreManager<TimetableSolution,BendableLongScore> scores,RequirementContextService hashes){this.scores=scores;this.hashes=hashes;}
    public static long course(Lesson l){return l.getTeachingTask().getCourse().getId();}
    public static Map<Long,PlacementDTO> positions(List<PlacementDTO> ps){return ps.stream().collect(Collectors.toMap(PlacementDTO::getCourseId,p->p,(a,b)->a,TreeMap::new));}
    public static List<PlacementDTO> canonical(List<PlacementDTO> ps){return ps.stream().sorted(Comparator.comparing(PlacementDTO::getCourseId).thenComparing(PlacementDTO::getClassName)).map(p->{var c=new PlacementDTO();c.setCourseId(p.getCourseId());c.setClassName(p.getClassName().trim());c.setDay(p.getDay());c.setStartUnit(p.getStartUnit());c.setSpan(p.getSpan());return c;}).toList();}
    public String hash(List<PlacementDTO> ps){return hashes.hash(canonical(ps));}
    public static boolean same(PlacementDTO a,PlacementDTO b){return a==null?b==null:b!=null && Objects.equals(a.getDay(),b.getDay()) && Objects.equals(a.getStartUnit(),b.getStartUnit()) && Objects.equals(a.getSpan(),b.getSpan());}
    public static Map<Long,Course> courses(Snapshot s,long semester) {
        Map<Long,Course> result=new TreeMap<>();
        for(var f:s.catalog()) {
            var c=new Course();c.setId(f.courseId());c.setCourseName(f.name());c.setSubjectCode(f.subjectCode());c.setTeachingClass(f.teachingClass());
            c.setPublicImportId(f.publicImportId());c.setPublicDay(f.publicDay());c.setPublicStartUnit(f.publicStartUnit());
            c.setTaskTimeText(f.taskTimeText());c.setTaskHourType(f.taskHourType());if(f.importPositionLocked()!=null)c.setImportPositionLocked(f.importPositionLocked());
            c.setTeacherName(f.teacherName());c.setCampus(f.campus());c.setTheoryLabBound(f.bound());c.setTheoryLabDifferentDay(f.differentDay());c.setClassGroup(String.join(";",f.classes().keySet()));
            c.setDefaultLessonCount(f.defaultSpan());c.setSemesterId(semester);c.setIsActive(1);c.setWeeksText(f.weeks());c.setLocation(f.location());result.put(c.getId(),c);
        }return result;
    }
    public TimetableSolution build(Snapshot s,List<PlacementDTO> ps,Set<Long> included,Set<Long> movable,boolean combinePending) {
        var positions=positions(ps);var courses=courses(s,1L);var anchors=positions(s.baselines().workbench());
        List<Timeslot> slots=s.slots().stream().map(f->{var t=new Timeslot();t.setId(f.id());t.setDayOfWeek(f.day());t.setPeriodNumber(f.period());return t;}).toList();
        Map<Long,Teacher> teachers=new TreeMap<>();
        List<Lesson> lessons=new ArrayList<>();
        for(var f:s.catalog()) {
            if(!positions.containsKey(f.courseId()) && !included.contains(f.courseId()))continue;
            var t=teachers.computeIfAbsent(f.teacherId()==null?-1L:f.teacherId(),key->{var teacher=new Teacher();teacher.setId(key);teacher.setName(f.teacherId()==null?"unknown":f.teacherName());teacher.setIsActive(1);return teacher;});
            var task=new TeachingTask();task.setId(f.taskId());task.setCourse(courses.get(f.courseId()));task.setTeacher(t);task.setWeeksText(f.weeks());
            var assignments=new ArrayList<TeachingTaskClass>();
            f.classes().forEach((name,id)->{var cls=new ClassGroup();cls.setId(id);cls.setClassName(name);cls.setStudentCount(0);var a=new TeachingTaskClass();a.setTeachingTask(task);a.setClassGroup(cls);assignments.add(a);});task.setClassAssignments(assignments);
            var lesson=new LessonGenerator().generateForTask(task).get(0);lesson.setId(f.courseId());lesson.setScheduleRules(s.rules());
            lesson.setSameCourseSameDayEnabled(s.solveOptions().isSameCourseSameDayEnabled());lesson.setPreferConsecutiveLessonsEnabled(s.solveOptions().isPreferConsecutiveLessonsEnabled());
            lesson.setAvoidFridayAfternoonEnabled(s.solveOptions().isAvoidFridayAfternoonEnabled());lesson.setMatchHistoricalTimetableEnabled(s.solveOptions().isMatchHistoricalTimetableEnabled());
            var p=positions.get(f.courseId());if(p!=null){lesson.setSpanUnits(p.getSpan());lesson.setTimeslot(slots.stream().filter(ti->ti.getDayOfWeek()==DAYS.indexOf(p.getDay())+1 && ti.getPeriodNumber().equals(p.getStartUnit())).findFirst().orElseThrow(()->invalid("安排对应的真实时间槽不存在")));}
            var baseline=anchors.get(f.courseId());
            if(courses.get(f.courseId()).isTaskScheduled() && baseline!=null) {
                lesson.setImportedBaselineDay(DAYS.indexOf(baseline.getDay())+1);lesson.setImportedBaselineStart(baseline.getStartUnit());
            }
            lesson.setPinned(p!=null && (courses.get(f.courseId()).isPublicCourse() || courses.get(f.courseId()).isImportPositionLocked() || !movable.contains(f.courseId())));lessons.add(lesson);
        }
        if(combinePending)lessons=TheoryLabLessonSupport.combine(lessons,positions.keySet());
        ClassLoadPrioritySupport.apply(lessons,s.solveOptions().isPrioritizeHeavyClassesEnabled());
        var legal=ScheduleRuleSupport.attach(lessons,slots,s.rules());
        List<TeacherPreference> preferences=s.preferences().stream().map(f->{var p=new TeacherPreference();p.setTeacher(teachers.computeIfAbsent(f.teacherId(),key->{var t=new Teacher();t.setId(key);return t;}));p.setDayOfWeek(f.day());p.setPeriodLabel(f.periods());p.setPreferenceLevel(f.level());return p;}).toList();
        s.solveOptions().pinImportedPositions(lessons);
        s.effectiveRequirements().attach(lessons,preferences);
        var solution=new TimetableSolution(legal,List.copyOf(teachers.values()),preferences,s.history(),s.solveOptions(),lessons);
        solution.setConstraintWeightOverrides(s.effectiveRequirements().overrides());return solution;
    }
    public BendableLongScore score(TimetableSolution solution){return scores.updateScore(solution);}
    public List<PlacementDTO> placements(TimetableSolution solution) {
        List<PlacementDTO> out=new ArrayList<>();
        for(var l:TheoryLabLessonSupport.expand(solution.getLessons(),solution.getTimeslots())) {
            if(l.getTimeslot()==null)throw invalid("方案包含尚未安排的课块");
            for(var cls:l.getTeachingTask().getClassAssignments()) {
                var p=new PlacementDTO();p.setCourseId(course(l));p.setClassName(cls.getClassGroup().getClassName());p.setDay(DAYS.get(l.getTimeslot().getDayOfWeek()-1));p.setStartUnit(l.getTimeslot().getPeriodNumber());p.setSpan(l.getSpanUnits());out.add(p);
            }
        }return canonical(out);
    }
    public Candidate validate(Snapshot s,List<PlacementDTO> proposed,Set<Long> inserted,String label,long semester) {
        var cs=courses(s,semester);var normalized=canonical(ManualScheduleValidator.validate(proposed,cs,semester,s.rules()));
        if(!hash(normalized).equals(hash(proposed)))throw invalid("方案缺少完整合班安排");
        var before=positions(s.baselines().workbench());var after=positions(normalized);
        Set<Long> expected=new TreeSet<>(before.keySet());expected.addAll(inserted);
        if(s.undoOfId()==null && !expected.equals(after.keySet()))throw invalid("方案任务覆盖不完整或包含未选择的待排任务");
        if(!new HashSet<>(s.request().requestedCourseIds()).containsAll(inserted))throw invalid("补入任务超出请求范围");
        for(var entry:before.entrySet()) {
            var target=after.get(entry.getKey());
            if(s.undoOfId()==null && (target==null || !Objects.equals(target.getSpan(),entry.getValue().getSpan())))throw invalid("原已排任务不能退池或缩短课时");
            if((s.request().lockedCourseIds().contains(entry.getKey()) || cs.get(entry.getKey()).isPublicCourse() || cs.get(entry.getKey()).isImportPositionLocked()) && !same(entry.getValue(),target))throw invalid("方案移动了锁定课程或公共课");
        }
        for(var pair:TheoryLabBindingSupport.pairs(cs.values())) {
            if(!pair.bound(s.rules()) || !inserted.contains(pair.theory().getId()) && !inserted.contains(pair.lab().getId()))continue;
            if(!inserted.containsAll(Set.of(pair.theory().getId(),pair.lab().getId())))throw invalid("待排绑定课程必须整组补入");
            TheoryLabBindingSupport.validatePlacements(normalized, List.of(pair.theory(),pair.lab()),s.rules());
        }
        for(long id:inserted)if(after.get(id)==null || after.get(id).getSpan()!=s.catalog().stream().filter(f->f.courseId()==id).findFirst().orElseThrow().defaultSpan())throw invalid("新增任务课时不完整");
        var solution=build(s,normalized,Set.of(),Set.of(),false);var score=score(solution);
        if(score.initScore()!=0 || score.hardScore(0)!=0)throw invalid("完整课表硬约束校验未通过");
        var changes=diff(s,s.baselines().workbench(),normalized);int moved=(int)changes.stream().filter(c->c.before()!=null && c.after()!=null).count();
        if(s.undoOfId()==null && moved>s.request().maxMoves())throw invalid("方案移动数量超过本次上限");
        if(!s.request().allowCrossClass() && changes.stream().anyMatch(c->!c.classes().contains(s.request().className())))throw invalid("方案移动了范围外课程");
        var metricsBefore=metrics(s,s.baselines().workbench());var metricsAfter=metrics(s,normalized);
        var affectedClasses=changes.stream().flatMap(c->c.classes().stream()).collect(Collectors.toCollection(TreeSet::new));
        var affectedTeachers=changes.stream().map(Change::teacher).filter(t->t!=null && !t.isBlank()).collect(Collectors.toCollection(TreeSet::new));
        var remaining=new TreeSet<>(s.request().requestedCourseIds());remaining.removeAll(inserted);
        String hash=hash(normalized);
        return new Candidate(hash.substring(0,16),label,hash,normalized,changes,diff(s,s.baselines().saved(),normalized),
                diff(s,s.baselines().saved(),s.baselines().workbench()),diff(s,s.baselines().actual(),normalized),diff(s,s.baselines().published(),normalized),
                metricsBefore,metricsAfter,moved,inserted.size(),Set.copyOf(inserted),remaining,affectedClasses,affectedTeachers,score.toString(),"完整课表硬约束校验通过；确认时重新核验");
    }
    public static List<Change> diff(Snapshot s,List<PlacementDTO> left,List<PlacementDTO> right) {
        var catalog=s.catalog().stream().collect(Collectors.toMap(TaskFact::courseId,f->f));var courseMap=courses(s,1L);
        var a=positions(left);var b=positions(right);Set<Long> ids=new TreeSet<>(a.keySet());ids.addAll(b.keySet());List<Change> result=new ArrayList<>();
        for(long id:ids)if(!same(a.get(id),b.get(id))) {
            var f=catalog.get(id);if(f==null)throw invalid("来源存在无法解释的课程映射");
            var c=courseMap.get(id);result.add(new Change(id,f.name(),f.teachingClass()==null || f.teachingClass().isBlank()?"类型未提供":TheoryLabBindingSupport.isExperimental(c)?"实验/实践":"理论",f.teacherName(),new ArrayList<>(f.classes().keySet()),a.get(id),b.get(id),a.get(id)==null?"INSERT":b.get(id)==null?"RETURN_TO_POOL":"MOVE"));
        }return List.copyOf(result);
    }
    public static Metrics metrics(Snapshot s,List<PlacementDTO> ps) {
        Map<String,List<Integer>> loads=new TreeMap<>();Map<String,Set<Integer>> occupied=new TreeMap<>();
        for(var f:s.catalog())for(String name:f.classes().keySet())loads.computeIfAbsent(name,key->new ArrayList<>(Collections.nCopies(5,0)));
        int evening=0,total=0;
        for(var p:canonical(ps)) {
            int day=DAYS.indexOf(p.getDay());var row=loads.get(p.getClassName());if(row==null || day<0)throw invalid("指标包含未知课程或星期");
            row.set(day,row.get(day)+p.getSpan());total+=p.getSpan();
            for(int period=p.getStartUnit();period<p.getStartUnit()+p.getSpan();period++) {
                occupied.computeIfAbsent(p.getClassName()+"|"+day+"|"+s.rules().partOf(period),key->new TreeSet<>()).add(period);
                if(s.rules().partOf(period)==2)evening++;
            }
        }
        int gaps=0;for(var cells:occupied.values())if(!cells.isEmpty())gaps+=Collections.max(cells)-Collections.min(cells)+1-cells.size();
        Map<String,Integer> maxima=new TreeMap<>();loads.forEach((name,row)->maxima.put(name,Collections.max(row)));
        long balance=loads.getOrDefault(s.request().className(),List.of()).stream().mapToLong(v->(long)v*v).sum();
        return new Metrics(loads,maxima,balance,gaps,evening,total,positions(ps).size());
    }
    private static BusinessException invalid(String message){return new BusinessException(4002,message);}
}
