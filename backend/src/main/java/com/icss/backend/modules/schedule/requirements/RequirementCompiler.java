package com.icss.backend.modules.schedule.requirements;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.solver.TimetableScorePolicy;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;
import static com.icss.backend.modules.schedule.requirements.RequirementContracts.*;

/** Whitelist compiler: models and clients never supply scores, weights or executing identifiers. */
public final class RequirementCompiler {
    private RequirementCompiler() { }
    public static List<EditableRule> editable(Parsed parsed,List<Candidate> candidates,String text) {
        return editable(parsed,candidates,text,false);
    }
    public static List<EditableRule> editable(Parsed parsed,List<Candidate> candidates,String text,boolean manualEntry) {
        validateCoverage(parsed,text);
        String simple=text.replaceAll("[\\s，,；;。！!？?]","");
        boolean protectedDefault=!manualEntry && simple.matches("(?:(?:尽量)?(?:避开|避免)(?:周|星期)[一二三四五1-5](?:上午|下午|晚上)(?:排课)?|尽量(?:上午|下午|晚上)(?:排课)?)");
        if(protectedDefault && (parsed.rules().size()!=1 || !parsed.relaxations().isEmpty()))throw invalid("未限定强度的时间要求解析不一致，请重试或手工录入");
        List<EditableRule> rules=new ArrayList<>(); int id=0;
        for(var s:parsed.rules()) {
            if(s==null || s.kind()==null || s.scopeType()==null || s.objectText()==null || s.objectText().length()>500 || s.evidenceText()==null || s.evidenceText().isBlank()
                    || !text.contains(s.evidenceText()) || s.reason()==null || s.reason().isBlank() || s.reason().length()>500)
                throw invalid("规则缺少原文依据、对象或有效类型");
            var matches=candidates.stream().filter(c->c.type()==s.scopeType() && (s.scopeType()==ScopeType.ALL
                    || (manualEntry || text.contains(s.objectText())) && (Objects.equals(c.name(),s.objectText()) || Objects.equals(c.label(),s.objectText())))).toList();
            Priority priority=s.priorityClass()==null?(s.kind()==Kind.FORBID_TIME || s.kind()==Kind.ALLOW_TIME_ONLY?Priority.MUST:Priority.SPECIAL):s.priorityClass();
            // Fixed native defaults for unqualified supported phrases; preserve the raw model suggestion for audit.
            // This intentionally does not infer arbitrary negation/conditions or claim general semantic proof.
            boolean nativeDefault=protectedDefault;
            if(nativeDefault) {
                Direction expectedDirection=simple.contains("避开") || simple.contains("避免")?Direction.AVOID:Direction.PREFER;
                Direction observed=s.direction()==null?(s.kind()==Kind.FORBID_TIME?Direction.AVOID:Direction.PREFER):s.direction();
                if(!Set.of(Kind.PREFER_TIME,Kind.FORBID_TIME,Kind.ALLOW_TIME_ONLY).contains(s.kind()) || s.scopeType()!=ScopeType.ALL || observed!=expectedDirection)
                    throw invalid("时间要求的类型、对象或方向解析不一致，请重试或手工录入");
                Part part=simple.contains("上午")?Part.MORNING:simple.contains("下午")?Part.AFTERNOON:Part.EVENING;
                Set<Integer> days=new HashSet<>(List.of(1,2,3,4,5));
                var match=java.util.regex.Pattern.compile("(?:周|星期)([一二三四五1-5])").matcher(simple);
                if(match.find()){String day=match.group(1);days=Set.of("一二三四五".contains(day)?"一二三四五".indexOf(day)+1:Integer.parseInt(day));}
                if(s.windows()==null || s.windows().stream().anyMatch(Objects::isNull) || s.windows().size()!=days.size() || !s.windows().stream().map(Window::dayOfWeek).collect(java.util.stream.Collectors.toSet()).equals(days)
                        || s.windows().stream().anyMatch(w->w.part()!=part || w.startPeriod()!=null || w.endPeriod()!=null))
                    throw invalid("时间要求的星期或时段解析不一致，请重试或手工录入");
            }
            if(nativeDefault)priority=Priority.SPECIAL;
            rules.add(new EditableRule("r"+(++id),s,matches.size()==1?matches.get(0).ref():null,priority,
                    priority==Priority.MUST?null:s.weightStrength()==null?Strength.NORMAL:s.weightStrength(),
                    s.windows()==null?List.of():s.windows(),nativeDefault || s.priorityClass()==null?"SERVER_DEFAULT":"EXPLICIT_TEXT",s.priorityClass()));
        }
        return rules;
    }
    public static List<String> fragments(String source) {
        return Arrays.stream(source.split("(?<=[，,；;。\\n])")).map(String::trim).filter(s->!s.isBlank()).toList();
    }
    public static void validateCoverage(Parsed parsed,String text) {
        if(parsed==null || parsed.rules()==null || parsed.relaxations()==null || parsed.coverage()==null
                || parsed.rules().size()>24 || parsed.relaxations().size()>4)throw invalid("解析结果不符合规则目录");
        if(parsed.rules().stream().anyMatch(Objects::isNull) || parsed.relaxations().stream().anyMatch(Objects::isNull)
                || parsed.coverage().stream().anyMatch(c->c==null || c.text()==null || c.text().isBlank() || c.status()==null || c.reason()==null))
            throw invalid("原文片段或规则不能为空");
        var expected=fragments(text);
        if(!expected.equals(parsed.coverage().stream().map(Coverage::text).toList())
                || parsed.coverage().stream().anyMatch(c->c.status()==null || c.reason()==null))throw invalid("原文片段覆盖不完整，请重新解析");
        for(var c:parsed.coverage())if(c.status()==CoverageStatus.MAPPED
                && parsed.rules().stream().noneMatch(r->r.evidenceText()!=null && (c.text().contains(r.evidenceText()) || r.evidenceText().contains(c.text())))
                && parsed.relaxations().stream().noneMatch(r->r.evidenceText()!=null && (c.text().contains(r.evidenceText()) || r.evidenceText().contains(c.text()))))
            throw invalid("已映射片段没有可核验规则");
    }
    public static Compilation compile(List<EditableRule> edits,List<Relaxation> relaxations,List<Candidate> candidates,
            List<Coverage> coverage,ScheduleRules timeRules) {
        if(edits==null || edits.size()>24 || relaxations==null || relaxations.size()>4)throw invalid("要求数量超限");
        List<String> issues=new ArrayList<>();
        coverage.stream().filter(c->c.status()!=CoverageStatus.MAPPED).forEach(c->issues.add(c.text()+"："+c.reason()));
        Map<String,String> ordinary=new TreeMap<>();
        for(var r:relaxations) {
            if(r==null || r.kind()==null || r.choice()==null || !Set.of(Kind.SAME_COURSE_DAY,Kind.CONSECUTIVE,Kind.DAILY_BALANCE,Kind.INTRA_PART_GAP).contains(r.kind())
                    || !Set.of("LOWER","STANDARD").contains(r.choice()))throw invalid("不支持的常规权重调整");
            if(ordinary.putIfAbsent(r.kind().name(),r.choice())!=null)throw invalid("重复常规调整");
        }
        var result=new ArrayList<RequirementRule>();
        Set<String> ids=new HashSet<>();
        for(var e:edits) {
            if(e==null || e.suggestion()==null || e.priorityClass()==null || !ids.add(e.id()))throw invalid("要求标识或类别无效");
            var s=e.suggestion();
            var candidate=candidates.stream().filter(c->c.ref().equals(e.scopeRef())).findFirst().orElse(null);
            if(candidate==null) {issues.add(e.id()+"：请选择唯一的教师、班级或教学任务");continue;}
            if(candidate.courseIds().isEmpty()) {issues.add(e.id()+"：范围没有参与排课的教学任务");continue;}
            Kind kind=s.kind(); boolean time=Set.of(Kind.FORBID_TIME,Kind.ALLOW_TIME_ONLY,Kind.PREFER_TIME).contains(kind);
            if(kind==Kind.FORBID_TIME && s.direction()==Direction.PREFER || kind==Kind.ALLOW_TIME_ONLY && s.direction()==Direction.AVOID)
                throw invalid("时间规则类型与方向矛盾，请重新解析或修改手工规则");
            if(kind==Kind.PREFER_TIME && s.direction()==null)throw invalid("时间偏好缺少安排或避开的方向");
            if(!time && e.priorityClass()==Priority.MUST){issues.add(e.id()+"：此目标仅支持本次优先或一般偏好，不能保证必须满足");continue;}
            Direction direction=s.direction()==null?(kind==Kind.FORBID_TIME?Direction.AVOID:Direction.PREFER):s.direction();
            if(time)kind=e.priorityClass()==Priority.MUST?(direction==Direction.AVOID?Kind.FORBID_TIME:Kind.ALLOW_TIME_ONLY):Kind.PREFER_TIME;
            Set<Integer> cells=time?cells(e.windows(),timeRules):Set.of();
            if(!time && !e.windows().isEmpty())throw invalid("非时间目标不能指定时间窗口");
            Strength strength=e.priorityClass()==Priority.MUST?null:e.weightStrength()==null?Strength.NORMAL:e.weightStrength();
            int layer=e.priorityClass()==Priority.MUST?-1:e.priorityClass()==Priority.SPECIAL?TimetableScorePolicy.SPECIAL_REQUIREMENTS:
                    RequirementSet.regularLevel(kind,direction,candidate.ref(),cells,timeRules.firstPeriod("下午"),timeRules.firstPeriod("晚上"));
            int base=layer==TimetableScorePolicy.SPECIAL_REQUIREMENTS?switch(kind){case SAME_COURSE_DAY,CONSECUTIVE->4;case DAILY_BALANCE->1;case INTRA_PART_GAP->4;default->4;}:
                    switch(kind){case SAME_COURSE_DAY->4;case CONSECUTIVE->12;case DAILY_BALANCE->20;case INTRA_PART_GAP->80;default->1;};
            if(layer!=TimetableScorePolicy.SPECIAL_REQUIREMENTS && "LOWER".equals(ordinary.get(kind.name())))base=Math.max(1,base/4);
            int multiplier=strength==Strength.FOCUS?4:strength==Strength.STRONG?2:1;
            Map<Integer,Set<Integer>> layers=new LinkedHashMap<>();
            if(kind==Kind.PREFER_TIME && e.priorityClass()==Priority.REGULAR && direction==Direction.AVOID) {
                for(Integer cell:cells) {
                    int mapped=cell/100==5 && cell%100>=timeRules.firstPeriod("下午") && cell%100<timeRules.firstPeriod("晚上")?TimetableScorePolicy.FRIDAY:
                            cell%100>=timeRules.firstPeriod("晚上")?TimetableScorePolicy.EVENING:candidate.ref().startsWith("TEACHER:")?TimetableScorePolicy.TEACHER_PREFERENCE:TimetableScorePolicy.PREFERENCE;
                    layers.computeIfAbsent(mapped,k->new TreeSet<>()).add(cell);
                }
            }else layers.put(layer,cells);
            for(var mapped:layers.entrySet())result.add(new RequirementRule(e.id(),kind,direction,e.priorityClass(),strength,candidate.ref(),candidate.courseIds(),candidate.classIds(),mapped.getValue(),mapped.getKey(),
                    e.priorityClass()==Priority.MUST?1:base*multiplier,List.of(s.evidenceText()),e.priorityOrigin(),e.suggestedPriority(),s.reason()));
        }
        // Overlapping synonymous scopes are compiled per task; one input repeated never stacks scores.
        var classFacts=new ArrayList<RequirementRule>();
        for(var rule:result) {
            if(rule.kind()!=Kind.DAILY_BALANCE && rule.kind()!=Kind.INTRA_PART_GAP){classFacts.add(rule);continue;}
            for(var cls:candidates)if(cls.type()==ScopeType.CLASS) {
                if(rule.scopeRef().startsWith("CLASS") && !rule.scopeRef().equals(cls.ref()))continue;
                var courseIds=new HashSet<>(rule.courseIds());courseIds.retainAll(cls.courseIds());if(courseIds.isEmpty())continue;
                classFacts.add(new RequirementRule(rule.id(),rule.kind(),rule.direction(),rule.priority(),rule.strength(),cls.ref(),courseIds,cls.classIds(),rule.cells(),rule.level(),rule.weight(),rule.evidence(),rule.origin(),rule.suggestedPriority(),rule.reason()));
            }
        }
        result=classFacts;
        Map<String,RequirementRule> merged=new LinkedHashMap<>();
        for(var rule:result) for(Long course:rule.time()?rule.courseIds():Set.of(-1L)) {
            String key=course+"|"+rule.kind()+"|"+rule.direction()+"|"+rule.priority()+"|"+(rule.level()>=TimetableScorePolicy.FRIDAY?rule.level():"general");
            if(rule.kind()==Kind.PREFER_TIME)key+="|"+rule.weight();
            if(!rule.time())key+="|"+new TreeSet<>(rule.courseIds())+"|"+new TreeSet<>(rule.classIds())+"|"+(rule.scopeRef().startsWith("CLASS_NAME:")?rule.scopeRef():"");
            var one=new RequirementRule(rule.id(),rule.kind(),rule.direction(),rule.priority(),rule.strength(),rule.scopeRef(),rule.time()?Set.of(course):rule.courseIds(),rule.classIds(),rule.cells(),rule.level(),rule.weight(),rule.evidence(),rule.origin(),rule.suggestedPriority(),rule.reason());
            var old=merged.get(key);
            if(old!=null) {
                if(old.weight()!=one.weight())issues.add(rule.id()+"：重复目标的强度不一致，请统一");
                var cells=new HashSet<>(old.cells());
                if(rule.kind()==Kind.ALLOW_TIME_ONLY || rule.kind()==Kind.PREFER_TIME && rule.direction()==Direction.PREFER)cells.retainAll(rule.cells());else cells.addAll(rule.cells());
                if(rule.kind()==Kind.PREFER_TIME && cells.isEmpty())issues.add(old.id()+" / "+rule.id()+"：独立的安排偏好没有共同时间，请明确取舍或合为一个允许窗口清单");
                var evidence=new LinkedHashSet<>(old.evidence());evidence.addAll(rule.evidence());
                var classes=new HashSet<>(old.classIds());classes.addAll(rule.classIds());
                one=new RequirementRule(old.id(),rule.kind(),rule.direction(),rule.priority(),rule.strength(),rule.scopeRef(),one.courseIds(),classes,cells,Math.min(old.level(),rule.level()),rule.weight(),List.copyOf(evidence),rule.origin(),rule.suggestedPriority(),rule.reason());
            }
            merged.put(key,one);
        }
        var normalized=new ArrayList<>(merged.values());
        for(int i=0;i<normalized.size();i++)for(int j=i+1;j<normalized.size();j++) {
            var a=normalized.get(i);var b=normalized.get(j);
            if(!a.time() && !b.time() && a.kind()==b.kind() && !Collections.disjoint(a.courseIds(),b.courseIds())
                    && (a.kind()!=Kind.DAILY_BALANCE && a.kind()!=Kind.INTRA_PART_GAP || a.scopeRef().equals(b.scopeRef())))
                issues.add(a.id()+" / "+b.id()+"：关系目标范围重复，请统一范围与类别后确认");
            if(!a.time() || !b.time() || Collections.disjoint(a.courseIds(),b.courseIds()))continue;
            boolean sameDirection=a.direction()==b.direction();
            if(sameDirection && a.priority()==b.priority() && a.weight()!=b.weight()
                    && !Collections.disjoint(a.cells(),b.cells()))
                issues.add(a.id()+" / "+b.id()+"：同义重复目标的档位不同，请统一");
            if(!Collections.disjoint(a.cells(),b.cells()) && (sameDirection && a.priority()!=b.priority()
                    || !sameDirection && a.priority()==b.priority() && a.priority()!=Priority.MUST && a.weight()==b.weight()))
                issues.add(a.id()+" / "+b.id()+"：重叠目标的类别或方向冲突，请明确取舍");
        }
        if(edits.isEmpty() && relaxations.isEmpty())issues.add("没有可执行的要求，请修改原文或手工录入支持的规则");
        return new Compilation(new RequirementSet(normalized,ordinary),issues.stream().distinct().toList());
    }
    public static Set<Integer> cells(List<Window> windows,ScheduleRules rules) {
        if(windows==null || windows.isEmpty() || windows.size()>20)throw invalid("时间规则必须有合法窗口");
        var cells=new TreeSet<Integer>();
        for(var w:windows) {
            if(w==null || w.part()==null || w.dayOfWeek()<1 || w.dayOfWeek()>5)throw invalid("仅支持每周周一至周五的时间窗口");
            int first=switch(w.part()){case MORNING,ALL->1;case AFTERNOON->rules.firstPeriod("下午");case EVENING->rules.firstPeriod("晚上");case PERIODS->w.startPeriod()==null?0:w.startPeriod();};
            int last=switch(w.part()){case MORNING->rules.firstPeriod("下午")-1;case AFTERNOON->rules.firstPeriod("晚上")-1;case EVENING,ALL->rules.totalPeriods();case PERIODS->w.endPeriod()==null?0:w.endPeriod();};
            if(first<1 || last<first || last>rules.totalPeriods() || w.part()!=Part.PERIODS && (w.startPeriod()!=null || w.endPeriod()!=null))throw invalid("窗口节次越界或字段不一致");
            for(int p=first;p<=last;p++)cells.add(cell(w.dayOfWeek(),p));
        }
        return Collections.unmodifiableSet(cells);
    }
    private static BusinessException invalid(String message){return new BusinessException(4001,message);}
}
