package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import java.time.Duration;
import java.util.*;

/** Optional construction shortcut only: restore every soft pair to independent entities before search. */
final class UnboundTheoryLabSeeder {
    TimetableSolution seed(TimetableSolution source,Duration budget) {
        if(source.getUnboundTheoryLabPreferences().isEmpty()) return null;
        var originals=new LinkedHashMap<Long,Lesson>();
        source.getLessons().forEach(l -> originals.put(l.getTeachingTask().getCourse().getId(),l));
        var blocks=new LinkedHashMap<Long,Lesson>();
        originals.forEach((id,l) -> blocks.put(id,LessonGenerator.copyOf(l)));
        var softGroups=new HashMap<Long,Long>();
        for(var pair:source.getUnboundTheoryLabPreferences()) {
            if(pair.differentDay()) continue;
            var theory=originals.get(pair.theoryCourseId());var lab=originals.get(pair.labCourseId());
            if(theory==null || lab==null || theory.isPinned() || lab.isPinned()) continue;
            Lesson block=group(theory,lab,source);
            Long root=pair.theoryCourseId(),child=pair.labCourseId();
            if(block==null) {block=group(lab,theory,source);root=pair.labCourseId();child=pair.theoryCourseId();}
            if(block!=null) {blocks.put(root,block);blocks.remove(child);softGroups.put(root,child);}
        }
        if(softGroups.isEmpty()) return null;
        // Keep this optional structural seed stable across lower-priority checkbox choices.
        // The ordinary seed still honors class-load ordering; restore every priority before search.
        blocks.values().forEach(l -> l.setClassLoadPriority(0));
        var temporary=solution(source,new ArrayList<>(blocks.values()));
        if(!new DaytimeFeasibilitySeeder().seed(temporary,budget)) return null;
        var restored=new HashMap<Long,Lesson>();
        for(var block:temporary.getLessons()) {
            Long rootId=block.getTeachingTask().getCourse().getId();
            if(!softGroups.containsKey(rootId)) {
                var copy=LessonGenerator.copyOf(block);copy.setClassLoadPriority(originals.get(rootId).getClassLoadPriority());
                restored.put(rootId,copy);continue;
            }
            Long childId=softGroups.get(rootId);
            var root=LessonGenerator.copyOf(originals.get(rootId));var child=LessonGenerator.copyOf(originals.get(childId));
            root.setTimeslot(block.getTimeslot());
            int childStart=block.getTimeslot().getPeriodNumber()+root.getSpanUnits();
            child.setTimeslot(source.getTimeslots().stream().filter(t -> t.getDayOfWeek().equals(block.getTimeslot().getDayOfWeek())
                    && t.getPeriodNumber()==childStart).findFirst().orElseThrow());
            restored.put(rootId,root);restored.put(childId,child);
        }
        return solution(source,source.getLessons().stream().map(l -> restored.get(l.getTeachingTask().getCourse().getId())).toList());
    }

    private Lesson group(Lesson first,Lesson second,TimetableSolution source) {
        int total=first.getSpanUnits()+second.getSpanUnits();
        var starts=new ArrayList<Timeslot>();
        for(var a:first.getTimeslotRange()) {
            int next=a.getPeriodNumber()+first.getSpanUnits(),end=a.getPeriodNumber()+total-1;
            if(!first.getScheduleRules().isLegalStart(a.getPeriodNumber(),total)
                    || first.getScheduleRules().partOf(a.getPeriodNumber())!=first.getScheduleRules().partOf(end)
                    || TeacherPreferencePeriods.forbidden(first,a,source.getTeacherPreferences())) continue;
            var b=second.getTimeslotRange().stream().filter(t->t.getDayOfWeek().equals(a.getDayOfWeek()) && t.getPeriodNumber()==next).findFirst();
            if(b.isPresent() && !TeacherPreferencePeriods.forbidden(second,b.get(),source.getTeacherPreferences())) starts.add(a);
        }
        if(starts.isEmpty()) return null;
        var block=LessonGenerator.copyOf(first);block.setBoundLab(LessonGenerator.copyOf(second));
        block.setSpanUnits(total);block.setTimeslotRange(List.copyOf(starts));block.setTimeslot(null);
        return block;
    }

    private TimetableSolution solution(TimetableSolution source,List<Lesson> lessons) {
        var copy=new TimetableSolution(source.getTimeslots(),source.getTeachers(),source.getTeacherPreferences(),
                source.getHistoricalPreferences(),source.getSolveOptions(),lessons);
        copy.setConstraintWeightOverrides(source.getConstraintWeightOverrides());return copy;
    }
}

