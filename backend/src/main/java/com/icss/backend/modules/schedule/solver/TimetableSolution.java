package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.domain.solution.PlanningEntityCollectionProperty;
import ai.timefold.solver.core.api.domain.solution.PlanningScore;
import ai.timefold.solver.core.api.domain.solution.PlanningSolution;
import ai.timefold.solver.core.api.domain.solution.ProblemFactCollectionProperty;
import ai.timefold.solver.core.api.domain.solution.ProblemFactProperty;
import ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Teacher;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.entity.Timeslot;
import java.util.List;

@PlanningSolution
public class TimetableSolution {
    private java.util.Map<String,Object> solverDiagnostics=java.util.Map.of();
    public java.util.Map<String,Object> getSolverDiagnostics(){return solverDiagnostics;}
    public void setSolverDiagnostics(java.util.Map<String,Object> value){solverDiagnostics=java.util.Map.copyOf(value);}

    // Immutable, per-solution overrides for controlled offline calibration; never request supplied.
    private ConstraintWeightOverrides<BendableLongScore> constraintWeightOverrides = ConstraintWeightOverrides.none();

    public ConstraintWeightOverrides<BendableLongScore> getConstraintWeightOverrides() { return constraintWeightOverrides; }
    public void setConstraintWeightOverrides(ConstraintWeightOverrides<BendableLongScore> value) {
        constraintWeightOverrides = TimetableScorePolicy.priorityWeights(solveOptions, value);
    }

    @ProblemFactCollectionProperty
    private List<Timeslot> timeslots;

    @ProblemFactCollectionProperty
    private List<Teacher> teachers;

    @ProblemFactCollectionProperty
    private List<TeacherPreference> teacherPreferences;

    @ProblemFactCollectionProperty
    private List<HistoricalTimetablePreference> historicalPreferences;

    @ProblemFactCollectionProperty
    private List<UnboundTheoryLabPreference> unboundTheoryLabPreferences = List.of();

    @ProblemFactProperty
    private ScheduleSolveOptions solveOptions;

    @PlanningEntityCollectionProperty
    private List<Lesson> lessons;

    @PlanningScore(bendableHardLevelsSize = TimetableScorePolicy.HARD_LEVELS,
            bendableSoftLevelsSize = TimetableScorePolicy.SOFT_LEVELS)
    private BendableLongScore score;

    public TimetableSolution() {}

    @ProblemFactCollectionProperty
    public List<com.icss.backend.modules.schedule.requirements.RequirementRule> getRequirementRules() {
        return lessons == null || lessons.isEmpty() ? List.of() : lessons.get(0).getRequirements().rules();
    }

    public TimetableSolution(List<Timeslot> timeslots,
                             List<Teacher> teachers, List<TeacherPreference> teacherPreferences,
                             List<HistoricalTimetablePreference> historicalPreferences,
                             ScheduleSolveOptions solveOptions,
                             List<Lesson> lessons) {
        this.timeslots = timeslots;
        this.teachers = teachers;
        this.teacherPreferences = teacherPreferences;
        this.historicalPreferences = historicalPreferences;
        this.solveOptions = solveOptions;
        setConstraintWeightOverrides(ConstraintWeightOverrides.none());
        setLessons(lessons);
    }

    public List<Timeslot> getTimeslots() { return timeslots; }
    public void setTimeslots(List<Timeslot> timeslots) { this.timeslots = timeslots; }

    public List<Teacher> getTeachers() { return teachers; }
    public void setTeachers(List<Teacher> teachers) { this.teachers = teachers; }
    public List<TeacherPreference> getTeacherPreferences() { return teacherPreferences; }
    public void setTeacherPreferences(List<TeacherPreference> teacherPreferences) {
        this.teacherPreferences = teacherPreferences;
    }
    public List<HistoricalTimetablePreference> getHistoricalPreferences() { return historicalPreferences; }
    public void setHistoricalPreferences(List<HistoricalTimetablePreference> historicalPreferences) {
        this.historicalPreferences = historicalPreferences;
    }
    public ScheduleSolveOptions getSolveOptions() { return solveOptions; }
    public void setSolveOptions(ScheduleSolveOptions solveOptions) {
        this.solveOptions = solveOptions;
        setConstraintWeightOverrides(constraintWeightOverrides);
        if(solveOptions!=null && lessons!=null)solveOptions.pinImportedPositions(lessons);
    }
    public List<Lesson> getLessons() { return lessons; }
    public void setLessons(List<Lesson> lessons) {
        this.lessons = lessons;
        if (solveOptions!=null)solveOptions.pinImportedPositions(lessons);
        this.unboundTheoryLabPreferences = UnboundTheoryLabPreference.from(lessons);
    }
    public List<UnboundTheoryLabPreference> getUnboundTheoryLabPreferences() { return unboundTheoryLabPreferences; }
    public BendableLongScore getScore() { return score; }
    public void setScore(BendableLongScore score) { this.score = score; }
}
