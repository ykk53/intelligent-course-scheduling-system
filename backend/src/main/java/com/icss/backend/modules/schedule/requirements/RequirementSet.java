package com.icss.backend.modules.schedule.requirements;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.TeacherPreference;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.solver.TeacherPreferencePeriods;
import com.icss.backend.modules.schedule.solver.TimetableScorePolicy;
import com.icss.backend.modules.schedule.util.TheoryLabLessonSupport;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

/** Shared matching, range filtering, native metrics and ordinary-objective exclusion. */
public record RequirementSet(List<RequirementRule> rules, Map<String,String> regularWeightChoices) {
    public static final RequirementSet EMPTY = new RequirementSet(List.of(), Map.of());
    public static final String POLICY = "imported-position-first-requirements-v4";
    public RequirementSet {
        // Restore SPECIAL by category. Persisted REGULAR indices are translated by restore().
        rules = rules.stream().map(rule -> rule.priority() == Priority.SPECIAL
                && rule.level() != TimetableScorePolicy.SPECIAL_REQUIREMENTS
                ? new RequirementRule(rule.id(),rule.kind(),rule.direction(),rule.priority(),rule.strength(),
                    rule.scopeRef(),rule.courseIds(),rule.classIds(),rule.cells(),TimetableScorePolicy.SPECIAL_REQUIREMENTS,
                    rule.weight(),rule.evidence(),rule.origin(),rule.suggestedPriority(),rule.reason()) : rule).toList();
        regularWeightChoices = Map.copyOf(regularWeightChoices);
    }

    @com.fasterxml.jackson.annotation.JsonProperty("scoreVersion")
    public int scoreVersion() { return TimetableScorePolicy.VERSION; }

    /** Old facts omit their layout marker; versions 10 and 11 share all REGULAR indices. */
    @com.fasterxml.jackson.annotation.JsonCreator
    public static RequirementSet restore(
            @com.fasterxml.jackson.annotation.JsonProperty("rules") List<RequirementRule> rules,
            @com.fasterxml.jackson.annotation.JsonProperty("regularWeightChoices") Map<String,String> choices,
            @com.fasterxml.jackson.annotation.JsonProperty("scoreVersion") Integer version) {
        int sourceVersion = version == null ? 11 : version;
        if (sourceVersion < 10 || sourceVersion > 13)
            throw new IllegalArgumentException("Unsupported requirement score version");
        int shift = (TimetableScorePolicy.VERSION >= 12 ? 1 : 0) - (sourceVersion >= 12 ? 1 : 0)
                + (TimetableScorePolicy.VERSION >= 13 ? 1 : 0) - (sourceVersion >= 13 ? 1 : 0);
        return new RequirementSet(rules.stream().map(rule -> rule.priority() == Priority.REGULAR && shift != 0
                ? new RequirementRule(rule.id(),rule.kind(),rule.direction(),rule.priority(),rule.strength(),
                    rule.scopeRef(),rule.courseIds(),rule.classIds(),rule.cells(),rule.level()+shift,
                    rule.weight(),rule.evidence(),rule.origin(),rule.suggestedPriority(),rule.reason()) : rule).toList(), choices);
    }

