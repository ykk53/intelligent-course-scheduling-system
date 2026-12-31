package com.icss.backend.modules.schedule.solver;

import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Lexicographic priorities and the locally calibrated, versioned weight profile. */
public final class TimetableScorePolicy {
    public static final int VERSION = 13;
    // Rule facts keep their canonical version-13 indices; only these two score tiers change.
    public static final int IMPORTED_FIRST_VERSION = 14;
    public static final int IMPORTED_FIXED_VERSION = 15;
    public static final int SAME_COURSE_DAY_WEIGHT = 4;
    public static final int CONSECUTIVE_WEIGHT = 12;
    public static final int CLASS_DAILY_LOAD_WEIGHT = 20;
    public static final int CLASS_DAILY_LOAD_PREFERENCE_WEIGHT = 0;
    public static final int WEEKLY_LOAD_WEIGHT = 1;
    public static final int INTRA_PART_GAP_WEIGHT = 80;
    public static final int INTRA_PART_GAP_PREFERENCE_WEIGHT = 0;
    public static final int TEACHER_COURSE_ADJACENT_DAYS_WEIGHT = 10;
    public static final int HARD_LEVELS = 1;
    public static final int SOFT_LEVELS = 14;
    public static final int SPECIAL_REQUIREMENTS = 3;
    public static final int OVERLAP = 0;
    public static final int IMPORTED_POSITION = 1;
    public static final int LEADING_SINGLE_PERIOD_GAP = 2;
    public static final int SINGLE_PERIOD_GAP = 4;
    public static final int TEACHER_CAMPUS = 5;
    public static final int UNBOUND_CONSECUTIVE = 6;
    public static final int UNBOUND_SAME_DAY = 7;
    public static final int UNBOUND_THEORY_FIRST = 8;
    public static final int TEACHER_PREFERENCE = 9;
    public static final int PREFERENCE = 10;
    public static final int QUALITY = 11;
    public static final int FRIDAY = 12;
    public static final int EVENING = 13;
    public static final String PROFILE = "imported-position-first-requirements-v4";
    private static final List<String> OLD_ELEVEN_LEVEL_NAMES = List.of("overlap", "singlePeriodGap", "teacherCampus", "unboundTheoryLabConsecutive",
            "unboundTheoryLabSameDay", "unboundTheoryFirst", "teacherPreference", "courseAndExactHistory",
            "balanceCompactnessAndWeakHistory", "fridayAfternoon", "evening");
    private static final List<String> OLD_TWELVE_LEVEL_NAMES = java.util.stream.Stream.concat(java.util.stream.Stream.of("specialRequirements"), OLD_ELEVEN_LEVEL_NAMES.stream()).toList();
    private static final List<String> OLD_OVERLAP_FIRST_LEVEL_NAMES = java.util.stream.Stream.concat(java.util.stream.Stream.of("overlap", "specialRequirements"), OLD_ELEVEN_LEVEL_NAMES.stream().skip(1)).toList();
    private static final List<String> OLD_THIRTEEN_LEVEL_NAMES = java.util.stream.Stream.concat(java.util.stream.Stream.of("overlap", "leadingSinglePeriodGap", "specialRequirements"), OLD_ELEVEN_LEVEL_NAMES.stream().skip(1)).toList();
    public static final List<String> LEVEL_NAMES = java.util.stream.Stream.concat(java.util.stream.Stream.of("overlap", "importedPositionStability"), OLD_THIRTEEN_LEVEL_NAMES.stream().skip(1)).toList();
    private static final List<String> IMPORTED_FIRST_LEVEL_NAMES = java.util.stream.Stream.concat(
            java.util.stream.Stream.of("importedPositionStability", "overlap"), LEVEL_NAMES.stream().skip(2)).toList();

