package com.icss.backend.modules.schedule.optimization;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.schedule.solver.*;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

/** Exact complete synchronization; no solve, forceUpdateLesson or nested per-move commits. */
@Service
public class OptimizationApplicationService {
    @jakarta.persistence.PersistenceContext private jakarta.persistence.EntityManager entityManager;
    private final TeachingTaskRegistrationService registration;
    private final TeachingTaskRepository tasks;
    private final LessonRepository lessons;
    private final TimeslotRepository slots;
    private final ManualScheduleEntryRepository entries;
    private final SchedulePlanRepository plans;
    private final SchedulePlanItemRepository items;
    private final ScheduleJobRepository jobs;
    private final SemesterRepository semesters;
    private final ScheduleRuleService rules;
    private final ScheduleChangeLogService logs;
    private final OptimizationTimetable timetables;
    private final OptimizationInputService inputs;
    private final ObjectMapper mapper;
    public OptimizationApplicationService(TeachingTaskRegistrationService registration,TeachingTaskRepository tasks,LessonRepository lessons,
            TimeslotRepository slots,ManualScheduleEntryRepository entries,SchedulePlanRepository plans,SchedulePlanItemRepository items,
            ScheduleJobRepository jobs,SemesterRepository semesters,ScheduleRuleService rules,ScheduleChangeLogService logs,
            OptimizationTimetable timetables,OptimizationInputService inputs,ObjectMapper mapper) {
        this.registration=registration;this.tasks=tasks;this.lessons=lessons;this.slots=slots;this.entries=entries;this.plans=plans;
        this.items=items;this.jobs=jobs;this.semesters=semesters;this.rules=rules;this.logs=logs;this.timetables=timetables;this.inputs=inputs;this.mapper=mapper;
    }
    @Transactional
    public Receipt apply(String id,long revision,long actor,String fingerprint,Semester semester,Snapshot snapshot,Candidate candidate) {
        var checked=timetables.validate(snapshot,candidate.placements(),candidate.includedCourseIds(),candidate.label(),semester.getId());
        if(!candidate.hash().equals(checked.hash()))throw failed();
        registration.synchronize(semester);
        Map<Long,TeachingTask> byCourse=tasks.findBySemesterIdWithDetails(semester.getId()).stream().collect(Collectors.toMap(t->t.getCourse().getId(),t->t,(a,b)->{throw failed();}));
        Map<Long,Lesson> old=lessons.findBySemesterIdWithDetails(semester.getId()).stream().collect(Collectors.toMap(l->l.getTeachingTask().getCourse().getId(),l->l,(a,b)->{throw failed();}));
        var target=OptimizationTimetable.positions(candidate.placements());var allSlots=slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc();
        List<Lesson> result=new ArrayList<>();
        for(var entry:old.entrySet())if(!target.containsKey(entry.getKey()) && entry.getValue().getTimeslot()!=null){entry.getValue().setTimeslot(null);lessons.save(entry.getValue());}
        for(var entry:target.entrySet()) {
            var task=byCourse.get(entry.getKey());if(task==null)throw failed();var p=entry.getValue();
            var l=new LessonGenerator().generateForTask(task).get(0);var previous=old.get(entry.getKey());
            if(previous!=null){l.setId(previous.getId());l.setCreatedAt(previous.getCreatedAt());}
            l.setSpanUnits(p.getSpan());l.setTimeslot(allSlots.stream().filter(t->t.getDayOfWeek()==OptimizationTimetable.DAYS.indexOf(p.getDay())+1 && t.getPeriodNumber().equals(p.getStartUnit())).findFirst().orElseThrow(OptimizationApplicationService::failed));
            result.add(lessons.save(l));
        }
        entries.deleteBySemesterId(semester.getId());
        int index=0;for(var p:candidate.placements()) {
            var e=new ManualScheduleEntry();e.setSemesterId(semester.getId());e.setCourseId(p.getCourseId());e.setClassName(p.getClassName());e.setDay(p.getDay());e.setStartUnit(p.getStartUnit());e.setSpanUnits(p.getSpan());e.setSortOrder(index++);entries.save(e);
        }
        LocalDateTime now=LocalDateTime.now();var job=new ScheduleJob();job.setSemester(semester);job.setCreatedBy(actor);job.setStatus("completed");job.setStartedAt(now);job.setFinishedAt(now);job.setCreatedAt(now);
        job.setRulesSnapshotJson(rules.serialize(snapshot.rules()));job.setConstraintsJson(json(options(snapshot.solveOptions())));job=jobs.saveAndFlush(job);
        semester.setScheduleRulesJson(rules.serialize(snapshot.rules()));semester.setScheduleSourceTaskId(job.getId().toString());semesters.saveAndFlush(semester);
        var previousPlans=plans.findBySemesterIdOrderByVersionNoDesc(semester.getId());int version=previousPlans.stream().mapToInt(SchedulePlan::getVersionNo).max().orElse(0)+1;
        plans.unsetLatestBySemesterId(semester.getId());var plan=new SchedulePlan();plan.setSemester(semester);plan.setSourceJob(job);plan.setPlanName(semester.getCode()+" 优化"+(snapshot.undoOfId()==null?"":"撤销")+" v"+version);plan.setVersionNo(version);plan.setStatus("published");plan.setIsLatest(1);plan.setCreatedBy(actor);plan.setCreatedAt(now);plan.setUpdatedAt(now);plan=plans.saveAndFlush(plan);
        for(var l:result)for(var cls:l.getTeachingTask().getClassAssignments()) {
            var item=new SchedulePlanItem();item.setPlan(plan);item.setTeachingTask(l.getTeachingTask());item.setClassGroup(cls.getClassGroup());item.setTeacher(l.getTeachingTask().getTeacher());item.setDayOfWeek(l.getTimeslot().getDayOfWeek());item.setStartUnit(l.getTimeslot().getPeriodNumber());item.setSpanUnits(l.getSpanUnits());item.setWeeksText(l.getTeachingTask().getWeeksText());item.setCreatedAt(now);items.save(item);
        }
        lessons.flush();entries.flush();items.flush();
        var saved=entries.findBySemesterIdOrderBySortOrderAscIdAsc(semester.getId()).stream().map(e->{var p=new PlacementDTO();p.setCourseId(e.getCourseId());p.setClassName(e.getClassName());p.setDay(e.getDay());p.setStartUnit(e.getStartUnit());p.setSpan(e.getSpanUnits());return p;}).toList();
        if(!candidate.hash().equals(timetables.hash(saved)))throw failed();
        List<PlacementDTO> actual=new ArrayList<>();for(var l:lessons.findAssignedBySemesterId(semester.getId()))for(var cls:l.getTeachingTask().getClassAssignments()) {
            var p=new PlacementDTO();p.setCourseId(l.getTeachingTask().getCourse().getId());p.setClassName(cls.getClassGroup().getClassName());p.setDay(OptimizationTimetable.DAYS.get(l.getTimeslot().getDayOfWeek()-1));p.setStartUnit(l.getTimeslot().getPeriodNumber());p.setSpan(l.getSpanUnits());actual.add(p);
        }
        if(!candidate.hash().equals(timetables.hash(actual)))throw failed();
        List<PlacementDTO> published=items.findByPlanId(plan.getId()).stream().map(i->{var p=new PlacementDTO();p.setCourseId(i.getTeachingTask().getCourse().getId());p.setClassName(i.getClassGroup().getClassName());p.setDay(OptimizationTimetable.DAYS.get(i.getDayOfWeek()-1));p.setStartUnit(i.getStartUnit());p.setSpan(i.getSpanUnits());return p;}).toList();
        if(!candidate.hash().equals(timetables.hash(published)))throw failed();
        timetables.validate(snapshot,actual,candidate.includedCourseIds(),candidate.label(),semester.getId());
        var scored=timetables.build(snapshot,actual,Set.of(),Set.of(),false);timetables.score(scored);
        Map<String,Object> summary=TimetableScorePolicy.snapshotSolution(scored);
        summary.put("resultKind","optimization");summary.put("optimizationPreparationId",id);summary.put("optimizationRevision",revision);summary.put("sourceTaskId",Objects.toString(snapshot.baselines().sourceTaskId(),""));
        summary.put("assignedLessons",result.size());summary.put("totalLessons",snapshot.catalog().size());summary.put("requestedTasks",snapshot.request().requestedCourseIds().size());summary.put("insertedTasks",candidate.inserted());summary.put("remainingTasks",snapshot.catalog().size()-result.size());
        summary.put("optimizationCompleted",true);summary.put("semesterFullyScheduled",result.size()==snapshot.catalog().size());
        summary.put("placements",result.stream().map(l->{var vo=new LessonAssignmentVO();vo.setLessonId(l.getId());vo.setTeachingTaskId(l.getTeachingTask().getId());vo.setCourseId(l.getTeachingTask().getCourse().getId());vo.setCourseName(l.getTeachingTask().getCourse().getCourseName());vo.setTeacherId(l.getTeacherId());vo.setTeacherName(l.getTeachingTask().getCourse().getTeacherName());vo.setClassGroupIds(l.getClassGroupIds());vo.setClassNames(l.getClassGroupNames());vo.setTimeslotId(l.getTimeslot().getId());vo.setDayOfWeek(l.getTimeslot().getDayOfWeek());vo.setStartUnit(l.getTimeslot().getPeriodNumber());vo.setSpanUnits(l.getSpanUnits());return vo;}).toList());
        var solved=timetables.build(snapshot,actual,Set.of(),Set.of(),false);summary.put("requirementsReport",snapshot.effectiveRequirements().report(solved.getLessons(),solved.getTimeslots()));
        job.setResultSummaryJson(json(summary));jobs.saveAndFlush(job);
        var receipt=new Receipt(id,revision,job.getId().toString(),plan.getId(),version,fingerprint,inputs.fingerprint(semester.getId()),candidate.placements(),snapshot.request().requestedCourseIds().size(),candidate.inserted(),result.size(),snapshot.catalog().size()-result.size(),snapshot.undoOfId()!=null,now);
        entityManager.createNativeQuery("UPDATE schedule_change_log SET status='INVALIDATED' WHERE semester_id=:semester AND status='APPLIED'").setParameter("semester",semester.getId()).executeUpdate();
        logs.record(semester.getCode(),snapshot.undoOfId()==null?AUDIT_TYPE:AUDIT_UNDO,snapshot.undoOfId()==null?"课表优化：移动"+candidate.moved()+"项、补入"+candidate.inserted()+"项":"恢复优化前已保存课表",Map.of("version",VERSION,"preparationId",id,"revision",revision,"receipt",receipt,"B",snapshot.baselines().saved(),"W",snapshot.baselines().workbench(),"C",candidate.placements()));
        return receipt;
    }
    private List<String> options(ScheduleSolveOptions o){return o.toConstraintNames();}
    private String json(Object value){try{return mapper.writeValueAsString(value);}catch(Exception e){throw failed();}}
    private static BusinessException failed(){return new BusinessException(5004,"优化结果同步或写后复核失败，已回滚本次操作");}
}
