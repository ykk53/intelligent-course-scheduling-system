package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentSupplementaryReadToolsTest {
    final AgentRuntimeV3Test fixture=new AgentRuntimeV3Test();
    final ScheduleSolverService solver=mock(ScheduleSolverService.class);
    final AlternativeSlotService alternatives=mock(AlternativeSlotService.class);
    final ScheduleChangeLogService history=mock(ScheduleChangeLogService.class);
    final ScheduleJobRepository jobs=mock(ScheduleJobRepository.class);
    final AgentPendingActionRepository snapshots=mock(AgentPendingActionRepository.class);
    AgentSupplementaryReadTools tools;
    @BeforeEach void setup() {
        fixture.setup();
        var nativeLessons=mock(LessonRepository.class);var groups=mock(ClassGroupRepository.class);var rules=mock(ScheduleRuleService.class);
        var group=new ClassGroup();group.setId(7L);group.setClassName("地信221");when(groups.findBySemesterId(1L)).thenReturn(List.of(group));
        var task=new TeachingTask();task.setSemester(fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow());
        task.setCourse(fixture.courses.findBySemesterIdAndIsActive(1L,1).get(0));
        var slot=new Timeslot();slot.setId(55L);slot.setDayOfWeek(1);slot.setPeriodNumber(1);
        var lesson=new Lesson();lesson.setId(9001L);lesson.setTeachingTask(task);lesson.setTimeslot(slot);lesson.setSpanUnits(1);lesson.setClassGroupIds("7");
        when(nativeLessons.findAssignedBySemesterId(1L)).thenReturn(List.of(lesson));when(rules.getLessonRules(1L)).thenReturn(ScheduleRules.defaults());
        when(snapshots.snapshot(1L)).thenReturn("native-v1");
        var rows=new AgentChangeCandidateService(fixture.contexts,fixture.tools,null,fixture.semesters,nativeLessons,groups,null,rules,solver,fixture.mapper,snapshots);
        tools=new AgentSupplementaryReadTools(fixture.contexts,rows,alternatives,solver,history,jobs,fixture.semesters,fixture.mapper);
    }
    @AfterEach void clear(){fixture.clear();}
    @Test void availableSlotsUseObservedRowMappingInsteadOfPlacementIdAndNeverGrantActionAuthority() {
        var context=fixture.open("available");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String row=(String)((Map<?,?>)((List<?>)read.facts().get("placements")).get(0)).get("row_ref");
        when(alternatives.findAlternatives(9001L,null,null,3,true)).thenReturn(List.of(new AlternativeSlotDTO(77L,2,"周二",1,1,"周二 第1节","该移动校验通过")));
        var result=tools.execute(context,"find_available_slots",fixture.mapper.valueToTree(Map.of("source_ref",read.sourceRef(),"row_ref",row)));
        assertEquals("ok",result.status());assertEquals(false,result.facts().get("exhaustive"));assertEquals(true,result.facts().get("requires_candidate_check"));
        assertFalse(result.facts().containsKey("actionId"));assertFalse(result.facts().containsKey("candidate_ref"));
        verify(alternatives).findAlternatives(9001L,null,null,3,true);
        verify(solver).verifySavedCoverage(1L);
    }
    @Test void unseenRowsAndArbitraryNativeIdsNeverReachAvailableSlotService() {
        var context=fixture.open("forged");var input=fixture.mapper.valueToTree(Map.of("source_ref","forged","row_ref","1"));
        assertThrows(BusinessException.class,()->tools.execute(context,"find_available_slots",input));
        assertThrows(BusinessException.class,()->tools.execute(context,"find_available_slots",fixture.mapper.valueToTree(Map.of("lesson_id",9001))));
        verifyNoInteractions(alternatives);
    }
    @Test void eveningRequirementFiltersNativeSearchInsteadOfRerankingAnUnfilteredFiveResults(){
        var context=fixture.open("evening-filter");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String row=(String)((Map<?,?>)((List<?>)read.facts().get("placements")).get(0)).get("row_ref");
        when(alternatives.findAlternatives(9001L,null,null,3,true,"晚上")).thenReturn(List.of(new AlternativeSlotDTO(77L,2,"周二",9,1,"周二 第9节","该移动校验通过")));
        var result=tools.execute(context,"find_available_slots",fixture.mapper.valueToTree(Map.of("source_ref",read.sourceRef(),"row_ref",row,"required_part","evening")));
        assertEquals("evening",result.facts().get("required_part"));assertEquals(true,result.facts().get("time_part_filter_applied"));
        verify(alternatives).findAlternatives(9001L,null,null,3,true,"晚上");verify(alternatives,never()).findAlternatives(9001L,null,null,3,true);
        var projected=AgentReplyFacts.publish(context,"find_available_slots",result,fixture.mapper);
        assertTrue(projected.facts().toString().contains("晚间"));
    }
    @Test void availabilityReadsTheExactObservedCoursesJointClassesWithoutAnotherModelRoundTrip(){
        var groups=mock(ClassGroupRepository.class);var lessons=mock(LessonRepository.class);var ruleReader=mock(ScheduleRuleService.class);
        var a=new ClassGroup();a.setId(7L);a.setClassName("地信221");var b=new ClassGroup();b.setId(8L);b.setClassName("合班乙");when(groups.findBySemesterId(1L)).thenReturn(List.of(a,b));
        var course=fixture.courses.findBySemesterIdAndIsActive(1L,1).get(0);course.setClassGroup("地信221;合班乙");
        var one=fixture.row(1,1);var two=fixture.row(2,1);two.setClassName("合班乙");var saved=new com.icss.backend.modules.schedule.dto.ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(one,two));when(fixture.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var task=new TeachingTask();task.setCourse(course);task.setSemester(fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow());
        var slot=new Timeslot();slot.setId(55L);slot.setDayOfWeek(1);slot.setPeriodNumber(1);var lesson=new Lesson();lesson.setId(9001L);lesson.setTeachingTask(task);lesson.setTimeslot(slot);lesson.setSpanUnits(1);lesson.setClassGroupIds("7,8");
        when(lessons.findAssignedBySemesterId(1L)).thenReturn(List.of(lesson));when(ruleReader.getLessonRules(1L)).thenReturn(ScheduleRules.defaults());
        var mapping=new AgentChangeCandidateService(fixture.contexts,fixture.tools,null,fixture.semesters,lessons,groups,null,ruleReader,solver,fixture.mapper,snapshots);
        var reader=new AgentSupplementaryReadTools(fixture.contexts,mapping,alternatives,solver,history,jobs,fixture.semesters,fixture.mapper);
        var c=fixture.open("native-joint-dependency");var narrow=fixture.tools.execute(c,"read_timetable",fixture.args("class_name","地信221"));
        String ref=fixture.mapper.valueToTree(narrow.facts()).path("placements").get(0).path("row_ref").asText();
        var result=reader.execute(c,"find_available_slots",fixture.mapper.valueToTree(Map.of("source_ref",narrow.sourceRef(),"row_ref",ref,"required_part","evening")));
        assertEquals(true,result.facts().get("read_dependency"));assertEquals(2,((List<?>)result.facts().get("placements")).size());assertEquals(List.of("合班乙","地信221"),result.facts().get("affected_classes"));
        assertNotEquals(narrow.sourceRef(),result.sourceRef());assertEquals("",result.scope().get("class_name"));assertEquals("地信221",AgentQueryMemory.capture(c,Map.of()).get("class_name"));
        assertFalse(result.facts().containsKey("candidate_ref"));assertFalse(result.facts().containsKey("actionId"));
    }
    @Test void changedNativeRulesOrResourcesRevokePriorAvailabilityAndSavedRows() {
        var context=fixture.open("native-stale");var read=fixture.tools.execute(context,"read_timetable",fixture.args());
        String row=(String)((Map<?,?>)((List<?>)read.facts().get("placements")).get(0)).get("row_ref");
        var input=fixture.mapper.valueToTree(Map.of("source_ref",read.sourceRef(),"row_ref",row));
        var first=tools.execute(context,"find_available_slots",input);assertEquals("empty",first.status());
        when(snapshots.snapshot(1L)).thenReturn("native-v2");
        assertEquals(4091,assertThrows(BusinessException.class,()->tools.execute(context,"find_available_slots",input)).getCode());
        assertFalse(context.hasSource(read.sourceRef()));assertFalse(context.hasEvidence(first.evidenceRefs().get(0)));
    }
    @Test void foreignSemesterTaskCannotBeReadEvenWhenItsNumericIdExists() {
        var job=new ScheduleJob();job.setId(10L);var other=new com.icss.backend.modules.report.entity.Semester();other.setId(2L);job.setSemester(other);
        when(jobs.findById(10L)).thenReturn(Optional.of(job));
        assertEquals(4030,assertThrows(BusinessException.class,()->tools.execute(fixture.open("foreign"),"read_task_progress",fixture.args("task_id","10"))).getCode());
        verifyNoInteractions(solver);
    }
    @Test void taskProgressOmitsRawErrorsAndDoesNotTreatMissingPlacementsAsZero() {
        var job=new ScheduleJob();job.setId(10L);job.setSemester(fixture.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow());when(jobs.findById(10L)).thenReturn(Optional.of(job));
        var progress=new ScheduleTaskVO();progress.setStatus("failed");progress.setErrorMessage("private diagnostic detail");when(solver.getTaskStatus("10")).thenReturn(progress);
        var result=tools.execute(fixture.open("progress"),"read_task_progress",fixture.args("task_id","10"));
        assertEquals("failed",result.facts().get("status"));assertNull(result.facts().get("placement_count"));
        assertFalse(result.facts().toString().contains("private diagnostic"));assertEquals(true,result.facts().get("failure_details_available"));
        verify(solver,never()).startSolve(any(),any());
    }
    @Test void differentlyLimitedHistoryReadsShareOneSnapshotWithoutFalseStaleness() {
        when(history.listRecent(AgentRuntimeV3Test.CODE,50)).thenReturn(List.of(
                new ScheduleChangeLogVO(1L,"BATCH","调整","甲","APPLIED",true,null,null),
                new ScheduleChangeLogVO(2L,"SINGLE","撤销","乙","UNDONE",false,null,null)));
        var context=fixture.open("history");
        var one=tools.execute(context,"read_change_history",fixture.args("limit",1));
        var two=tools.execute(context,"read_change_history",fixture.args("limit",2));
        assertEquals(one.sourceVersion(),two.sourceVersion());assertTrue(context.hasEvidence(one.evidenceRefs().get(0)));
        assertEquals(1,one.facts().get("returned_count"));assertEquals(2,two.facts().get("returned_count"));
        assertEquals(false,one.facts().get("exhaustive"));assertEquals(true,two.facts().get("exhaustive"));
        assertEquals(2,one.facts().get("visible_total_count"));
        assertFalse(one.facts().toString().contains("undoable"));verify(history,never()).undoById(any());
    }
    @Test void fullInternalHistoryWindowDoesNotPretendItsVisibleTotalIsKnown() {
        var row=new ScheduleChangeLogVO(1L,"BATCH","调整","甲","APPLIED",true,null,null);
        when(history.listRecent(AgentRuntimeV3Test.CODE,50)).thenReturn(Collections.nCopies(50,row));
        var result=tools.execute(fixture.open("history-window"),"read_change_history",fixture.args("limit",20));
        assertEquals(false,result.facts().get("exhaustive"));assertNull(result.facts().get("visible_total_count"));
        assertEquals(20,result.facts().get("returned_count"));
    }
    @Test void unspecifiedTaskQueriesOnlyTheCurrentActorsLatestTaskAndEmptyIsNotFabricatedProgress() {
        var result=tools.execute(fixture.open("latest"),"read_task_progress",fixture.args());
        assertEquals("empty",result.status());assertEquals("no_owned_task",result.facts().get("reason"));
        verify(jobs).findFirstBySemesterIdAndCreatedByOrderByCreatedAtDesc(1L,1L);
        verifyNoInteractions(solver);
    }
}
