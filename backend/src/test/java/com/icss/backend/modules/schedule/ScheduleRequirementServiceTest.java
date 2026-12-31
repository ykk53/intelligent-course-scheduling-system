package com.icss.backend.modules.schedule;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.*;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.RequirementPreparation;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.requirements.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.*;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static com.icss.backend.modules.schedule.requirements.RequirementContracts.*;
import static com.icss.backend.modules.schedule.requirements.RequirementRule.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ScheduleRequirementServiceTest {
    final RequirementPreparationRepository preparations=mock(RequirementPreparationRepository.class);
    final SemesterRepository semesters=mock(SemesterRepository.class);
    final ScheduleJobRepository jobs=mock(ScheduleJobRepository.class);
    final RequirementContextService contexts=mock(RequirementContextService.class);
    final RequirementParserClient parser=mock(RequirementParserClient.class);
    @SuppressWarnings("unchecked") final ObjectProvider<ScheduleService> provider=mock(ObjectProvider.class);
    final ScheduleService schedules=mock(ScheduleService.class);
    final org.springframework.transaction.PlatformTransactionManager manager=mock(org.springframework.transaction.PlatformTransactionManager.class);
    final TransactionTemplate tx=new TransactionTemplate(manager);
    final ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
    final Map<String,RequirementPreparation> stored=new HashMap<>();
    final AtomicBoolean active=new AtomicBoolean();
    ScheduleRequirementService service;
    RequirementContextService.Context context;
    Semester semester;
    @BeforeEach void setup() {
        var actor=new UserSession();actor.setUserId(9L);actor.setRoles(Set.of("ADMIN"));AuthContext.set(actor);
        semester=new Semester();semester.setId(1L);semester.setCode("term");semester.setNeedsSchedule(1);
        when(semesters.findByCode("term")).thenReturn(Optional.of(semester));when(semesters.findByCodeForUpdate("term")).thenReturn(Optional.of(semester));when(semesters.findByIdForUpdate(1L)).thenReturn(Optional.of(semester));
        var course=new Course();course.setId(1L);course.setSemesterId(1L);course.setIsActive(1);
        context=new RequirementContextService.Context(Map.of(1L,course),List.of(),List.of(),List.of(),List.of(),
                List.of(new Candidate("ALL",ScopeType.ALL,"","全部",Set.of(1L),Set.of())),ScheduleRules.defaults(),"native-fingerprint");
        when(contexts.load(any(),any())).thenReturn(context);when(contexts.validateBaseline(any(),any(),any())).thenReturn(List.of());when(contexts.preflight(any(),any(),any(),any())).thenReturn(List.of());
        when(contexts.hash(any())).thenAnswer(i->UUID.nameUUIDFromBytes(Objects.toString(i.getArgument(0)).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString());
        when(manager.getTransaction(any())).thenAnswer(i->{assertFalse(active.get());
            org.springframework.transaction.TransactionDefinition definition=i.getArgument(0);
            assertEquals(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED,definition.getIsolationLevel());
            active.set(true);return mock(org.springframework.transaction.TransactionStatus.class);});
        doAnswer(i->{active.set(false);return null;}).when(manager).commit(any());
        doAnswer(i->{active.set(false);return null;}).when(manager).rollback(any());
        when(preparations.saveAndFlush(any())).thenAnswer(i->{RequirementPreparation row=i.getArgument(0);stored.put(row.getId(),row);return row;});
        when(preparations.save(any())).thenAnswer(i->i.getArgument(0));
        when(preparations.findById(anyString())).thenAnswer(i->Optional.ofNullable(stored.get(i.getArgument(0))));
        when(preparations.findForUpdate(anyString())).thenAnswer(i->Optional.ofNullable(stored.get(i.getArgument(0))));
        when(preparations.findOwnedSemesterId(anyString(),anyLong())).thenAnswer(i->{var row=stored.get(i.getArgument(0));return row!=null && row.getActorId().equals(i.getArgument(1))?Optional.of(row.getSemesterId()):Optional.empty();});
        when(preparations.findByActorIdAndRequestId(anyLong(),anyString())).thenAnswer(i->stored.values().stream().filter(r->Objects.equals(r.getActorId(),i.getArgument(0)) && Objects.equals(r.getRequestId(),i.getArgument(1))).findFirst());
        when(provider.getObject()).thenReturn(schedules);when(schedules.saveSchedule(any())).thenReturn(Map.of("scheduleId","saved"));when(schedules.runSmartSchedule(any())).thenReturn(Map.of("taskId","101"));
        when(parser.parse(any())).thenAnswer(i->{assertFalse(active.get(),"Flash cannot hold the database transaction open");return parsed();});
        service=new ScheduleRequirementService(preparations,semesters,jobs,contexts,parser,provider,tx,mapper,true);
    }
    @AfterEach void cleanup(){AuthContext.clear();}
    Parsed parsed(){return new Parsed(List.of(new Suggestion(Kind.PREFER_TIME,Direction.AVOID,ScopeType.ALL,"",List.of(new Window(5,Part.AFTERNOON,null,null)),null,null,"避开周五下午","未指定重要性")),List.of(),List.of(new Coverage("避开周五下午",CoverageStatus.MAPPED,"完整映射")));}
    Prepare input(){var run=new ScheduleRunRequest();run.setSemester("term");run.setSpecialRequirements("避开周五下午");run.setConstraints(List.of());var baseline=new ScheduleSaveRequest();baseline.setSemester("term");baseline.setPlacements(List.of());return new Prepare(run,baseline,null);}
    ScheduleRunRequest consume(View view,String key){var request=new ScheduleRunRequest();request.setSemester("term");request.setPreparationId(view.preparationId());request.setRevision(view.revision());request.setRequestId(key);return request;}
    @Test void sixRegularOptionsIncludingTeacherAdjacentDaysSurvivePrepareAndConsume() {
        var input=input();input.run().setConstraints(List.of("同课程尽量同天","连排课程优先","尽量避免周五下午排课",
                "尽量和历史课表保持一致","优先排课多的班级",
                com.icss.backend.modules.schedule.solver.ScheduleSolveOptions.TEACHER_COURSE_ADJACENT_DAYS));
        var view=service.prepare(new Prepare(input.run(),input.baseline(),parsed()));
        assertEquals(input.run().getConstraints(),view.snapshot().run().getConstraints());
        service.consume(consume(view,UUID.randomUUID().toString()));
        verify(schedules).runSmartSchedule(argThat(run->run.getConstraints().equals(input.run().getConstraints())));
    }
    @Test void confirmedPriorityUsesTheFrozenPreparationEvenWhenTheDraftChanges() {
        var input=input();var option=com.icss.backend.modules.schedule.solver.ScheduleSolveOptions.PRESERVE_IMPORTED_POSITION;
        input.run().setConstraints(List.of(option));
        var view=service.prepare(new Prepare(input.run(),input.baseline(),parsed()));
        input.run().setConstraints(List.of());
        service.consume(consume(view,UUID.randomUUID().toString()));
        verify(schedules).runSmartSchedule(argThat(run->run.getConstraints().equals(List.of(option))));
    }
    @Test void prepareCallsModelOutsideTransactionsAndNeverSavesOrStartsSchedule() {
        var view=service.prepare(input());assertEquals("READY",view.status());assertEquals("SERVER_DEFAULT",view.snapshot().rules().get(0).priorityOrigin());
        assertEquals("SERVER_DEFAULT",view.snapshot().rules().get(0).strengthOrigin());assertEquals(1,view.snapshot().revisions().size());
        verifyNoInteractions(schedules);verify(parser,times(1)).parse(any());
    }
    @Test void manualPrepareAndClassRevisionNeverCallModelAndKeepOriginalSuggestionAndAudit() {
        var input=input();var view=service.prepare(new Prepare(input.run(),input.baseline(),parsed()));
        var r=view.snapshot().rules().get(0);view=service.revise(view.preparationId(),new Revise(1,List.of(new Change(r.id(),r.scopeRef(),Priority.MUST,null,r.windows())),false));
        assertEquals(2,view.revision());assertEquals(Kind.FORBID_TIME,view.snapshot().compiled().rules().get(0).kind());assertEquals("USER_EDIT",view.snapshot().rules().get(0).priorityOrigin());
        assertNull(view.snapshot().rules().get(0).suggestedPriority());assertEquals(2,view.snapshot().revisions().size());verifyNoInteractions(parser,schedules);
    }
    @Test void expiredOrOldRevisionCannotConsumeAndNewRevisionCanRenewUnchangedInputs() {
        var view=service.prepare(input());stored.get(view.preparationId()).setExpiresAt(LocalDateTime.now().minusMinutes(1));
        assertThrows(BusinessException.class,()->service.consume(consume(view,UUID.randomUUID().toString())));
        assertEquals("EXPIRED",service.get(view.preparationId()).status());
        var renewed=service.revise(view.preparationId(),new Revise(1,List.of(),false));assertEquals(2,renewed.revision());
        assertThrows(BusinessException.class,()->service.consume(consume(view,UUID.randomUUID().toString())));verifyNoInteractions(schedules);
    }
    @Test void databaseConsumptionRetryReturnsSameTaskAndDifferentContentCannotReuseKey() {
        var view=service.prepare(input());String key=UUID.randomUUID().toString();var request=consume(view,key);
        var first=service.consume(request);assertEquals(first,service.consume(request));verify(schedules,times(1)).saveSchedule(any());verify(schedules,times(1)).runSmartSchedule(any());
        request.setRevision(999L);assertThrows(BusinessException.class,()->service.consume(request));
        assertEquals("CONSUMED",service.get(view.preparationId()).status());
        assertThrows(BusinessException.class,()->service.revise(view.preparationId(),new Revise(1,List.of(),false)));
    }
    @Test void contextChangingDuringModelCallCannotIssueExecutableSnapshot() {
        var changed=new RequirementContextService.Context(context.courses(),context.teachers(),context.classes(),context.preferences(),context.slots(),context.candidates(),context.timeRules(),"changed");
        when(contexts.load(any(),any())).thenReturn(context,context,changed);
        assertThrows(BusinessException.class,()->service.prepare(input()));assertTrue(stored.isEmpty());verifyNoInteractions(schedules);
    }
    @Test void roleOwnershipAndFeatureGateCannotBeBypassed() {
        var view=service.prepare(input());AuthContext.get().setUserId(10L);assertThrows(BusinessException.class,()->service.get(view.preparationId()));
        AuthContext.get().setRoles(Set.of("USER"));assertThrows(BusinessException.class,()->service.prepare(input()));
        AuthContext.clear();assertThrows(BusinessException.class,()->service.prepare(input()));
        var disabled=new ScheduleRequirementService(preparations,semesters,jobs,contexts,parser,provider,tx,mapper,false);
        assertThrows(BusinessException.class,()->disabled.prepare(input()));verifyNoInteractions(schedules);
    }
    @Test void regularRelaxationCanBeRevisedOnlyForOriginallyAcknowledgedTargets() {
        var input=input();input.run().setSpecialRequirements("每天课量可以放宽");
        var parsed=new Parsed(List.of(),List.of(new Relaxation(Kind.DAILY_BALANCE,"LOWER","每天课量可以放宽","明确放宽")),List.of(new Coverage("每天课量可以放宽",CoverageStatus.MAPPED,"全部映射")));
        var view=service.prepare(new Prepare(input.run(),input.baseline(),parsed));assertEquals(5,view.snapshot().compiled().ordinaryWeight(Kind.DAILY_BALANCE,20));
        var next=service.revise(view.preparationId(),new Revise(1,List.of(),false,Map.of(Kind.DAILY_BALANCE,"STANDARD")));
        assertEquals(20,next.snapshot().compiled().ordinaryWeight(Kind.DAILY_BALANCE,20));assertEquals(2,next.snapshot().revisions().size());
        assertThrows(BusinessException.class,()->service.revise(view.preparationId(),new Revise(2,List.of(),false,Map.of(Kind.CONSECUTIVE,"LOWER"))));
        verifyNoInteractions(parser,schedules);
    }
    @Test void missingOrInvalidatedBaselineSourceMarksPreparationInvalidWithoutReplayingIt() {
        var view=service.prepare(input());when(contexts.load(any(),any())).thenThrow(new BusinessException(4002,"旧来源任务已失效"));
        assertEquals("INVALIDATED",service.get(view.preparationId()).status());
        assertThrows(BusinessException.class,()->service.consume(consume(view,UUID.randomUUID().toString())));verifyNoInteractions(schedules);
    }
    @Test void preparationFromPreviousPriorityPolicyIsInvalidatedAndCannotExecute() throws Exception {
        var view=service.prepare(input());var row=stored.get(view.preparationId());
        var original=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.readTree(row.getSnapshotJson());
        original.put("policyVersion","overlap-first-requirements-v2");row.setSnapshotJson(mapper.writeValueAsString(original));
        assertEquals("INVALIDATED",service.get(view.preparationId()).status());
        assertThrows(BusinessException.class,()->service.consume(consume(view,UUID.randomUUID().toString())));
        assertThrows(BusinessException.class,()->service.revise(view.preparationId(),new Revise(1,List.of(),false)));
        verifyNoInteractions(schedules);
    }
}
