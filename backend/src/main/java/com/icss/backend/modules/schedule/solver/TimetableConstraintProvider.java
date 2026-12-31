package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.stream.Constraint;
import ai.timefold.solver.core.api.score.stream.ConstraintFactory;
import ai.timefold.solver.core.api.score.stream.ConstraintCollectors;
import ai.timefold.solver.core.api.score.stream.ConstraintProvider;
import ai.timefold.solver.core.api.score.stream.Joiners;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.util.TimetableIdentity;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import ai.timefold.solver.core.api.score.stream.uni.UniConstraintStream;
import java.util.Collections;
import java.util.Set;
import java.util.List;

public class TimetableConstraintProvider implements ConstraintProvider {

    private UniConstraintStream<Lesson> lessons(ConstraintFactory factory) {
        return factory.forEach(Lesson.class).flattenLast(TheoryLabLessonSupport::scoringParts);
    }

    @Override
    public Constraint[] defineConstraints(ConstraintFactory factory) {
        var constraints = new java.util.ArrayList<>(java.util.Arrays.asList(new Constraint[] {
                teacherConflict(factory),
                publicCourseFixedPosition(factory),
                preserveImportedPosition(factory),
                classConflict(factory),
                theoryLabDifferentDay(factory),
                preferNoClassOverlap(factory),
                minimizeEveningLessons(factory),
                balanceClassDailyLoad(factory),
                minimizeClassIntraPartGaps(factory),
                minimizeClassLeadingSinglePeriodGaps(factory),
                minimizeClassSinglePeriodGaps(factory),
                avoidTeacherCrossCampusDay(factory),
                preferUnboundTheoryLabConsecutive(factory),
                preferUnboundTheoryLabSameDay(factory),
                preferUnboundTheoryFirst(factory),
                balanceWeeklyLoad(factory),
                preferTeacherCourseAdjacentDays(factory),
                teacherForbiddenSlot(factory),
                teacherPreferenceHit(factory),
                teacherPreferenceMiss(factory),
                sameCourseSameDay(factory),
                preferConsecutiveLessons(factory),
                avoidFridayAfternoon(factory),
                matchHistoricalClassCourseTime(factory),
                matchHistoricalClassTime(factory),
                matchHistoricalTeacherTime(factory),
                matchHistoricalCourseTime(factory),
                matchHistoricalSameDay(factory),
                lessonOverflow(factory),
                lessonCrossesPeriod(factory)
        }));
        constraints.addAll(com.icss.backend.modules.schedule.requirements.RequirementConstraints.define(factory));
        return constraints.toArray(Constraint[]::new);
    }

    private Constraint theoryLabDifferentDay(ConstraintFactory factory) {
        return factory.forEach(UnboundTheoryLabPreference.class).filter(UnboundTheoryLabPreference::differentDay)
                .join(lessons(factory), Joiners.equal(UnboundTheoryLabPreference::theoryCourseId, this::lessonCourseId))
                .join(lessons(factory), Joiners.equal((pair, theory) -> pair.labCourseId(), this::lessonCourseId))
                .filter((pair, theory, lab) -> theory.getTimeslot().getDayOfWeek().equals(lab.getTimeslot().getDayOfWeek()))
                .penalize(TimetableScorePolicy.hard(1)).asConstraint("Theory lab different day");
    }

