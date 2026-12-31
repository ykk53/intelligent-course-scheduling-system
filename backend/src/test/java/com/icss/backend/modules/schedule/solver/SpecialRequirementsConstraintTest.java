package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import ai.timefold.solver.core.api.solver.SolverFactory;
import ai.timefold.solver.core.config.solver.termination.TerminationConfig;
import com.icss.backend.modules.schedule.config.TimefoldConfig;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.util.LessonGenerator;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;
import static org.junit.jupiter.api.Assertions.*;

class SpecialRequirementsConstraintTest {
    static final SolverFactory<TimetableSolution> FACTORY=SolverFactory.create(new TimefoldConfig().solverConfig());
    static final ScoreManager<TimetableSolution,BendableLongScore> SCORES=ScoreManager.create(FACTORY);
    static TimetableSolution problem(int... spans){return TimetableBoundaryRegressionTest.problem(4,4,4,true,false,spans);}
    static Timeslot slot(TimetableSolution p,int day,int period){return p.getTimeslots().stream().filter(s->s.getDayOfWeek()==day && s.getPeriodNumber()==period).findFirst().orElseThrow();}
    static RequirementRule rule(Lesson l,Priority priority,Direction direction,Set<Integer> cells){
        return new RequirementRule("r1",priority==Priority.MUST?direction==Direction.AVOID?Kind.FORBID_TIME:Kind.ALLOW_TIME_ONLY:Kind.PREFER_TIME,
                direction,priority,priority==Priority.MUST?null:Strength.NORMAL,"ALL",Set.of(l.getTeachingTask().getCourse().getId()),Set.of(),cells,
                priority==Priority.MUST?-1:priority==Priority.SPECIAL?0:TimetableScorePolicy.FRIDAY,priority==Priority.SPECIAL?4:1,
                List.of("避开周五下午"),"USER_EDIT",null,"确认类别");
    }
    static Set<Integer> friday(){return Set.of(cell(5,5),cell(5,6),cell(5,7),cell(5,8));}
    static TeacherPreference preference(Lesson l,int day,int period,int level){var p=new TeacherPreference();p.setId((long)period*100+level);p.setTeacher(l.getTeachingTask().getTeacher());p.setDayOfWeek(day);p.setPeriodLabel(""+period);p.setPreferenceLevel(level);return p;}

