package com.icss.backend.modules.schedule.requirements;

import ai.timefold.solver.core.api.score.stream.*;
import ai.timefold.solver.core.api.score.stream.uni.UniConstraintStream;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.solver.TimetableConstraintProvider;
import com.icss.backend.modules.schedule.solver.TimetableScorePolicy;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

public final class RequirementConstraints {
    private RequirementConstraints() { }
    private static UniConstraintStream<Lesson> lessons(ConstraintFactory f) {
        return f.forEach(Lesson.class).flattenLast(TheoryLabLessonSupport::scoringParts);
    }
    public static List<Constraint> define(ConstraintFactory f) {
        var constraints=new ArrayList<Constraint>();
        constraints.add(f.forEach(RequirementRule.class).filter(r->r.priority()==Priority.MUST)
                .join(lessons(f),Joiners.filtering((r,l)->r.violations(l)>0))
                .penalize(TimetableScorePolicy.hard(1),(r,l)->r.violations(l)).asConstraint("Confirmed requirements hard time"));
        for(int layer:List.of(TimetableScorePolicy.SPECIAL_REQUIREMENTS,TimetableScorePolicy.TEACHER_PREFERENCE,
                TimetableScorePolicy.PREFERENCE,TimetableScorePolicy.QUALITY,TimetableScorePolicy.FRIDAY,TimetableScorePolicy.EVENING)) {
            var weight=TimetableScorePolicy.soft(layer,1);
            constraints.add(f.forEach(RequirementRule.class).filter(r->r.priority()!=Priority.MUST && r.time() && r.level()==layer)
                    .join(lessons(f),Joiners.filtering((r,l)->r.violations(l)>0))
                    .penalize(weight,(r,l)->r.weight()*r.violations(l)).asConstraint("Confirmed time preference "+layer));
            constraints.add(f.forEach(RequirementRule.class).filter(r->r.level()==layer && (r.kind()==Kind.SAME_COURSE_DAY || r.kind()==Kind.CONSECUTIVE))
                    .join(lessons(f),Joiners.filtering((r,l)->r.matches(l)))
                    .join(lessons(f),Joiners.filtering((r,a,b)->a.getId()<b.getId() && RequirementMetrics.pair(r,a,b)))
                    .reward(weight,(r,a,b)->r.weight()*RequirementMetrics.pairUnits(r,a,b)).asConstraint("Confirmed relation preference "+layer));
            constraints.add(f.forEach(RequirementRule.class).filter(r->r.level()==layer && r.kind()==Kind.DAILY_BALANCE)
                    .join(lessons(f),Joiners.filtering((r,l)->r.matches(l)))
                    .join(lessons(f),Joiners.filtering((r,a,b)->a.getId()<b.getId() && RequirementMetrics.pair(r,a,b)))
                    .penalize(weight,(r,a,b)->r.weight()*RequirementMetrics.pairUnits(r,a,b)).asConstraint("Confirmed daily balance "+layer));
            constraints.add(f.forEach(RequirementRule.class).filter(r->r.level()==layer && r.kind()==Kind.INTRA_PART_GAP)
                    .join(lessons(f),Joiners.filtering((r,l)->r.matches(l)))
                    .expand((r,l)->l.getClassGroupIdSet()).flattenLast(ids->ids)
                    .filter(RequirementSet::classApplies)
                    .groupBy((r,l,cls)->r,(r,l,cls)->cls,(r,l,cls)->l.getTimeslot().getDayOfWeek(),
                            ConstraintCollectors.toList((RequirementRule r,Lesson l,Long cls)->l))
                    .penalize(weight,(r,cls,day,group)->r.weight()*TimetableConstraintProvider.classIntraPartGaps(group))
                    .asConstraint("Confirmed intra-part gap "+layer));
        }
        return constraints;
    }
}