    private Constraint teacherConflict(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTimeslot() != null && lesson.getTeacherId() != null)
                .join(
                        lessons(factory)
                                .filter(lesson -> lesson.getTimeslot() != null
                                        && lesson.getTeacherId() != null),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek()),
                        Joiners.equal(Lesson::getTeacherId))
                .filter((l1, l2) -> l1.getId() < l2.getId() && periodsOverlap(l1, l2)
                        && !disjointPublicWeeks(l1, l2))
                .penalize(TimetableScorePolicy.hard(1))
                .asConstraint("Teacher conflict");
    }

    private Constraint publicCourseFixedPosition(ConstraintFactory factory) {
        return lessons(factory).filter(lesson -> lesson.getTeachingTask()!=null && lesson.getTeachingTask().getCourse()!=null
                && lesson.getTeachingTask().getCourse().isImportedCourse() && lesson.getTeachingTask().getCourse().getPublicDay()!=null
                && lesson.getTeachingTask().getCourse().isImportPositionLocked()).filter(lesson -> {
            var course=lesson.getTeachingTask().getCourse();
            return !java.util.Objects.equals(lesson.getTimeslot().getDayOfWeek(),course.getPublicDay())
                    || !java.util.Objects.equals(lesson.getTimeslot().getPeriodNumber(),course.getPublicStartUnit())
                    || !java.util.Objects.equals(lesson.getSpanUnits(),course.getDefaultLessonCount());
        }).penalize(TimetableScorePolicy.hard(1)).asConstraint("Public course fixed position");
    }

    private Constraint preserveImportedPosition(ConstraintFactory factory) {
        return lessons(factory).filter(lesson -> lesson.getImportedBaselineDay()!=null && lesson.getImportedBaselineStart()!=null
                && (!java.util.Objects.equals(lesson.getTimeslot().getDayOfWeek(),lesson.getImportedBaselineDay())
                    || !java.util.Objects.equals(lesson.getTimeslot().getPeriodNumber(),lesson.getImportedBaselineStart())))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.IMPORTED_POSITION,1)).asConstraint("Preserve imported task position");
    }

    private Constraint classConflict(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTimeslot() != null)
                .join(
                        lessons(factory)
                                .filter(lesson -> lesson.getTimeslot() != null),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek()))
                .filter((l1, l2) -> l1.getId() < l2.getId()
                        && periodsOverlap(l1, l2)
                        && shareClassGroup(l1, l2)
                        && !disjointPublicWeeks(l1, l2)
                        && !(publicCourse(l1) && publicCourse(l2))
                        && !Boolean.TRUE.equals(l1.getScheduleRules().allowCourseOverlap()))
                .penalize(TimetableScorePolicy.hard(1))
                .asConstraint("Class conflict");
    }

    private Constraint lessonOverflow(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTimeslot() != null
                        && lesson.getEndPeriod() != null
                        && lesson.getEndPeriod() > lesson.getScheduleRules().totalPeriods())
                .penalize(TimetableScorePolicy.hard(1))
                .asConstraint("Lesson overflow");
    }

    private boolean publicCourse(Lesson lesson) {
        return lesson.getTeachingTask() != null && lesson.getTeachingTask().getCourse() != null
                && com.icss.backend.modules.course.util.PublicCourseSupport.hasPublicPosition(lesson.getTeachingTask().getCourse());
    }
    private boolean disjointPublicWeeks(Lesson left, Lesson right) {
        return left.getTeachingTask()!=null && right.getTeachingTask()!=null && com.icss.backend.modules.course.util.PublicCourseSupport
                .disjointPublicWeeks(left.getTeachingTask().getCourse(), right.getTeachingTask().getCourse());
    }

    private Constraint preferNoClassOverlap(ConstraintFactory factory) {
        return lessons(factory).join(lessons(factory), Joiners.lessThan(Lesson::getId),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek()))
                .filter((left, right) -> Boolean.TRUE.equals(left.getScheduleRules().allowCourseOverlap())
                        && periodsOverlap(left, right) && shareClassGroup(left, right) && !disjointPublicWeeks(left, right)
                        && !(publicCourse(left) && publicCourse(right)))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.OVERLAP, 1), (left, right) -> sharedClassCount(left, right)
                        * (Math.min(left.getEndPeriod(), right.getEndPeriod())
                            - Math.max(left.getTimeslot().getPeriodNumber(), right.getTimeslot().getPeriodNumber()) + 1))
                .asConstraint("Prefer no class overlap");
    }

    private Constraint balanceClassDailyLoad(ConstraintFactory factory) {
        // Pairwise products minimize squared daily hours for each class, including empty days.
        // Balance stays below teacher and course preferences in the user's priority order.
        return lessons(factory).join(lessons(factory), Joiners.lessThan(Lesson::getId),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek()))
                .filter(this::shareClassGroup)
                .penalize(TimetableScorePolicy.classDailyLoadWeight(), (left, right) ->
                        left.getRequirements().ordinarySharedClasses(com.icss.backend.modules.schedule.requirements.RequirementRule.Kind.DAILY_BALANCE,left,right)
                        * left.getSpanUnits() * right.getSpanUnits())
                .asConstraint("Balance class daily load");
    }

    private Constraint minimizeEveningLessons(ConstraintFactory factory) {
        // Evening use is the final tie breaker, after the other soft objectives.
        return lessons(factory)
                .filter(lesson -> lesson.getEndPeriod() >= lesson.getScheduleRules().firstPeriod("晚上"))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.EVENING, 1), lesson -> lesson.getRequirements().ordinaryTimeUnits(lesson,false))
                .asConstraint("Minimize evening lessons");
    }

    private Constraint minimizeClassIntraPartGaps(ConstraintFactory factory) {
        return lessons(factory)
                .expand(Lesson::getClassGroupIdSet).flattenLast(ids -> ids)
                .groupBy((lesson, classId) -> classId,
                        (lesson, classId) -> lesson.getTimeslot().getDayOfWeek(),
                        ConstraintCollectors.toList((Lesson lesson, Long classId) -> lesson))
                .penalize(TimetableScorePolicy.intraPartGapWeight(),
                        (classId, day, lessons) -> ordinaryClassIntraPartGaps(classId,lessons))
                .asConstraint("Minimize class intra-part gaps");
    }

    private Constraint minimizeClassLeadingSinglePeriodGaps(ConstraintFactory factory) {
        return lessons(factory)
                .expand(Lesson::getClassGroupIdSet).flattenLast(ids -> ids)
                .groupBy((lesson, classId) -> classId,
                        (lesson, classId) -> lesson.getTimeslot().getDayOfWeek(),
                        ConstraintCollectors.toList((Lesson lesson, Long classId) -> lesson))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.LEADING_SINGLE_PERIOD_GAP, 1),
                        (classId, day, lessons) -> classLeadingSinglePeriodGaps(lessons))
                .asConstraint("Avoid class leading single-period gaps");
    }

    private Constraint minimizeClassSinglePeriodGaps(ConstraintFactory factory) {
        return lessons(factory)
                .expand(Lesson::getClassGroupIdSet).flattenLast(ids -> ids)
                .groupBy((lesson, classId) -> classId,
                        (lesson, classId) -> lesson.getTimeslot().getDayOfWeek(),
                        ConstraintCollectors.toList((Lesson lesson, Long classId) -> lesson))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.SINGLE_PERIOD_GAP, 1),
                        (classId, day, lessons) -> classSinglePeriodGaps(lessons))
                .asConstraint("Avoid class single-period gaps");
    }

    private Constraint avoidTeacherCrossCampusDay(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTeacherId() != null && campus(lesson) != null)
                .groupBy(Lesson::getTeacherId, lesson -> lesson.getTimeslot().getDayOfWeek(),
                        ConstraintCollectors.countDistinct(TimetableConstraintProvider::campus))
                .filter((teacherId, day, campuses) -> campuses > 1)
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.TEACHER_CAMPUS, 1),
                        (teacherId, day, campuses) -> campuses - 1)
                .asConstraint("Avoid teacher cross-campus day");
    }

    public static String campus(Lesson lesson) {
        if (lesson.getTeachingTask() == null || lesson.getTeachingTask().getCourse() == null) return null;
        String campus = lesson.getTeachingTask().getCourse().getCampus();
        return "下沙".equals(campus) || "仓前".equals(campus) ? campus : null;
    }

    private Constraint preferUnboundTheoryLabConsecutive(ConstraintFactory factory) {
        return factory.forEach(UnboundTheoryLabPreference.class).filter(pair -> !pair.differentDay())
                .join(lessons(factory),Joiners.equal(UnboundTheoryLabPreference::theoryCourseId,this::lessonCourseId))
                .join(lessons(factory),Joiners.equal((pair,theory) -> pair.labCourseId(),this::lessonCourseId))
                .filter((pair,theory,lab) -> unboundConsecutive(theory,lab))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.UNBOUND_CONSECUTIVE, 1))
                .asConstraint("Prefer unbound theory lab consecutive");
    }

    private Constraint preferUnboundTheoryLabSameDay(ConstraintFactory factory) {
        return factory.forEach(UnboundTheoryLabPreference.class).filter(pair -> !pair.differentDay())
                .join(lessons(factory),Joiners.equal(UnboundTheoryLabPreference::theoryCourseId,this::lessonCourseId))
                .join(lessons(factory),Joiners.equal((pair,theory) -> pair.labCourseId(),this::lessonCourseId))
                .filter((pair,theory,lab) -> theory.getTimeslot().getDayOfWeek().equals(lab.getTimeslot().getDayOfWeek()))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.UNBOUND_SAME_DAY, 1))
                .asConstraint("Prefer unbound theory lab same day");
    }

    private Long lessonCourseId(Lesson lesson) {
        return lesson.getTeachingTask() == null || lesson.getTeachingTask().getCourse() == null
                ? null : lesson.getTeachingTask().getCourse().getId();
    }

    private Constraint preferUnboundTheoryFirst(ConstraintFactory factory) {
        return factory.forEach(UnboundTheoryLabPreference.class).filter(pair -> !pair.differentDay())
                .join(lessons(factory),Joiners.equal(UnboundTheoryLabPreference::theoryCourseId,this::lessonCourseId))
                .join(lessons(factory),Joiners.equal((pair,theory) -> pair.labCourseId(),this::lessonCourseId))
                .filter((pair,theory,lab) -> theory.getTimeslot().getDayOfWeek() < lab.getTimeslot().getDayOfWeek()
                        || theory.getTimeslot().getDayOfWeek().equals(lab.getTimeslot().getDayOfWeek())
                        && theory.getEndPeriod() < lab.getTimeslot().getPeriodNumber())
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.UNBOUND_THEORY_FIRST, 1))
                .asConstraint("Prefer unbound theory before lab");
    }

    static boolean unboundConsecutive(Lesson theory,Lesson lab) {
        if (!theory.getTimeslot().getDayOfWeek().equals(lab.getTimeslot().getDayOfWeek())) return false;
        int first = Math.min(theory.getTimeslot().getPeriodNumber(),lab.getTimeslot().getPeriodNumber());
        int last = Math.max(theory.getEndPeriod(),lab.getEndPeriod());
        return (theory.getEndPeriod()+1 == lab.getTimeslot().getPeriodNumber()
                    || lab.getEndPeriod()+1 == theory.getTimeslot().getPeriodNumber())
                && theory.getScheduleRules().partOf(first) == theory.getScheduleRules().partOf(last);
    }

    public static int classIntraPartGaps(List<Lesson> lessons) { return classGapCounts(lessons).units(); }
    private static int ordinaryClassIntraPartGaps(Long classId, List<Lesson> lessons) {
        var gaps=new java.util.HashSet<>(classGapCounts(lessons).periods());
        if(lessons.isEmpty())return 0;
        for(var rule:lessons.get(0).getRequirements().rules()) {
            if(rule.kind()!=com.icss.backend.modules.schedule.requirements.RequirementRule.Kind.INTRA_PART_GAP
                    || !com.icss.backend.modules.schedule.requirements.RequirementSet.classApplies(rule,lessons.get(0),classId))continue;
            gaps.removeAll(classGapCounts(lessons.stream().filter(rule::matches).toList()).periods());
        }
        return gaps.size();
    }
    static int classSinglePeriodGaps(List<Lesson> lessons) { var counts=classGapCounts(lessons); return counts.singles()-counts.leading(); }
    static int classLeadingSinglePeriodGaps(List<Lesson> lessons) { return classGapCounts(lessons).leading(); }
    private record GapCounts(int units,int singles,int leading,Set<Integer> periods) { }

    private static GapCounts classGapCounts(List<Lesson> lessons) {
        if (lessons.isEmpty()) return new GapCounts(0,0,0,Set.of());
        var rules=lessons.get(0).getScheduleRules();
        int occupied=0;
        for (Lesson lesson:lessons) {
            for (int period=lesson.getTimeslot().getPeriodNumber();period<=Math.min(lesson.getEndPeriod(),rules.totalPeriods());period++) {
                occupied |= 1 << period;
            }
        }
        int gaps=0,singles=0,leading=0;
        var gapPeriods=new java.util.HashSet<Integer>();
        int[] boundaries={1,rules.firstPeriod("下午"),rules.firstPeriod("晚上"),rules.totalPeriods()+1};
        for (int part=0;part<3;part++) {
            int firstPeriod = boundaries[part];
            int previous=-1;
            for(int period=firstPeriod;period<boundaries[part+1];period++) {
                if((occupied & (1 << period))!=0) {
                    if(previous>=0) {
                        int length=period-previous-1;
                        gaps+=length;
                        for(int gap=previous+1;gap<period;gap++)gapPeriods.add(gap);
                        if(length==1) singles++;
                    } else if (period == firstPeriod + 1) {
                        // Only exactly one leading empty period is discouraged; later starts remain allowed.
                        singles++; leading++;
                    }
                    previous=period;
                }
            }
        }
        return new GapCounts(gaps,singles,leading,Set.copyOf(gapPeriods));
    }

    private Constraint balanceWeeklyLoad(ConstraintFactory factory) {
        return lessons(factory)
                .groupBy(lesson -> lesson.getTimeslot().getDayOfWeek(), ConstraintCollectors.sum(Lesson::getSpanUnits))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY, TimetableScorePolicy.WEEKLY_LOAD_WEIGHT), (day, units) -> units * units)
                .asConstraint("Balance weekly load");
    }

    private Constraint preferTeacherCourseAdjacentDays(ConstraintFactory factory) {
        return factory.forEach(ScheduleSolveOptions.class)
                .filter(ScheduleSolveOptions::isPreferTeacherCourseAdjacentDaysEnabled)
                .join(lessons(factory).filter(l -> l.getTeacherId() != null && l.getTimeslot() != null))
                .groupBy((options, lesson) -> lesson.getTeacherId(),
                        ConstraintCollectors.toList((options, lesson) -> lesson))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE,
                                TimetableScorePolicy.TEACHER_COURSE_ADJACENT_DAYS_WEIGHT),
                        (teacher, lessons) -> TeacherCourseDayPreference.penaltyUnits(lessons))
                .asConstraint(TeacherCourseDayPreference.CONSTRAINT);
    }

    private Constraint lessonCrossesPeriod(ConstraintFactory factory) {
        return factory.forEach(Lesson.class)
                .filter(lesson -> lesson.getTimeslot() != null && lesson.getEndPeriod() != null
                        && (lesson.getBoundLab() != null || !Boolean.TRUE.equals(lesson.getScheduleRules().allowCrossPeriod()))
                        && lesson.getScheduleRules().partOf(lesson.getTimeslot().getPeriodNumber())
                        != lesson.getScheduleRules().partOf(lesson.getEndPeriod()))
                .penalize(TimetableScorePolicy.hard(1))
                .asConstraint("Lesson crosses period");
    }

    private Constraint teacherForbiddenSlot(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTimeslot() != null && lesson.getTeacherId() != null)
                .join(TeacherPreference.class,
                        Joiners.equal(Lesson::getTeacherId, this::teacherIdOf),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek(), TeacherPreference::getDayOfWeek))
                .filter((lesson, preference) -> teacherIdOf(preference) != null
                        && preference.getPreferenceLevel() != null
                        && preference.getPreferenceLevel() < 0
                        && periodsOverlap(lesson, preference))
                .penalize(TimetableScorePolicy.hard(1))
                .asConstraint("Teacher forbidden slot");
    }

    private Constraint teacherPreferenceHit(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTimeslot() != null && lesson.getTeacherId() != null)
                .join(TeacherPreference.class,
                        Joiners.equal(Lesson::getTeacherId, this::teacherIdOf),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek(), TeacherPreference::getDayOfWeek),
                        Joiners.filtering((lesson, preference) -> preference.getPreferenceLevel() != null
                                && preference.getPreferenceLevel() > 0
                                && periodsOverlap(lesson, preference)
                                && !lesson.getRequirements().suppressTeacher(lesson,preference)))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.TEACHER_PREFERENCE, 1), (lesson, preference) -> preference.getPreferenceLevel())
                .asConstraint("Teacher preferred slot");
    }

    private Constraint teacherPreferenceMiss(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.getTimeslot() != null && lesson.getTeacherId() != null)
                .ifExists(TeacherPreference.class,
                        Joiners.equal(Lesson::getTeacherId, this::teacherIdOf),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek(),
                                TeacherPreference::getDayOfWeek),
                        Joiners.filtering((lesson, preference) -> preference.getPreferenceLevel() != null
                                && preference.getPreferenceLevel() > 0
                                && !lesson.getRequirements().suppressTeacher(lesson,preference)))
                .ifNotExists(TeacherPreference.class,
                        Joiners.equal(Lesson::getTeacherId, this::teacherIdOf),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek(),
                                TeacherPreference::getDayOfWeek),
                        Joiners.filtering((lesson, preference) -> preference.getPreferenceLevel() != null
                                && preference.getPreferenceLevel() > 0
                                && !lesson.getRequirements().suppressTeacher(lesson,preference)
                                && periodsOverlap(lesson, preference)))
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.TEACHER_PREFERENCE, 1), (lesson) -> 1)
                .asConstraint("Teacher preference miss");
    }

    private Constraint sameCourseSameDay(ConstraintFactory factory) {
        return lessons(factory).join(lessons(factory), Joiners.lessThan(Lesson::getId),
                        Joiners.equal(TimetableConstraintProvider::lessonCourseName))
                .filter((l1, l2) -> l1.isSameCourseSameDayEnabled()
                        && l2.isSameCourseSameDayEnabled()
                        && !l1.getRequirements().covers(com.icss.backend.modules.schedule.requirements.RequirementRule.Kind.SAME_COURSE_DAY,l1,l2)
                        && hasText(lessonCourseName(l1))
                        && l1.getTimeslot() != null
                        && l2.getTimeslot() != null
                        && l1.getTimeslot().getDayOfWeek().equals(l2.getTimeslot().getDayOfWeek()))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE, TimetableScorePolicy.SAME_COURSE_DAY_WEIGHT))
                .asConstraint("Same course same day");
    }

    private Constraint preferConsecutiveLessons(ConstraintFactory factory) {
        return lessons(factory).join(lessons(factory), Joiners.lessThan(Lesson::getId),
                        Joiners.equal(TimetableConstraintProvider::lessonCourseName), Joiners.equal(Lesson::getTeacherId))
                .filter((l1, l2) -> l1.isPreferConsecutiveLessonsEnabled()
                        && l2.isPreferConsecutiveLessonsEnabled()
                        && !l1.getRequirements().covers(com.icss.backend.modules.schedule.requirements.RequirementRule.Kind.CONSECUTIVE,l1,l2)
                        && hasText(lessonCourseName(l1)) && l1.getTeacherId() != null
                        && l1.getTimeslot() != null
                        && l2.getTimeslot() != null
                        && l1.getTimeslot().getDayOfWeek().equals(l2.getTimeslot().getDayOfWeek())
                        && areConsecutive(l1, l2))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE, TimetableScorePolicy.CONSECUTIVE_WEIGHT))
                .asConstraint("Prefer consecutive lessons");
    }

    private Constraint avoidFridayAfternoon(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.isAvoidFridayAfternoonEnabled()
                        && fridayAfternoonUnits(lesson) > 0)
                .penalize(TimetableScorePolicy.soft(TimetableScorePolicy.FRIDAY, 1), this::fridayAfternoonUnits)
                .asConstraint("Avoid Friday afternoon");
    }

    private int fridayAfternoonUnits(Lesson lesson) {
        if (lesson.getTimeslot() == null || !Integer.valueOf(5).equals(lesson.getTimeslot().getDayOfWeek())) return 0;
        // Retain the old-snapshot interpretation; new snapshots count only the actual afternoon intersection.
        if (lesson.getScheduleRules().version() < 0) {
            if(lesson.getTimeslot().getPeriodNumber()<6)return 0;
            int units=0;
            for(int period=lesson.getTimeslot().getPeriodNumber();period<=lesson.getEndPeriod();period++)
                if(!lesson.getRequirements().coversTime(lesson,Set.of(com.icss.backend.modules.schedule.requirements.RequirementRule.cell(5,period)),
                        com.icss.backend.modules.schedule.requirements.RequirementRule.Direction.AVOID))units++;
            return units;
        }
        if (!lesson.getRequirements().rules().isEmpty()) return lesson.getRequirements().ordinaryTimeUnits(lesson,true);
        return Math.max(0, Math.min(lesson.getEndPeriod(), lesson.getScheduleRules().firstPeriod("晚上") - 1)
                - Math.max(lesson.getTimeslot().getPeriodNumber(), lesson.getScheduleRules().firstPeriod("下午")) + 1);
    }

    private Constraint matchHistoricalClassCourseTime(ConstraintFactory factory) {
        return bestHistoricalTime(factory, HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME,
                "Match historical class course time");
    }

    private Constraint matchHistoricalClassTime(ConstraintFactory factory) {
        return bestHistoricalTime(factory, HistoricalTimetablePreference.TYPE_CLASS_TIME,
                "Match historical class time");
    }

    private Constraint matchHistoricalTeacherTime(ConstraintFactory factory) {
        return bestHistoricalTime(factory, HistoricalTimetablePreference.TYPE_TEACHER_TIME,
                "Match historical teacher time");
    }

    private Constraint matchHistoricalCourseTime(ConstraintFactory factory) {
        return bestHistoricalTime(factory, HistoricalTimetablePreference.TYPE_COURSE_TIME,
                "Match historical course time");
    }

    private Constraint bestHistoricalTime(ConstraintFactory factory, String type, String name) {
        return lessons(factory)
                .filter(Lesson::isMatchHistoricalTimetableEnabled)
                .join(HistoricalTimetablePreference.class,
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek(), HistoricalTimetablePreference::getDayOfWeek),
                        Joiners.equal(lesson -> lesson.getTimeslot().getPeriodNumber(), HistoricalTimetablePreference::getStartUnit),
                        Joiners.equal(Lesson::getSpanUnits, HistoricalTimetablePreference::getSpanUnits),
                        Joiners.filtering((lesson, preference) -> type.equals(preference.getType())
                                && historicalPoints(lesson, preference) > 0))
                .ifNotExists(HistoricalTimetablePreference.class,
                        Joiners.equal((lesson, preference) -> lesson.getTimeslot().getDayOfWeek(), HistoricalTimetablePreference::getDayOfWeek),
                        Joiners.equal((lesson, preference) -> lesson.getTimeslot().getPeriodNumber(), HistoricalTimetablePreference::getStartUnit),
                        Joiners.equal((lesson, preference) -> lesson.getSpanUnits(), HistoricalTimetablePreference::getSpanUnits),
                        Joiners.filtering((lesson, preference, other) -> {
                            int current = historicalPoints(lesson, preference), alternative = historicalPoints(lesson, other);
                            return alternative > current || (alternative == current
                                    && historicalMultiplier(other.getType()) > historicalMultiplier(preference.getType()));
                        }))
                // Identical facts and multiple shared classes must not reward the same lesson twice.
                .groupBy((lesson, preference) -> lesson,
                        ConstraintCollectors.max((Lesson lesson, HistoricalTimetablePreference preference) -> historicalPoints(lesson, preference)))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.PREFERENCE, 1), (lesson, points) -> points)
                .asConstraint(name);
    }

    private Constraint matchHistoricalSameDay(ConstraintFactory factory) {
        return lessons(factory)
                .filter(lesson -> lesson.isMatchHistoricalTimetableEnabled() && hasText(lessonTeacherName(lesson)))
                .join(HistoricalTimetablePreference.class,
                        Joiners.equal(this::lessonTeacherName, HistoricalTimetablePreference::getTeacherName),
                        Joiners.equal(lesson -> lesson.getTimeslot().getDayOfWeek(), HistoricalTimetablePreference::getDayOfWeek),
                        Joiners.filtering((lesson, preference) -> HistoricalTimetablePreference.TYPE_TEACHER_TIME.equals(preference.getType())))
                .ifNotExists(HistoricalTimetablePreference.class,
                        Joiners.equal((lesson, preference) -> lesson.getTimeslot().getDayOfWeek(), HistoricalTimetablePreference::getDayOfWeek),
                        Joiners.equal((lesson, preference) -> lesson.getTimeslot().getPeriodNumber(), HistoricalTimetablePreference::getStartUnit),
                        Joiners.equal((lesson, preference) -> lesson.getSpanUnits(), HistoricalTimetablePreference::getSpanUnits),
                        Joiners.filtering((lesson, preference, other) -> historicalPoints(lesson, other) > 0))
                .groupBy((lesson, preference) -> lesson,
                        ConstraintCollectors.max((Lesson lesson, HistoricalTimetablePreference preference) -> preference.getWeight()))
                .reward(TimetableScorePolicy.soft(TimetableScorePolicy.QUALITY, 1), (lesson, weight) -> weight)
                .asConstraint("Match historical same day");
    }

    private int historicalPoints(Lesson lesson, HistoricalTimetablePreference preference) {
        boolean matches = switch (preference.getType()) {
            case HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME -> classGroupMatches(lesson, preference)
                    && hasText(lessonCourseName(lesson)) && lessonCourseName(lesson).equals(preference.getCourseName());
            case HistoricalTimetablePreference.TYPE_CLASS_TIME -> classGroupMatches(lesson, preference);
            case HistoricalTimetablePreference.TYPE_TEACHER_TIME -> hasText(lessonTeacherName(lesson))
                    && lessonTeacherName(lesson).equals(preference.getTeacherName());
            case HistoricalTimetablePreference.TYPE_COURSE_TIME -> hasText(lessonCourseName(lesson))
                    && lessonCourseName(lesson).equals(preference.getCourseName());
            default -> false;
        };
        return matches ? preference.getWeight() * historicalMultiplier(preference.getType()) : 0;
    }

    private int historicalMultiplier(String type) {
        return switch (type) {
            case HistoricalTimetablePreference.TYPE_CLASS_COURSE_TIME -> 8;
            case HistoricalTimetablePreference.TYPE_CLASS_TIME -> 4;
            case HistoricalTimetablePreference.TYPE_TEACHER_TIME -> 3;
            case HistoricalTimetablePreference.TYPE_COURSE_TIME -> 2;
            default -> 0;
        };
    }

    private boolean periodsOverlap(Lesson a, Lesson b) {
        int aStart = a.getTimeslot().getPeriodNumber();
        int aEnd = aStart + a.getSpanUnits() - 1;
        int bStart = b.getTimeslot().getPeriodNumber();
        int bEnd = bStart + b.getSpanUnits() - 1;
        return !(aEnd < bStart || bEnd < aStart);
    }

    private boolean shareClassGroup(Lesson a, Lesson b) {
        Set<Long> aIds = a.getClassGroupIdSet();
        Set<Long> bIds = b.getClassGroupIdSet();
        return !Collections.disjoint(aIds, bIds);
    }

    private int sharedClassCount(Lesson left, Lesson right) {
        Set<Long> rightIds = right.getClassGroupIdSet();
        return (int) left.getClassGroupIdSet().stream().filter(rightIds::contains).count();
    }

    private boolean periodsOverlap(Lesson lesson, TeacherPreference preference) {
        int[] preferredRange = parsePeriodRange(preference.getPeriodLabel());
        if (preferredRange == null || lesson.getTimeslot() == null) {
            return false;
        }
        int lessonStart = lesson.getTimeslot().getPeriodNumber();
        int lessonEnd = lessonStart + lesson.getSpanUnits() - 1;
        return !(lessonEnd < preferredRange[0] || preferredRange[1] < lessonStart);
    }

    private int[] parsePeriodRange(String periodLabel) {
        return TeacherPreferencePeriods.parse(periodLabel);
    }

    private boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private Long teacherIdOf(TeacherPreference preference) {
        return preference != null && preference.getTeacher() != null
                ? preference.getTeacher().getId() : null;
    }

    public static boolean areConsecutive(Lesson a, Lesson b) {
        int aStart = a.getTimeslot().getPeriodNumber();
        int aEnd = aStart + a.getSpanUnits() - 1;
        int bStart = b.getTimeslot().getPeriodNumber();
        int bEnd = bStart + b.getSpanUnits() - 1;
        boolean adjacent=aEnd + 1 == bStart || bEnd + 1 == aStart;
        if(!adjacent) return false;
        var rules=a.getScheduleRules();
        return Boolean.TRUE.equals(rules.allowCrossPeriod())
                || rules.partOf(Math.min(aStart,bStart))==rules.partOf(Math.max(aEnd,bEnd));
    }

    public static String lessonCourseName(Lesson lesson) {
        if (lesson.getTeachingTask() == null || lesson.getTeachingTask().getCourse() == null) {
            return null;
        }
        return TimetableIdentity.courseKey(lesson.getTeachingTask().getCourse().getCourseName());
    }

    private String lessonTeacherName(Lesson lesson) {
        if (lesson.getTeachingTask() == null || lesson.getTeachingTask().getTeacher() == null) {
            return null;
        }
        return TimetableIdentity.textKey(lesson.getTeachingTask().getTeacher().getName());
    }

    private boolean classGroupMatches(Lesson lesson, HistoricalTimetablePreference preference) {
        if (!hasText(lesson.getClassGroupNames()) || !hasText(preference.getClassGroup())) {
            return false;
        }
        String[] lessonGroups = lesson.getClassGroupNames().split(",");
        for (String group : lessonGroups) {
            if (TimetableIdentity.textKey(group).equals(preference.getClassGroup())) {
                return true;
            }
        }
        return false;
    }

}