    public static boolean importedFirst(TimetableSolution solution) {
        return solution.getSolveOptions() != null && solution.getSolveOptions().isPreserveImportedPositionFirst();
    }
    public static int overlapLevel(TimetableSolution solution) { return importedFirst(solution) ? IMPORTED_POSITION : OVERLAP; }
    public static int importedPositionLevel(TimetableSolution solution) { return importedFirst(solution) ? OVERLAP : IMPORTED_POSITION; }
    public static boolean importedFixed(TimetableSolution solution) {
        return solution.getSolveOptions()!=null && solution.getSolveOptions().isFixImportedPositions();
    }
    public static int versionFor(ScheduleSolveOptions options) {
        return options!=null && options.isFixImportedPositions()?IMPORTED_FIXED_VERSION
                :options!=null && options.isPreserveImportedPositionFirst()?IMPORTED_FIRST_VERSION:VERSION;
    }

    /** Merge the selected policy with requirement overrides; copies retain focused/custom weights. */
    public static ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides<BendableLongScore> priorityWeights(
            ScheduleSolveOptions options, ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides<BendableLongScore> original) {
        if (options != null) options.validatePriority();
        if (options == null || !options.isPreserveImportedPositionFirst() && !options.isFixImportedPositions()) return original;
        var weights = new LinkedHashMap<String,BendableLongScore>();
        original.getKnownConstraintNames().forEach(name -> weights.put(name, original.getConstraintWeight(name)));
        if (options.isFixImportedPositions()) weights.putIfAbsent("Preserve imported task position",hard(1));
        else {
            weights.putIfAbsent("Prefer no class overlap", soft(IMPORTED_POSITION,1));
            weights.putIfAbsent("Preserve imported task position", soft(OVERLAP,1));
        }
        return ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides.of(weights);
    }
    private static final List<String> OLD_TEN_LEVEL_NAMES = List.of("overlap", "singlePeriodGap", "teacherCampus", "unboundTheoryLabConsecutive",
            "unboundTheoryLabSameDay", "teacherPreference", "courseAndExactHistory",
            "balanceCompactnessAndWeakHistory", "fridayAfternoon", "evening");
    private static final List<String> OLD_NINE_LEVEL_NAMES = List.of("overlap", "singlePeriodGap", "unboundTheoryLabConsecutive",
            "unboundTheoryLabSameDay", "teacherPreference", "courseAndExactHistory",
            "balanceCompactnessAndWeakHistory", "fridayAfternoon", "evening");
    private static final List<String> OLD_SIX_LEVEL_NAMES = List.of("overlap", "teacherPreference", "courseAndExactHistory",
            "balanceCompactnessAndWeakHistory", "fridayAfternoon", "evening");
    private static final List<String> OLD_FIVE_LEVEL_NAMES = List.of("overlap", "evening", "fridayAfternoon",
            "courseExactHistoryCompactnessAndBalance", "balanceAndWeakPreferences");

    private TimetableScorePolicy() { }

    public static BendableLongScore hard(long weight) {
        return BendableLongScore.ofHard(HARD_LEVELS, SOFT_LEVELS, 0, weight);
    }

    public static BendableLongScore soft(int level, long weight) {
        return BendableLongScore.ofSoft(HARD_LEVELS, SOFT_LEVELS, level, weight);
    }

    public static BendableLongScore intraPartGapWeight() {
        return soft(QUALITY,INTRA_PART_GAP_WEIGHT);
    }

    public static BendableLongScore classDailyLoadWeight() {
        return soft(QUALITY,CLASS_DAILY_LOAD_WEIGHT);
    }

