package com.icss.backend.modules.agent.task;

import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import com.icss.backend.modules.schedule.optimization.OptimizationTimetable;
import java.util.*;
import java.util.stream.Collectors;

/** Compare each representation separately. A position match never grants write permission. */
public record TaskReview(boolean stale, boolean applied, List<String> reasons,
                         List<Difference> differences, List<Long> unchangedTargets, List<Long> conflicts) {
    public record Difference(String source,long courseId,String name,String before,String current) {}

    private static Map<Long,String> placements(List<PlacementDTO> values) {
        return OptimizationTimetable.canonical(values).stream().collect(Collectors.groupingBy(
                PlacementDTO::getCourseId,TreeMap::new,Collectors.mapping(
                        p->p.getClassName()+" "+p.getDay()+"第"+p.getStartUnit()+"–"+(p.getStartUnit()+p.getSpan()-1)+"节",
                        Collectors.joining("、"))));
    }
    private static void compare(String source,List<PlacementDTO> expected,List<PlacementDTO> live,
                                Map<Long,String> names,List<Difference> out) {
        var before=placements(expected);
        var after=placements(live);
        var ids=new TreeSet<>(before.keySet());
        ids.addAll(after.keySet());
        for(long id:ids)if(!Objects.equals(before.get(id),after.get(id)))
            out.add(new Difference(source,id,names.getOrDefault(id,"未登记"),before.getOrDefault(id,"待排"),
                    after.getOrDefault(id,"待排")));
    }
    static boolean catalogChanged(List<TaskFact> before,List<TaskFact> now,boolean applied) {
        if(before.size()!=now.size())return true;
        var prior=before.stream().collect(Collectors.toMap(TaskFact::courseId,f->f));
        for(var f:now) {
            var old=prior.get(f.courseId());
            // A first publication creates teaching_task rows for previously unregistered courses.
            if(applied && old!=null && old.taskId()==null && f.taskId()!=null)
                f=new TaskFact(f.courseId(),null,f.name(),f.subjectCode(),f.teachingClass(),f.teacherName(),f.teacherId(),
                        f.campus(),f.bound(),f.defaultSpan(),f.classes(),f.weeks(),f.location(),f.differentDay(),
                        f.publicImportId(),f.publicDay(),f.publicStartUnit(),f.importPositionLocked(),f.taskTimeText(),f.taskHourType());
            if(!f.equals(old))return true;
        }
        return false;
    }
    static TaskReview compare(Snapshot old,Snapshot now,boolean applied,List<PlacementDTO> saved) {
        var changes=new ArrayList<Difference>();
        var reasons=new ArrayList<String>();
        var names=new TreeMap<Long,String>();
        var candidate=old.candidates().get(0);
        var original=old.baselines();
        if(now!=null)now.catalog().forEach(f->names.put(f.courseId(),f.name()));
        old.catalog().forEach(f->names.put(f.courseId(),f.name()));
        compare("已保存课表",applied?candidate.placements():original.saved(),saved,names,changes);
        if(now!=null) {
            compare("实际课节",applied?candidate.placements():original.actual(),now.baselines().actual(),names,changes);
            compare("发布版本",applied?candidate.placements():original.published(),now.baselines().published(),names,changes);
            if(!old.rules().equals(now.rules()) || !old.currentRules().equals(now.currentRules()))reasons.add("排课规则");
            if(catalogChanged(old.catalog(),now.catalog(),applied))reasons.add("课程或教学任务登记");
            if(!new HashSet<>(old.preferences()).equals(new HashSet<>(now.preferences())))reasons.add("教师偏好");
            if(!new HashSet<>(old.slots()).equals(new HashSet<>(now.slots())))reasons.add("时间槽");
            if(!Objects.equals(old.history(),now.history()))reasons.add("历史课表参照");
        } else reasons.add("当前数据无法构建完整试排快照，仅核对已保存位置");
        if(reasons.isEmpty() && changes.isEmpty())reasons.add("正式版本或其他排课输入发生变化");
        var affected=new TreeSet<Long>();
        for(var group:List.of(candidate.formalChanges(),candidate.actualSynchronization(),candidate.publishedSynchronization()))
            group.forEach(c->affected.add(c.courseId()));
        var conflictIds=changes.stream().map(Difference::courseId).collect(Collectors.toSet());
        return new TaskReview(true,applied,reasons,changes,
                affected.stream().filter(id->!conflictIds.contains(id)).toList(),
                affected.stream().filter(conflictIds::contains).toList());
    }
}