    public boolean legal(Lesson block, Timeslot slot) {
        int theorySpan = block.getSpanUnits() - (block.getBoundLab() == null ? 0 : block.getBoundLab().getSpanUnits());
        for (var rule : rules) if (rule.priority() == Priority.MUST) {
            if (rule.violations(block, slot.getDayOfWeek(), slot.getPeriodNumber(), theorySpan) > 0) return false;
            if (block.getBoundLab() != null && rule.violations(block.getBoundLab(), slot.getDayOfWeek(),
                    slot.getPeriodNumber() + theorySpan, block.getBoundLab().getSpanUnits()) > 0) return false;
        }
        return true;
    }
    public void attach(List<Lesson> lessons, List<TeacherPreference> preferences) {
        for (var lesson : lessons) {
            lesson.setRequirements(this);
            if (lesson.getBoundLab() != null) lesson.getBoundLab().setRequirements(this);
            var range = lesson.getTimeslotRange().stream().filter(slot -> legal(lesson,slot)
                    && !TeacherPreferencePeriods.forbidden(lesson,slot,preferences)).toList();
            if (range.isEmpty()) throw new BusinessException(4002,"特殊要求或教师禁排使课程“"
                    + lesson.getTeachingTask().getCourse().getCourseName() + "”没有合法时段");
            if (lesson.isPinned() && !range.contains(lesson.getTimeslot()))
                throw new BusinessException(4002,"已排课程“" + lesson.getTeachingTask().getCourse().getCourseName() + "”与必须满足要求或教师禁排冲突");
            lesson.setTimeslotRange(range);
        }
    }
    public boolean covers(Kind kind, Lesson a, Lesson b) {
        return rules.stream().anyMatch(r -> r.kind()==kind && r.matches(a) && r.matches(b));
    }
    public int ordinarySharedClasses(Kind kind, Lesson a, Lesson b) {
        return (int)a.getClassGroupIdSet().stream().filter(b.getClassGroupIdSet()::contains)
                .filter(cls->rules.stream().noneMatch(r->r.kind()==kind && r.matches(a) && r.matches(b)
                        && classApplies(r,a,cls))).count();
    }
    public int ordinaryTimeUnits(Lesson lesson, boolean friday) {
        int result=0;
        int first=friday?lesson.getScheduleRules().firstPeriod("下午"):lesson.getScheduleRules().firstPeriod("晚上");
        int last=friday?lesson.getScheduleRules().firstPeriod("晚上")-1:lesson.getScheduleRules().totalPeriods();
        if(friday && lesson.getTimeslot().getDayOfWeek()!=5)return 0;
        for(int p=Math.max(first,lesson.getTimeslot().getPeriodNumber());p<=Math.min(last,lesson.getEndPeriod());p++)
            if(!coversTime(lesson,Set.of(cell(lesson.getTimeslot().getDayOfWeek(),p)),Direction.AVOID))result++;
        return result;
    }
    public boolean coversTime(Lesson lesson, Set<Integer> cells, Direction direction) {
        return rules.stream().anyMatch(r -> r.kind()==Kind.PREFER_TIME && r.matches(lesson)
                && r.direction()==direction && r.cells().containsAll(cells));
    }
    public boolean suppressTeacher(Lesson lesson, TeacherPreference p) {
        var periods = TeacherPreferencePeriods.parse(p.getPeriodLabel());
        if (periods == null) return false;
        var cells = new HashSet<Integer>();
        for (int period=periods[0];period<=periods[1];period++) cells.add(cell(p.getDayOfWeek(),period));
        return coversTime(lesson,cells,Direction.PREFER);
    }
    public int ordinaryWeight(Kind kind, int standard) {
        return "LOWER".equals(regularWeightChoices.get(kind.name())) ? Math.max(1,standard/4) : standard;
    }
    public ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides<ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore> overrides() {
        Map<String,ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore> weights=new LinkedHashMap<>();
        for(var kind:List.of(Kind.SAME_COURSE_DAY,Kind.CONSECUTIVE,Kind.DAILY_BALANCE,Kind.INTRA_PART_GAP)) {
            if(!"LOWER".equals(regularWeightChoices.get(kind.name())))continue;
            String name=switch(kind){case SAME_COURSE_DAY->"Same course same day";case CONSECUTIVE->"Prefer consecutive lessons";case DAILY_BALANCE->"Balance class daily load";default->"Minimize class intra-part gaps";};
            int standard=switch(kind){case SAME_COURSE_DAY->4;case CONSECUTIVE->12;case DAILY_BALANCE->20;default->80;};
            weights.put(name,TimetableScorePolicy.soft(kind==Kind.DAILY_BALANCE || kind==Kind.INTRA_PART_GAP?TimetableScorePolicy.QUALITY:TimetableScorePolicy.PREFERENCE,ordinaryWeight(kind,standard)));
        }
        return ai.timefold.solver.core.api.domain.solution.ConstraintWeightOverrides.of(weights);
    }
    public static int sharedClasses(RequirementRule rule, Lesson a, Lesson b) {
        return (int)a.getClassGroupIdSet().stream().filter(b.getClassGroupIdSet()::contains)
                .filter(id -> classApplies(rule,a,id)).count();
    }
    public static boolean classApplies(RequirementRule rule,Lesson lesson,Long id) {
        if(!rule.classIds().isEmpty())return rule.classIds().contains(id);
        if(!rule.scopeRef().startsWith("CLASS_NAME:"))return true;
        String name=rule.scopeRef().substring("CLASS_NAME:".length());
        return lesson.getTeachingTask().getClassAssignments().stream().anyMatch(a->Objects.equals(a.getClassGroup().getId(),id) && name.equals(a.getClassGroup().getClassName()));
    }
    public static int regularLevel(Kind kind, Direction direction, String scopeRef, Set<Integer> cells, int afternoonStart, int eveningStart) {
        if (kind==Kind.DAILY_BALANCE || kind==Kind.INTRA_PART_GAP) return TimetableScorePolicy.QUALITY;
        if (kind!=Kind.PREFER_TIME) return TimetableScorePolicy.PREFERENCE;
        if (direction==Direction.AVOID && cells.stream().allMatch(c -> c/100==5 && c%100>=afternoonStart && c%100<eveningStart)
                && !cells.isEmpty()) return TimetableScorePolicy.FRIDAY;
        if (direction==Direction.AVOID && !cells.isEmpty() && cells.stream().allMatch(c -> c%100>=eveningStart)) return TimetableScorePolicy.EVENING;
        return scopeRef.startsWith("TEACHER:") ? TimetableScorePolicy.TEACHER_PREFERENCE : TimetableScorePolicy.PREFERENCE;
    }
    public List<Map<String,Object>> report(List<Lesson> blocks, List<Timeslot> slots) {
        var lessons=TheoryLabLessonSupport.expand(blocks,slots);
        var groups=new LinkedHashMap<String,List<RequirementRule>>();
        rules.forEach(r->groups.computeIfAbsent(r.id(),key->new ArrayList<>()).add(r));
        List<Map<String,Object>> report=new ArrayList<>();
        for(var group:groups.values()) {
            var rule=group.get(0);
            var courseIds=group.stream().flatMap(r->r.courseIds().stream()).collect(java.util.stream.Collectors.toCollection(TreeSet::new));
            var affected=lessons.stream().filter(l->l.getTeachingTask()!=null && courseIds.contains(l.getTeachingTask().getCourse().getId())).toList();
            int metric=0,units=affected.stream().mapToInt(Lesson::getSpanUnits).sum(),fixedViolations=0;
            if(rule.time()) for(var fact:group) for(var lesson:affected) if(fact.matches(lesson)) {
                metric+=fact.violations(lesson);
                if(lesson.isPinned())fixedViolations+=fact.violations(lesson);
            }
            if(!rule.time())metric=group.stream().mapToInt(fact->RequirementMetrics.metric(fact,affected.stream().filter(fact::matches).toList())).sum();
            var item=new LinkedHashMap<String,Object>();
            item.put("ruleId",rule.id());item.put("evidence",group.stream().flatMap(r->r.evidence().stream()).distinct().toList());
            item.put("scopeRef",rule.scopeRef());item.put("priorityClass",rule.priority());item.put("level",rule.level());item.put("weight",rule.weight());
            item.put("levels",group.stream().map(RequirementRule::level).distinct().sorted().toList());
            item.put("courseIds",courseIds);item.put("teachingTaskIds",affected.stream().map(l->l.getTeachingTask().getId()).filter(Objects::nonNull).distinct().toList());
            item.put("kind",rule.kind());item.put("metric",metric);item.put("metricName",rule.time()?"不符合要求的课节数":RequirementMetrics.label(rule.kind()));
            item.put("totalUnits",units);item.put("fixedViolationUnits",fixedViolations);
            String state=affected.isEmpty()?"NOT_APPLICABLE":rule.time()?(metric==0?"SATISFIED":metric<units?"PARTIAL":"UNSATISFIED"):
                    groupStatus(group,affected);
            item.put("status",state);
            if(rule.kind()==Kind.DAILY_BALANCE)item.put("maximumDailyLoadDifference",group.stream().mapToInt(fact->RequirementMetrics.dailyLoadDifference(fact,affected.stream().filter(fact::matches).toList())).max().orElse(0));
            item.put("reason",fixedViolations>0?"已排课程保持固定位置":"按原生业务指标核验；不代表已证明全局最优或唯一原因");report.add(item);
        }
        return report;
    }
    private static String groupStatus(List<RequirementRule> rules,List<Lesson> lessons) {
        var statuses=rules.stream().map(r->{var affected=lessons.stream().filter(r::matches).toList();return RequirementMetrics.status(r,affected,RequirementMetrics.metric(r,affected));})
                .filter(s->!s.equals("NOT_APPLICABLE")).toList();
        if(statuses.isEmpty())return "NOT_APPLICABLE";
        if(statuses.stream().allMatch(s->s.equals("SATISFIED")))return "SATISFIED";
        return statuses.stream().anyMatch(s->s.equals("SATISFIED") || s.equals("PARTIAL"))?"PARTIAL":"UNSATISFIED";
    }
    public List<Map<String,Object>> adjustmentReport(List<Lesson> blocks,List<Timeslot> slots) {
        var lessons=TheoryLabLessonSupport.expand(blocks,slots);
        var ids=lessons.stream().map(l->l.getTeachingTask().getCourse().getId()).collect(java.util.stream.Collectors.toSet());
        List<Map<String,Object>> result=new ArrayList<>();
        for(var choice:regularWeightChoices.entrySet()) {
            Kind kind=Kind.valueOf(choice.getKey());int standard=switch(kind){case SAME_COURSE_DAY->4;case CONSECUTIVE->12;case DAILY_BALANCE->20;default->80;};
            int level=kind==Kind.DAILY_BALANCE || kind==Kind.INTRA_PART_GAP?TimetableScorePolicy.QUALITY:TimetableScorePolicy.PREFERENCE;
            boolean active=kind==Kind.SAME_COURSE_DAY?lessons.stream().anyMatch(Lesson::isSameCourseSameDayEnabled):kind!=Kind.CONSECUTIVE || lessons.stream().anyMatch(Lesson::isPreferConsecutiveLessonsEnabled);
            var metric=new RequirementRule("regular-"+kind,kind,Direction.PREFER,Priority.REGULAR,Strength.NORMAL,"ALL",ids,Set.of(),Set.of(),level,ordinaryWeight(kind,standard),List.of(),"USER_CONFIRMED",null,"");
            result.add(Map.of("kind",kind,"choice",choice.getValue(),"weight",metric.weight(),"level",level,"active",active,
                    "metric",RequirementMetrics.metric(metric,lessons),"metricName",RequirementMetrics.label(kind),"scope","本次全部参与排课任务"));
        }
        return result;
    }
}
