package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.impl.heuristic.selector.move.factory.MoveListFactory;
import com.icss.backend.modules.schedule.entity.*;
import java.util.*;

/** Phase-cached legal joint destinations; pairs remain independent everywhere else. */
public final class UnboundTheoryLabMoveFactory implements MoveListFactory<TimetableSolution> {
    @Override public List<UnboundTheoryLabMove> createMoveList(TimetableSolution solution) {
        if(solution.getUnboundTheoryLabPreferences().isEmpty()) return List.of();
        var byCourse=new HashMap<Long,Lesson>();
        for(var l:solution.getLessons()) byCourse.put(l.getTeachingTask().getCourse().getId(),l);
        var moves=new ArrayList<UnboundTheoryLabMove>();
        var legality=new LessonTimeslotOverflowMoveFilter();
        for(var pair:solution.getUnboundTheoryLabPreferences()) {
            if(pair.differentDay()) continue;
            var theory=byCourse.get(pair.theoryCourseId());var lab=byCourse.get(pair.labCourseId());
            if(theory==null || lab==null || theory.isPinned() || lab.isPinned()
                    || theory.getBoundLab()!=null || lab.getBoundLab()!=null) continue;
            for(var a:theory.getTimeslotRange()) {
                if(!legality.isLegalStart(theory,a) || TeacherPreferencePeriods.forbidden(theory,a,solution.getTeacherPreferences())) continue;
                for(var b:lab.getTimeslotRange()) {
                    if(!a.getDayOfWeek().equals(b.getDayOfWeek()) || !legality.isLegalStart(lab,b)
                            || TeacherPreferencePeriods.forbidden(lab,b,solution.getTeacherPreferences())) continue;
                    int aEnd=a.getPeriodNumber()+theory.getSpanUnits()-1,bEnd=b.getPeriodNumber()+lab.getSpanUnits()-1;
                    if(a.getPeriodNumber()<=bEnd && b.getPeriodNumber()<=aEnd) continue;
                    moves.add(new UnboundTheoryLabMove(theory,lab,a,b));
                }
            }
        }
        return List.copyOf(moves);
    }
}

