package com.icss.backend.modules.schedule.optimization;

import com.icss.backend.modules.schedule.dto.PlacementDTO;
import com.icss.backend.modules.schedule.dto.ScheduleSaveRequest;
import com.icss.backend.modules.schedule.requirements.RequirementSet;
import com.icss.backend.modules.schedule.solver.HistoricalTimetablePreference;
import com.icss.backend.modules.schedule.solver.ScheduleSolveOptions;
import com.icss.backend.modules.system.dto.ScheduleRules;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.*;

/** Versioned native contracts. No client-provided candidate positions or weights. */
public final class OptimizationContracts {
    private OptimizationContracts() { }
    public static final int VERSION=1;
    public static final String TYPE="schedule_optimization", UNDO="schedule_optimization_undo";
    public static final String AUDIT_TYPE="OPTIMIZATION", AUDIT_UNDO="OPTIMIZATION_UNDO";
    public enum Mode { BALANCE, INSERT }
    public static final int MAX_REQUESTED_TASKS = 20;
    public enum Status { QUEUED,RUNNING,READY,NEEDS_INPUT,NO_CANDIDATE,FAILED,CANCELLED,STALE,APPLIED,INTERRUPTED }
    public record Prepare(@NotBlank @Size(max=64) String sessionId,
            @NotBlank @Size(max=36) String requestId,@NotBlank @Size(max=20) String semesterCode,
            @NotNull Mode mode,@NotBlank @Size(max=100) String className,
            @Size(max=MAX_REQUESTED_TASKS) Set<@Positive Long> requestedCourseIds,@Size(max=200) Set<@Positive Long> lockedCourseIds,
            Boolean allowCrossClass,@Min(0) @Max(24) Integer maxMoves,
            @Min(1000) @Max(60000) Long budgetMillis,
            @Size(max=1000) String requirementsText,@Valid ScheduleSaveRequest workbench) { }
    public record Revision(@Min(1) long expectedRevision,@NotNull @Valid Prepare request) { }
    public record Select(@NotBlank String sessionId,@Min(1) long revision,@NotBlank String candidateId,@NotBlank String candidateHash) { }
    public record Cancel(@NotBlank String sessionId,@Min(1) long revision) { }
    public record Undo(@NotBlank String sessionId,@NotBlank String requestId,@Min(1) long revision) { }
    public record Action(int version,String type,String preparationId,long revision,String candidateId,String candidateHash,String runtimeBuild) { }
    public record TaskFact(long courseId,Long taskId,String name,String subjectCode,String teachingClass,
            String teacherName,Long teacherId,String campus,boolean bound,int defaultSpan,
            Map<String,Long> classes,String weeks,String location,boolean differentDay,
            Long publicImportId,Integer publicDay,Integer publicStartUnit,Boolean importPositionLocked,String taskTimeText,String taskHourType) {
        public TaskFact(long courseId,Long taskId,String name,String subjectCode,String teachingClass,String teacherName,Long teacherId,String campus,boolean bound,int defaultSpan,Map<String,Long> classes,String weeks,String location,boolean differentDay,Long publicImportId,Integer publicDay,Integer publicStartUnit){this(courseId,taskId,name,subjectCode,teachingClass,teacherName,teacherId,campus,bound,defaultSpan,classes,weeks,location,differentDay,publicImportId,publicDay,publicStartUnit,null,null,null);}
        public TaskFact(long courseId,Long taskId,String name,String subjectCode,String teachingClass,String teacherName,Long teacherId,String campus,boolean bound,int defaultSpan,Map<String,Long> classes,String weeks,String location,boolean differentDay){this(courseId,taskId,name,subjectCode,teachingClass,teacherName,teacherId,campus,bound,defaultSpan,classes,weeks,location,differentDay,null,null,null);}
        public TaskFact(long courseId,Long taskId,String name,String subjectCode,String teachingClass,String teacherName,Long teacherId,String campus,boolean bound,int defaultSpan,Map<String,Long> classes,String weeks,String location){this(courseId,taskId,name,subjectCode,teachingClass,teacherName,teacherId,campus,bound,defaultSpan,classes,weeks,location,false);}
        public TaskFact(long courseId,Long taskId,String name,String subjectCode,String teachingClass,String teacherName,Long teacherId,String campus,boolean bound,int defaultSpan,Map<String,Long> classes,String weeks){this(courseId,taskId,name,subjectCode,teachingClass,teacherName,teacherId,campus,bound,defaultSpan,classes,weeks,null,false);}
    }
    public record Slot(long id,int day,int period) { }
    public record Preference(Long teacherId,int day,String periods,int level) { }
    public record Baselines(List<PlacementDTO> saved,List<PlacementDTO> workbench,List<PlacementDTO> actual,
            List<PlacementDTO> published,String sourceTaskId,boolean hasWorkbench,String workbenchHash) { }
    public record Change(long courseId,String name,String taskType,String teacher,List<String> classes,
            PlacementDTO before,PlacementDTO after,String kind) { }
    public record Metrics(Map<String,List<Integer>> dailyLoads,Map<String,Integer> maximumDailyLoad,
            long balance,int gaps,int eveningUnits,int totalUnits,int taskCount) { }
    public record Candidate(String id,String label,String hash,List<PlacementDTO> placements,
            List<Change> optimizationChanges,List<Change> formalChanges,List<Change> workbenchChanges,
            List<Change> actualSynchronization,List<Change> publishedSynchronization,
            Metrics before,Metrics after,int moved,int inserted,Set<Long> includedCourseIds,Set<Long> remainingCourseIds,
            Set<String> affectedClasses,Set<String> affectedTeachers,String score,String validation) { }
    public record Receipt(String preparationId,long revision,String resultTaskId,Long planId,Integer planVersion,
            String inputFingerprint,String resultFingerprint,List<PlacementDTO> placements,int requested,
            int inserted,int scheduled,int remaining,boolean undo,LocalDateTime appliedAt) { }
    public record Snapshot(int version,Prepare request,Baselines baselines,ScheduleRules rules,ScheduleRules currentRules,
            List<TaskFact> catalog,List<Slot> slots,List<Preference> preferences,RequirementSet inheritedRequirements,
            RequirementSet effectiveRequirements,ScheduleSolveOptions solveOptions,List<HistoricalTimetablePreference> history,
            List<String> issues,List<Candidate> candidates,Receipt receipt,String undoOfId,Long undoOfRevision,
            long elapsedMillis,String searchConclusion) {
        public Snapshot withCandidates(List<Candidate> value,long elapsed,String conclusion) {
            return new Snapshot(version,request,baselines,rules,currentRules,catalog,slots,preferences,inheritedRequirements,
                    effectiveRequirements,solveOptions,history,issues,value,receipt,undoOfId,undoOfRevision,elapsed,conclusion);
        }
        public Snapshot withReceipt(Receipt value) {
            return new Snapshot(version,request,baselines,rules,currentRules,catalog,slots,preferences,inheritedRequirements,
                    effectiveRequirements,solveOptions,history,issues,candidates,value,undoOfId,undoOfRevision,elapsedMillis,searchConclusion);
        }
    }
    public record View(String preparationId,long revision,Status status,LocalDateTime expiresAt,String inputFingerprint,
            String workbenchFingerprint,Snapshot snapshot,String errorCode,String errorMessage) { }
}