    public static Map<String,Object> snapshotSolution(TimetableSolution solution) {
        var result=importedFirst(solution) || importedFixed(solution)
                ? snapshot(solution.getScore(),versionFor(solution.getSolveOptions())) : snapshot(solution.getScore());
        if(!solution.getSolverDiagnostics().isEmpty())result.put("solverDiagnostics",solution.getSolverDiagnostics());
        if(solution.getScore()!=null && solution.getScore().softLevelsSize()!=SOFT_LEVELS) return result;
        var effective=new LinkedHashMap<String,Long>();
        effective.put("sameCourseSameDay",effectiveWeight(solution,"Same course same day",PREFERENCE,SAME_COURSE_DAY_WEIGHT));
        effective.put("consecutive",effectiveWeight(solution,"Prefer consecutive lessons",PREFERENCE,CONSECUTIVE_WEIGHT));
        effective.put("classDailyLoad",effectiveWeight(solution,"Balance class daily load",QUALITY,CLASS_DAILY_LOAD_WEIGHT));
        effective.put("classDailyLoadPreference",effectiveWeight(solution,"Balance class daily load",PREFERENCE,CLASS_DAILY_LOAD_PREFERENCE_WEIGHT));
        effective.put("weeklyLoad",effectiveWeight(solution,"Balance weekly load",QUALITY,WEEKLY_LOAD_WEIGHT));
        var adjacentWeight=solution.getConstraintWeightOverrides().getKnownConstraintNames().contains(TeacherCourseDayPreference.CONSTRAINT)
                ? solution.getConstraintWeightOverrides().getConstraintWeight(TeacherCourseDayPreference.CONSTRAINT)
                : soft(PREFERENCE,TEACHER_COURSE_ADJACENT_DAYS_WEIGHT);
        effective.put("teacherCourseAdjacentDays",Arrays.stream(adjacentWeight.softScores()).sum());
        effective.put("classIntraPartGap",effectiveWeight(solution,"Minimize class intra-part gaps",QUALITY,INTRA_PART_GAP_WEIGHT));
        effective.put("classIntraPartGapPreference",effectiveWeight(solution,"Minimize class intra-part gaps",PREFERENCE,INTRA_PART_GAP_PREFERENCE_WEIGHT));
        effective.put("teacherPreferredSlot",effectiveWeight(solution,"Teacher preferred slot",TEACHER_PREFERENCE,1));
        effective.put("teacherPreferenceMiss",effectiveWeight(solution,"Teacher preference miss",TEACHER_PREFERENCE,1));
        effective.put("teacherCampus",effectiveWeight(solution,"Avoid teacher cross-campus day",TEACHER_CAMPUS,1));
        effective.put("singlePeriodGap",effectiveWeight(solution,"Avoid class single-period gaps",SINGLE_PERIOD_GAP,1));
        effective.put("leadingSinglePeriodGap",effectiveWeight(solution,"Avoid class leading single-period gaps",LEADING_SINGLE_PERIOD_GAP,1));
        effective.put("unboundTheoryLabConsecutive",effectiveWeight(solution,"Prefer unbound theory lab consecutive",UNBOUND_CONSECUTIVE,1));
        effective.put("unboundTheoryLabSameDay",effectiveWeight(solution,"Prefer unbound theory lab same day",UNBOUND_SAME_DAY,1));
        effective.put("unboundTheoryFirst",effectiveWeight(solution,"Prefer unbound theory before lab",UNBOUND_THEORY_FIRST,1));
        result.put("scoreWeights",effective);
        effective.put("importedPositionStability", effectiveWeight(solution,"Preserve imported task position",importedPositionLevel(solution),1));
        if(importedFixed(solution))effective.put("importedPositionStabilityHard",1L);
        var importedChanges = ImportedCourseChanges.measure(com.icss.backend.modules.schedule.util.TheoryLabLessonSupport.expand(solution.getLessons(),solution.getTimeslots()));
        result.put("importedCourseChanges", importedChanges);
        result.put("importedCourseMovedCount", importedChanges.size());
        boolean adjacentDays = solution.getSolveOptions() != null
                && solution.getSolveOptions().isPreferTeacherCourseAdjacentDaysEnabled();
        result.put("teacherCourseAdjacentDaysEnabled",adjacentDays);
        if (adjacentDays) {
            var metrics = TeacherCourseDayPreference.measure(solution);
            result.put("teacherCourseAdjacentDaysVersion",TeacherCourseDayPreference.VERSION);
            var levels=new LinkedHashMap<String,Long>();
            for(int level=0;level<SOFT_LEVELS;level++)if(adjacentWeight.softScore(level)!=0) {
                levels.put((importedFirst(solution)?IMPORTED_FIRST_LEVEL_NAMES:LEVEL_NAMES).get(level),adjacentWeight.softScore(level));
                result.put("teacherCourseAdjacentDaysLevel",level);
            }
            result.put("teacherCourseAdjacentDaysLevelWeights",levels);
            result.put("teacherCourseAdjacentDays",metrics);
            result.put("teacherCourseAdjacentDaysPenaltyUnits",metrics.stream()
                    .mapToInt(TeacherCourseDayPreference.Metric::penaltyUnits).sum());
        }
        result.put("campusConstraintApplied", solution.getLessons().stream().anyMatch(TimetableScorePolicy::hasCampus));
        result.put("unboundTheoryLabPairs",solution.getUnboundTheoryLabPreferences().size());
        result.put("teacherPreferencesApplied",solution.getTeacherPreferences().stream()
                .anyMatch(p -> p.getPreferenceLevel()!=null && p.getPreferenceLevel()>0));
        if(solution.getConstraintWeightOverrides().getKnownConstraintNames().stream().anyMatch(name -> !importedFirst(solution) && !importedFixed(solution)
                || !List.of("Preserve imported task position","Prefer no class overlap").contains(name))) {
            result.put("weightProfile","custom");
        }
        return result;
    }

