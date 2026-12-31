package com.icss.backend.modules.agent;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.service.*;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.course.entity.Course;
import com.icss.backend.modules.schedule.dto.*;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AgentJointAvailabilityTest {
    final AgentRuntimeV3Test f=new AgentRuntimeV3Test();
    final LessonRepository lessons=mock(LessonRepository.class);
    final ClassGroupRepository groups=mock(ClassGroupRepository.class);
    final ScheduleRuleService rules=mock(ScheduleRuleService.class);
    final ScheduleSolverService solver=mock(ScheduleSolverService.class);
    final TimeslotService slots=mock(TimeslotService.class);
    final AgentPendingActionRepository snapshots=mock(AgentPendingActionRepository.class);
    AgentChangeCandidateService candidates;
    @BeforeEach void setup(){
        f.setup();var theory=f.courses.findBySemesterIdAndIsActive(1L,1).get(0);theory.setTeachingClass("算法-241");
        var lab=new Course();lab.setId(11L);lab.setCourseName("算法");lab.setClassGroup("地信221");lab.setTeachingClass("算法-241A");
        when(f.courses.findBySemesterIdAndIsActive(1L,1)).thenReturn(List.of(theory,lab));
        var a=f.row(1,10);var b=f.row(2,11);a.setDay("周五");b.setDay("周五");b.setCourseId(11L);b.setSpan(2);
        var saved=new ScheduleResultVO();saved.setRules(ScheduleRules.defaults());saved.setPlacements(List.of(a,b));when(f.schedules.getScheduleBySemester(AgentRuntimeV3Test.CODE)).thenReturn(saved);
        var group=new ClassGroup();group.setId(7L);group.setClassName("地信221");when(groups.findBySemesterId(1L)).thenReturn(List.of(group));
        var assigned=new ArrayList<Lesson>();int index=0;
        for(var course:List.of(theory,lab)) {
            var task=new TeachingTask();task.setCourse(course);task.setSemester(f.semesters.findByCode(AgentRuntimeV3Test.CODE).orElseThrow());
            var slot=new Timeslot();slot.setId(50L+index);slot.setDayOfWeek(5);slot.setPeriodNumber(index==0?10:11);
            var lesson=new Lesson();lesson.setId(100L+index);lesson.setTeachingTask(task);lesson.setTimeslot(slot);lesson.setSpanUnits(index==0?1:2);lesson.setClassGroupIds("7");assigned.add(lesson);index++;
        }
        when(lessons.findAssignedBySemesterId(1L)).thenReturn(assigned);when(rules.getLessonRules(1L)).thenReturn(ScheduleRules.defaults());when(snapshots.snapshot(1L)).thenReturn("business-v1");
        when(slots.getTimeslot(anyLong(),anyInt(),anyInt())).thenAnswer(call->new TimeslotService.TimeslotVO(((Integer)call.getArgument(1))*100L+(Integer)call.getArgument(2),call.getArgument(1),call.getArgument(2)));
        var valid=new SwapCheckResult();valid.setValid(true);when(solver.checkBatchMoves(eq(1L),anyList())).thenReturn(valid);
        candidates=new AgentChangeCandidateService(f.contexts,f.tools,null,f.semesters,lessons,groups,slots,rules,solver,f.mapper,snapshots);
    }
    @AfterEach void clear(){f.clear();}
    Map<String,Object> task(){return Map.of("semester_code",AgentRuntimeV3Test.CODE,"source","saved","draft_slot",0,"class_name","地信221","course_name","算法");}
    @Test void jointDaytimeCandidatesContainBothMovesAndSelectedOrdinalKeepsExactTargets(){
        var context=f.open("joint-read");context.rememberTaskSelection(Map.of("scope",task(),"task_type","both"));
        var read=f.tools.execute(context,"read_timetable",f.args("class_name","地信221","course_name","算法"));
        var refs=new ArrayList<String>();f.mapper.valueToTree(read.facts()).path("placements").forEach(row->refs.add(row.path("row_ref").asText()));
        var group=candidates.groupAlternatives(context,read.sourceRef(),refs,"daytime",3);
        assertEquals(3,group.options().size());assertEquals(List.of("地信221"),group.affectedClasses());
        for(var option:group.options()) {
            var moves=f.mapper.valueToTree(option.get("moves"));assertEquals(2,moves.size());
            for(var move:moves)assertTrue(move.path("target_start").asInt()+move.path("period_count").asInt()-1<=8);
            assertEquals(0,option.get("other_courses_moved"));
        }
        var nativeResult=new com.icss.backend.modules.agent.dto.RuntimeToolResult("ok",group.sourceRef(),List.of(context.register(Map.of("kind","find_available_slots"))),group.scope(),group.sourceVersion(),
                Map.of("joint",true,"options",group.options(),"row_ref",group.dependencyRows().get(0).get("row_ref"),"required_part","daytime","validation_version","business-v1"),List.of(),List.of(),false,null,null);
        context.remember("find_available_slots",f.mapper.valueToTree(Map.of()),f.mapper.valueToTree(nativeResult));
        var published=AgentReplyFacts.publish(context,"find_available_slots",nativeResult,f.mapper);var facts=f.mapper.valueToTree(published.facts()).path("reply_facts");
        var result=f.mapper.valueToTree(Map.of("reply",Map.of("next_step","choose_slot","fact_refs",List.of(facts.get(0).path("fact_ref").asText()))));
        var options=AgentTaskContinuation.captureOptions(context,result,task());assertEquals(1,options.size());assertEquals("both",options.get(0).get("task_type"));assertEquals(2,((List<?>)options.get(0).get("moves")).size());
        assertFalse(options.get(0).toString().contains("row_ref"));
        context.selectSlot(options.get(0));var selected=f.mapper.valueToTree(group.options().get(0).get("moves"));var changes=new ArrayList<AgentChangeSelection.Move>();
        for(var move:selected){String ref=move.path("row_ref").asText();changes.add(new AgentChangeSelection.Move(ref,context.requireRow(group.sourceRef(),ref),move.path("target_day").asInt(),move.path("target_start").asInt()));}
        assertDoesNotThrow(()->AgentTaskContinuation.validate(context,changes));
        assertThrows(BusinessException.class,()->AgentTaskContinuation.validate(context,List.of(changes.get(0))));
        var altered=new ArrayList<>(changes);var first=altered.get(0);altered.set(0,new AgentChangeSelection.Move(first.rowRef(),first.original(),5,8));
        assertThrows(BusinessException.class,()->AgentTaskContinuation.validate(context,altered));
        verify(solver,never()).applyBatchMoves(anyLong(),anyList());
    }
    @Test void jointSearchCannotExpandUnselectedTaskTypeOrMixDifferentScopes(){
        var context=f.open("joint-rejected");context.rememberTaskSelection(Map.of("scope",task(),"task_type","theory"));
        var read=f.tools.execute(context,"read_timetable",f.args("class_name","地信221","course_name","算法"));var refs=new ArrayList<String>();f.mapper.valueToTree(read.facts()).path("placements").forEach(row->refs.add(row.path("row_ref").asText()));
        assertThrows(BusinessException.class,()->candidates.groupAlternatives(context,read.sourceRef(),refs,"daytime",3));
        context.rememberTaskSelection(Map.of("scope",task(),"task_type","both"));
        assertThrows(BusinessException.class,()->candidates.groupAlternatives(context,read.sourceRef(),List.of(refs.get(0),refs.get(0)),"daytime",3));
        verify(solver,never()).checkBatchMoves(anyLong(),anyList());
    }
    @Test void explicitCurrentUserCanChooseBothInAFreshSessionWithoutHistoricalSelection(){
        var context=f.open("joint-fresh");context.beginIdentityChecks("地信221的算法，理论课和实验课一起移到白天",List.of());
        var read=f.tools.execute(context,"read_timetable",f.args("class_name","地信221","course_name","算法"));var refs=new ArrayList<String>();f.mapper.valueToTree(read.facts()).path("placements").forEach(row->refs.add(row.path("row_ref").asText()));
        assertEquals(3,candidates.groupAlternatives(context,read.sourceRef(),refs,"daytime",3).options().size());
        assertEquals("both",context.rememberedTaskSelection().get("task_type"));
        var denied=f.open("joint-negative-explicit");denied.beginIdentityChecks("地信221的算法，不要理论课和实验课一起移动",List.of());
        var other=f.tools.execute(denied,"read_timetable",f.args("class_name","地信221","course_name","算法"));var otherRefs=new ArrayList<String>();f.mapper.valueToTree(other.facts()).path("placements").forEach(row->otherRefs.add(row.path("row_ref").asText()));
        assertThrows(BusinessException.class,()->candidates.groupAlternatives(denied,other.sourceRef(),otherRefs,"daytime",3));
    }
}
