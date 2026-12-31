package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.dto.LessonAssignmentVO;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.util.*;
import java.util.stream.Collectors;

/** Reuse geometry only, under the current facts/ranges/pins; never restore old execution authority. */
public final class TimetableWarmStart {
    private TimetableWarmStart(){}
    public static Optional<TimetableSolution> restore(TimetableSolution current,List<LessonAssignmentVO> assignments) {
        if(assignments==null)return Optional.empty();
        Map<Long,LessonAssignmentVO> saved=new HashMap<>();
        for(var row:assignments)if(row==null || row.getCourseId()==null || saved.put(row.getCourseId(),row)!=null)return Optional.empty();
        var physical=TheoryLabLessonSupport.expand(current.getLessons(),current.getTimeslots());
        if(!saved.keySet().equals(physical.stream().map(l->l.getTeachingTask().getCourse().getId()).collect(Collectors.toSet())))return Optional.empty();
        for(var lesson:physical)if(!matches(lesson,saved.get(lesson.getTeachingTask().getCourse().getId())))return Optional.empty();
        var result=TimetableSearchSupport.copy(current);
        for(var block:result.getLessons()) {
            var row=saved.get(block.getTeachingTask().getCourse().getId());
            var slot=current.getTimeslots().stream().filter(s->Objects.equals(s.getDayOfWeek(),row.getDayOfWeek())
                    && Objects.equals(s.getPeriodNumber(),row.getStartUnit())).findFirst();
            if(slot.isEmpty() || !block.getTimeslotRange().contains(slot.get()))return Optional.empty();
            if(block.isPinned() && !Objects.equals(block.getTimeslot(),slot.get()))return Optional.empty();
            if(block.getBoundLab()!=null) {
                var child=saved.get(block.getBoundLab().getTeachingTask().getCourse().getId());
                if(!Objects.equals(child.getDayOfWeek(),row.getDayOfWeek())
                        || !Objects.equals(child.getStartUnit(),row.getStartUnit()+row.getSpanUnits()))return Optional.empty();
            }
            block.setTimeslot(slot.get());
        }
        try {TheoryLabLessonSupport.validate(TheoryLabLessonSupport.expand(result.getLessons(),result.getTimeslots()),result.getLessons().get(0).getScheduleRules());}
        catch(com.icss.backend.common.exception.BusinessException ignored){return Optional.empty();}
        return Optional.of(result);
    }
    private static boolean matches(Lesson lesson,LessonAssignmentVO row) {
        if(row==null || row.getDayOfWeek()==null || row.getStartUnit()==null || row.getSpanUnits()==null)return false;
        return Objects.equals(lesson.getTeachingTask().getId(),row.getTeachingTaskId())
                && Objects.equals(lesson.getTeacherId(),row.getTeacherId()) && Objects.equals(lesson.getSpanUnits(),row.getSpanUnits())
                && ids(lesson.getClassGroupIds()).equals(ids(row.getClassGroupIds()));
    }
    private static Set<String> ids(String value){return value==null?Set.of():Arrays.stream(value.split(",")).map(String::trim).filter(s->!s.isEmpty()).collect(Collectors.toSet());}
}
