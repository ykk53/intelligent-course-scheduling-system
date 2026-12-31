package com.icss.backend.modules.schedule.requirements;

import com.icss.backend.modules.schedule.dto.ScheduleRunRequest;
import com.icss.backend.modules.schedule.dto.ScheduleSaveRequest;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.time.LocalDateTime;
import java.util.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;

public final class RequirementContracts {
    private RequirementContracts() { }
    public enum ScopeType { ALL, TEACHER, CLASS, TASK }
    public enum Part { MORNING, AFTERNOON, EVENING, ALL, PERIODS }
    public enum CoverageStatus { MAPPED, NEEDS_INPUT, UNSUPPORTED }
    public record Window(int dayOfWeek, Part part, Integer startPeriod, Integer endPeriod) { }
    public record Suggestion(Kind kind, Direction direction, ScopeType scopeType, String objectText,
            List<Window> windows, Priority priorityClass, Strength weightStrength, String evidenceText, String reason) { }
    public record Relaxation(Kind kind, String choice, String evidenceText, String reason) {
        public Relaxation(Kind kind,String choice,String evidenceText){this(kind,choice,evidenceText,null);}
    }
    public record Coverage(String text, CoverageStatus status, String reason) { }
    public record Parsed(List<Suggestion> rules, List<Relaxation> relaxations, List<Coverage> coverage) { }
    /** Parser-facing subset: execution-only settings such as the solve time limit stay in Java. */
    public record ParserTimeRules(ScheduleRules.PeriodCounts periodCounts, Boolean allowCourseOverlap, Boolean allowCrossPeriod, Long version) {
        public static ParserTimeRules of(ScheduleRules rules) {
            return new ParserTimeRules(rules.periodCounts(), rules.allowCourseOverlap(), rules.allowCrossPeriod(), rules.version());
        }
    }
    public record ParseContext(String sourceText, List<String> fragments, List<Candidate> candidates, ParserTimeRules timeRules) {
        public ParseContext(String sourceText, List<String> fragments, List<Candidate> candidates, ScheduleRules timeRules) {
            this(sourceText, fragments, candidates, ParserTimeRules.of(timeRules));
        }
    }
    public record Candidate(String ref, ScopeType type, String name, String label, Set<Long> courseIds, Set<Long> classIds) { }
    public record EditableRule(String id, Suggestion suggestion, String scopeRef, Priority priorityClass,
            Strength weightStrength, List<Window> windows, String priorityOrigin, Priority suggestedPriority, String strengthOrigin) {
        public EditableRule(String id,Suggestion suggestion,String scopeRef,Priority priorityClass,Strength weightStrength,
                List<Window> windows,String priorityOrigin,Priority suggestedPriority) {
            this(id,suggestion,scopeRef,priorityClass,weightStrength,windows,priorityOrigin,suggestedPriority,
                    priorityClass==Priority.MUST?"NOT_APPLICABLE":suggestion.weightStrength()==null?"SERVER_DEFAULT":"EXPLICIT_TEXT");
        }
    }
    public record RevisionAudit(long revision,LocalDateTime at,String action,List<EditableRule> rules,List<Relaxation> relaxations) { }
    public record PublishedReport(String taskId,Long planId,Integer planVersion,List<Map<String,Object>> entries,
            List<Map<String,Object>> regularAdjustments,String fingerprint) { }
    public record Prepare(ScheduleRunRequest run, ScheduleSaveRequest baseline, Parsed manualRules) { }
    public record Change(String ruleId, String scopeRef, Priority priorityClass, Strength weightStrength, List<Window> windows) { }
    public record Revise(long expectedRevision, List<Change> changes, boolean cancel, Map<Kind,String> regularWeightChoices) {
        public Revise(long expectedRevision,List<Change> changes,boolean cancel){this(expectedRevision,changes,cancel,Map.of());}
    }
    public record Snapshot(String sourceText, ScheduleRunRequest run, ScheduleSaveRequest baseline,
            List<EditableRule> rules, List<Relaxation> relaxations, List<Coverage> coverage,
            List<Candidate> candidates, RequirementSet compiled, List<String> issues, ScheduleRules timeRules,
            String policyVersion, String inputFingerprint, List<RevisionAudit> revisions, PublishedReport publishedReport) {
        public Snapshot(String sourceText,ScheduleRunRequest run,ScheduleSaveRequest baseline,List<EditableRule> rules,
                List<Relaxation> relaxations,List<Coverage> coverage,List<Candidate> candidates,RequirementSet compiled,
                List<String> issues,ScheduleRules timeRules,String policyVersion,String inputFingerprint) {
            this(sourceText,run,baseline,rules,relaxations,coverage,candidates,compiled,issues,timeRules,policyVersion,inputFingerprint,List.of(),null);
        }
        public Snapshot withAudit(long revision,String action,List<RevisionAudit> previous) {
            var audit=new ArrayList<>(previous==null?List.<RevisionAudit>of():previous);
            audit.add(new RevisionAudit(revision,LocalDateTime.now(),action,rules,relaxations));
            return new Snapshot(sourceText,run,baseline,rules,relaxations,coverage,candidates,compiled,issues,timeRules,policyVersion,inputFingerprint,List.copyOf(audit),publishedReport);
        }
        public Snapshot withReport(PublishedReport report){return new Snapshot(sourceText,run,baseline,rules,relaxations,coverage,candidates,compiled,issues,timeRules,policyVersion,inputFingerprint,revisions,report);}
    }
    public record View(String preparationId, long revision, String status, LocalDateTime expiresAt,
            Snapshot snapshot, String taskId, Long confirmedRevision) { }
    public record Compilation(RequirementSet rules, List<String> issues) { }
}