    private static boolean hasCampus(com.icss.backend.modules.schedule.entity.Lesson lesson) {
        if (lesson.getBoundLab() != null && hasCampus(lesson.getBoundLab())) return true;
        if (lesson.getTeacherId() == null || lesson.getTeachingTask() == null || lesson.getTeachingTask().getCourse() == null) return false;
        String campus = lesson.getTeachingTask().getCourse().getCampus();
        return "下沙".equals(campus) || "仓前".equals(campus);
    }

    private static long effectiveWeight(TimetableSolution solution,String constraint,int level,int fallback) {
        var overrides=solution.getConstraintWeightOverrides();
        return overrides.getKnownConstraintNames().contains(constraint)
                ? overrides.getConstraintWeight(constraint).softScore(level) : fallback;
    }

    public static Map<String, Object> snapshot(BendableLongScore score) {
        return snapshot(score, score != null && score.softLevelsSize() == 12 ? 11 : score != null && score.softLevelsSize() == 13 ? 12 : VERSION);
    }

    /** Historic twelve-level layouts require their version; stored result JSON is never rewritten. */
    public static Map<String, Object> snapshot(BendableLongScore score, int scoreVersion) {
        BendableLongScore value = score == null ? BendableLongScore.zero(HARD_LEVELS, SOFT_LEVELS) : score;
        int n=value.softLevelsSize();
        if (n == 14 && scoreVersion != 13 && scoreVersion != IMPORTED_FIRST_VERSION && scoreVersion != IMPORTED_FIXED_VERSION || n == 13 && scoreVersion != 12 || n == 12 && scoreVersion != 10 && scoreVersion != 11)
            throw new IllegalArgumentException("Unsupported timetable score version");
        List<String> names=switch(n) {
            case 14 -> scoreVersion == IMPORTED_FIRST_VERSION ? IMPORTED_FIRST_LEVEL_NAMES : LEVEL_NAMES;
            case 13 -> OLD_THIRTEEN_LEVEL_NAMES;
            case 12 -> scoreVersion == 10 ? OLD_TWELVE_LEVEL_NAMES : OLD_OVERLAP_FIRST_LEVEL_NAMES;
            case 11 -> OLD_ELEVEN_LEVEL_NAMES; case 10 -> OLD_TEN_LEVEL_NAMES;
            case 9 -> OLD_NINE_LEVEL_NAMES; case 6 -> OLD_SIX_LEVEL_NAMES; case 5 -> OLD_FIVE_LEVEL_NAMES;
            case 3 -> List.of("overlap","evening","ordinaryPreferences");
            default -> throw new IllegalArgumentException("Unsupported timetable score layout");
        };
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("scoreVersion",switch(n){case 14->scoreVersion;case 13->12;case 12->scoreVersion;case 11->9;case 10->8;case 9->7;case 6->6;case 5->5;default->1;});
        if(n==14) {
            result.put("priorityStrategy",scoreVersion==IMPORTED_FIXED_VERSION?"IMPORTED_POSITION_FIXED":scoreVersion==IMPORTED_FIRST_VERSION?"IMPORTED_POSITION_FIRST":"OVERLAP_FIRST");
            result.put("priorityStrategyLabel",scoreVersion==IMPORTED_FIXED_VERSION?ScheduleSolveOptions.FIX_IMPORTED_POSITION:scoreVersion==IMPORTED_FIRST_VERSION?ScheduleSolveOptions.PRESERVE_IMPORTED_POSITION:"优先减少重合");
            result.put("importedPositionHardConstraint",scoreVersion==IMPORTED_FIXED_VERSION);
        }
        result.put("scoreLevelNames",names);
        if(n>=10) {
            result.put("weightProfile",n==14?(scoreVersion==IMPORTED_FIXED_VERSION?"imported-position-hard-v1":scoreVersion==IMPORTED_FIRST_VERSION?"imported-before-overlap-selectable-v1":PROFILE):n==13?"leading-gap-first-requirements-v3":n==12?(scoreVersion==10?"requirements-three-tiers-v1":"overlap-first-requirements-v2"):n==11?"theory-first-v1":"campus-first-v1");
            var weights=new LinkedHashMap<String,Integer>();
            weights.put("sameCourseSameDay",SAME_COURSE_DAY_WEIGHT);weights.put("consecutive",CONSECUTIVE_WEIGHT);
            weights.put("classDailyLoad",CLASS_DAILY_LOAD_WEIGHT);weights.put("classDailyLoadPreference",CLASS_DAILY_LOAD_PREFERENCE_WEIGHT);
            weights.put("weeklyLoad",WEEKLY_LOAD_WEIGHT);weights.put("classIntraPartGap",INTRA_PART_GAP_WEIGHT);
            weights.put("classIntraPartGapPreference",INTRA_PART_GAP_PREFERENCE_WEIGHT);
            for(String key:List.of("teacherPreferredSlot","teacherPreferenceMiss","teacherCampus","singlePeriodGap","unboundTheoryLabConsecutive","unboundTheoryLabSameDay"))weights.put(key,1);
            if(n>=11)weights.put("unboundTheoryFirst",1);
            if(n>=13)weights.put("leadingSinglePeriodGap",1);
            if(n==14)weights.put("importedPositionStability",scoreVersion==IMPORTED_FIXED_VERSION?0:1);
            if(n==14 && scoreVersion==IMPORTED_FIXED_VERSION)weights.put("importedPositionStabilityHard",1);
            result.put("scoreWeights",weights);
        }
        result.put("hardScore",value.hardScore(0));
        int offset=n>=13?n-11:n==12?1:0;
        result.put("softScore",n==3?value.softScore(2):n==5?Arrays.stream(value.softScores()).skip(2).sum():Arrays.stream(value.softScores()).skip(offset+1).limit(n-offset-2).sum());
        String[][] fields={{"importedPositionScore","importedPositionStability"},{"specialRequirementsScore","specialRequirements"},{"overlapScore","overlap"},
                {"leadingSinglePeriodGapScore","leadingSinglePeriodGap"},{"singlePeriodGapScore","singlePeriodGap"},{"teacherCampusScore","teacherCampus"},
                {"unboundConsecutiveScore","unboundTheoryLabConsecutive"},{"unboundSameDayScore","unboundTheoryLabSameDay"},
                {"unboundTheoryFirstScore","unboundTheoryFirst"},{"teacherPreferenceScore","teacherPreference"},
                {"eveningScore","evening"},{"fridayAfternoonScore","fridayAfternoon"},
                {"preferenceScore","courseAndExactHistory"},{"qualityScore","balanceCompactnessAndWeakHistory"}};
        for(var field:fields) {
            int index=names.indexOf(field[1]);
            if(n==5 && field[0].equals("preferenceScore"))index=3;
            if(n==5 && field[0].equals("qualityScore"))index=4;
            if(n==3 && field[0].equals("qualityScore"))index=2;
            result.put(field[0],index<0?0L:value.softScore(index));
        }
        result.put("score",value.toString());return result;
    }
}