    @ParameterizedTest @EnumSource(Priority.class)
    void threeConfirmedClasses_shouldProduceDistinctScoresAndActualSolveChoices(Priority priority) {
        var p=problem(2);var l=p.getLessons().get(0);
        p.setTeacherPreferences(List.of(preference(l,5,5,1),preference(l,5,6,1)));
        var set=new RequirementSet(List.of(rule(l,priority,Direction.AVOID,friday())),Map.of());l.setRequirements(set);
        l.setTimeslot(slot(p,5,5));var friday=SCORES.updateScore(p);
        l.setTimeslot(slot(p,4,5));var thursday=SCORES.updateScore(p);
        if(priority==Priority.REGULAR)assertTrue(friday.compareTo(thursday)>0);else assertTrue(thursday.compareTo(friday)>0);
        assertEquals(priority==Priority.MUST?-2:0,friday.hardScore(0));
        l.setTimeslotRange(List.of(slot(p,5,5),slot(p,4,5)));set.attach(p.getLessons(),p.getTeacherPreferences());l.setTimeslot(null);
        var solved=SolverFactory.<TimetableSolution>create(new TimefoldConfig().solverConfig()
                .withTerminationConfig(new TerminationConfig().withSpentLimit(Duration.ofMillis(250)))).buildSolver().solve(p);
        assertEquals(priority==Priority.REGULAR?5:4,solved.getLessons().get(0).getTimeslot().getDayOfWeek());
        assertEquals(0,solved.getScore().hardScore(0));
        assertEquals(0,solved.getScore().softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));
    }
    @Test void specialCannotOverrideRedOrPinnedCoursesAndReportsUnmetPreference() {
        var p=problem(2);var l=p.getLessons().get(0);var set=new RequirementSet(List.of(rule(l,Priority.SPECIAL,Direction.AVOID,friday())),Map.of());
        p.setTeacherPreferences(List.of(preference(l,4,5,-1)));l.setRequirements(set);l.setTimeslot(slot(p,4,5));
        var red=SCORES.updateScore(p);l.setTimeslot(slot(p,5,5));var legal=SCORES.updateScore(p);
        assertTrue(legal.compareTo(red)>0);l.setPinned(true);set.attach(p.getLessons(),p.getTeacherPreferences());
        assertEquals("UNSATISFIED",set.report(p.getLessons(),p.getTimeslots()).get(0).get("status"));
        assertEquals(2,set.report(p.getLessons(),p.getTimeslots()).get(0).get("fixedViolationUnits"));
        var must=new RequirementSet(List.of(rule(l,Priority.MUST,Direction.AVOID,friday())),Map.of());
        assertThrows(com.icss.backend.common.exception.BusinessException.class,()->must.attach(p.getLessons(),List.of()));
    }
    @Test void hardChecksEntireBoundBlockAndKeepsFactsInAllCopies() {
        var p=problem(4,2);var theory=p.getLessons().get(0);var lab=p.getLessons().get(1);
        theory.setSpanUnits(4);lab.setSpanUnits(2);theory.setBoundLab(lab);
        var rule=rule(lab,Priority.MUST,Direction.AVOID,Set.of(cell(1,4)));
        var set=new RequirementSet(List.of(rule),Map.of());theory.setRequirements(set);lab.setRequirements(set);
        assertFalse(set.legal(theory,slot(p,1,1)),"lab offset occupies periods3-4");
        assertTrue(set.legal(theory,slot(p,2,1)));
        var copy=LessonGenerator.copyOf(theory);assertSame(set,copy.getRequirements());assertSame(set,copy.getBoundLab().getRequirements());
    }
    @Test void overlapOutranksSpecialPreferenceAndHardClassConflictRemainsForbidden() {
        var p=problem(1,1);var fixed=p.getLessons().get(0);var moving=p.getLessons().get(1);
        fixed.setTimeslot(slot(p,4,5));moving.setRequirements(new RequirementSet(List.of(rule(moving,Priority.SPECIAL,Direction.AVOID,friday())),Map.of()));
        fixed.setRequirements(moving.getRequirements());moving.setTimeslot(slot(p,5,5));var spaced=SCORES.updateScore(p);
        moving.setTimeslot(slot(p,4,5));var overlap=SCORES.updateScore(p);assertTrue(spaced.compareTo(overlap)>0);
        var hardRules=new com.icss.backend.modules.system.dto.ScheduleRules(fixed.getScheduleRules().periodCounts(),false,false,0L);
        p.getLessons().forEach(l->l.setScheduleRules(hardRules));assertTrue(SCORES.updateScore(p).compareTo(spaced)<0);
    }
    @Test void projectedOrdinaryPreferenceAndTeacherHitMissMustBeRemovedTogether() {
        var p=problem(1);var l=p.getLessons().get(0);var r=rule(l,Priority.SPECIAL,Direction.PREFER,friday());
        l.setRequirements(new RequirementSet(List.of(r),Map.of()));l.setTimeslot(slot(p,5,1));
        p.setTeacherPreferences(List.of(preference(l,5,5,1)));assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
        l.setTimeslot(slot(p,5,5));assertEquals(0,SCORES.updateScore(p).softScore(TimetableScorePolicy.TEACHER_PREFERENCE));
    }
    @Test void oldElevenAndBothTwelveLayoutsRemainSeparatelyInterpreted() {
        var old=BendableLongScore.of(new long[]{0},new long[]{-1,-2,-3,4,5,6,7,8,-9,-10,-11});
        var oldView=TimetableScorePolicy.snapshot(old);assertEquals(9,oldView.get("scoreVersion"));assertEquals(-1L,oldView.get("overlapScore"));assertEquals(7L,oldView.get("teacherPreferenceScore"));
        var now=BendableLongScore.of(new long[]{0},new long[]{-99,-1,-2,-3,4,5,6,7,8,-9,-10,-11});
        var view=TimetableScorePolicy.snapshot(now,10);assertEquals(10,view.get("scoreVersion"));assertEquals(-99L,view.get("specialRequirementsScore"));
        for(String key:List.of("overlapScore","singlePeriodGapScore","teacherCampusScore","teacherPreferenceScore","preferenceScore","qualityScore","eveningScore","fridayAfternoonScore","softScore"))assertEquals(oldView.get(key),view.get(key),key);
        var reordered=BendableLongScore.of(new long[]{0},new long[]{-1,-99,-2,-3,4,5,6,7,8,-9,-10,-11});
        var current=TimetableScorePolicy.snapshot(reordered);assertEquals(11,current.get("scoreVersion"));
        for(String key:List.of("specialRequirementsScore","overlapScore","singlePeriodGapScore","teacherCampusScore","teacherPreferenceScore","preferenceScore","qualityScore","eveningScore","fridayAfternoonScore","softScore"))assertEquals(view.get(key),current.get(key),key);
        assertEquals(0L,TimetableScorePolicy.snapshot(null).get("specialRequirementsScore"));
    }
    @Test void legacySavedRulesKeepOldOrdinaryInterpretationButDoNotDoubleCountConfirmedFridayCells() {
        var p=problem(1);var l=p.getLessons().get(0);l.setScheduleRules(com.icss.backend.modules.system.dto.ScheduleRules.legacy());
        l.setAvoidFridayAfternoonEnabled(true);l.setTimeslot(slot(p,5,6));
        var cells=Set.of(cell(5,6),cell(5,7),cell(5,8),cell(5,9));
        l.setRequirements(new RequirementSet(List.of(rule(l,Priority.SPECIAL,Direction.AVOID,cells)),Map.of()));
        var score=SCORES.updateScore(p);assertEquals(-4,score.softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));assertEquals(0,score.softScore(TimetableScorePolicy.FRIDAY));
        l.setTimeslot(slot(p,5,10));score=SCORES.updateScore(p);assertEquals(0,score.softScore(TimetableScorePolicy.SPECIAL_REQUIREMENTS));assertEquals(-1,score.softScore(TimetableScorePolicy.FRIDAY));
    }
}
