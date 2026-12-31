package com.icss.backend.modules.agent.task;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.*;

public final class TaskContracts {
    private TaskContracts() {}
    public enum Kind { TRIAL, REPORT }
    public enum Collaboration { AUTO, KEY, STEP }
    public enum State { QUEUED, RUNNING, PAUSING, PAUSED, NEEDS_INPUT, WAITING_APPROVAL, COMPLETED, FAILED, CANCELLED }
    public enum Stage { PLAN, WORKFLOW, CHECK, STRATEGY, SOLVE, VERIFY, APPROVE, DONE }
    public record Create(@NotNull UUID requestId,@NotBlank @Size(max=20) String semesterCode,
                         @NotBlank @Size(max=1000) String goal,@NotNull Kind kind,Collaboration mode,
                         @Size(max=100) String className,@Size(max=200) Set<@Positive @NotNull Long> locks,
                         @Size(max=64) String sessionId) {}
    public record Command(@NotNull UUID requestId,@Positive long expectedRevision,
                          @NotNull UUID runId,@Size(max=32) String action,Collaboration mode,
                          @Size(max=1000) String text,Long checkpointId,UUID previewId,
                          @Size(max=64) String candidateHash,@Size(max=100) String className,
                          @Size(max=200) Set<@Positive @NotNull Long> locks,
                          @Positive Long courseId,@Min(1) @Max(5) Integer day,@Min(1) @Max(18) Integer period,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                          @Positive Long swapCourseId,
                          @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                          @Size(max=200) Set<@NotNull @Positive Long> sourceCourseIds) {
        public Command(UUID requestId,long expectedRevision,UUID runId,String action,Collaboration mode,
                       String text,Long checkpointId,UUID previewId,String candidateHash,String className,
                       Set<Long> locks,Long courseId,Integer day,Integer period) {
            this(requestId,expectedRevision,runId,action,mode,text,checkpointId,previewId,candidateHash,className,
                    locks,courseId,day,period,null,null);
        }
    }
    public record TeacherChoice(String alias,List<String> names) {}
    public record Event(long sequence,long revision,String type,String summary,LocalDateTime at) {}
    public record Checkpoint(long revision,Long parent,String goal,String className,Set<Long> locks,
                             String baseline,boolean candidate,String summary) {}
    public record Header(UUID id,String goal,long revision,State state,LocalDateTime updatedAt) {}
    public record Preference(@NotNull Collaboration mode,@NotNull @Size(max=500) String trialText) {}
    public record Tool(String name,String description,String effect,String scope) {}
    public record Capabilities(boolean enabled,boolean trial,boolean write,List<Tool> tools,boolean library) {
        public Capabilities(boolean enabled,boolean trial,boolean write,List<Tool> tools){this(enabled,trial,write,tools,false);}
    }
    public record CourseEvidence(String teacher,String weeks,String protection,List<String> checks) {}
    public record Policy(long version,int periods,List<String> facts,Map<Long,CourseEvidence> courses) {}
    public record Artifact(long revision,String baseline,List<Candidate> candidates,int scoreVersion,
                           long elapsedMillis,List<?> requirements,Object report,Map<Long,String> names,
                           com.icss.backend.modules.schedule.solver.ScheduleOverlapDetails.Report overlap,long missingTeachers,Policy policy) {}
    public record ReportRow(long courseId,String course,String teacher,List<String> classes,
                            boolean participating,boolean scheduled,int span) {}
    public record Report(String groupBy,Map<String,Integer> counts,List<ReportRow> rows,int examined) {}
    public record View(Task task,List<Event> events) {}
    public static class Task {
        public UUID id,runId,previewId;
        public String semesterCode,goal,className,sessionId,baseline,summary;
        public long revision=1,sequence;
        public int failovers;
        public List<TrialPolicy.Observation> attempts=new ArrayList<>();
        public String unmet;
        public int repairs;
        public Long parent;
        public Set<Long> locks=Set.of();
        public Kind kind;
        public Collaboration mode;
        public Stage stage=Stage.PLAN;
        public State state=State.QUEUED;
        public LocalDateTime expiresAt;
        public List<Checkpoint> checkpoints=new ArrayList<>();
        public TaskWorkflow.Flow flow;
        public TeacherChoice teacherChoice;
        public Report report;
        public TaskPlanner.Plan plan;
        public boolean applied,undo;
        public String preparationId,appliedBaseline;
        public String resultTaskId;
        void check(Command c) {
            if(revision!=c.expectedRevision() || !runId.equals(c.runId()))
                throw invalid("任务已更新至 R"+revision+"，请刷新后继续");
        }
        boolean active() {return state==State.QUEUED || state==State.RUNNING;}
        void checkpoint(boolean candidate) {
            checkpoints.removeIf(p->p.revision()==revision);
            checkpoints.add(new Checkpoint(revision,parent,goal,className,locks,baseline,candidate,summary));
        }
        void revoke() {previewId=null;expiresAt=null;runId=UUID.randomUUID();}
    }
    static BusinessException invalid(String text) {return new BusinessException(4002,text);}
}
