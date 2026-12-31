package com.icss.backend.modules.schedule;

import ai.timefold.solver.core.api.score.ScoreManager;
import ai.timefold.solver.core.api.score.buildin.bendablelong.BendableLongScore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.schedule.dto.BatchMoveRequest;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.impl.ScheduleSolverServiceImpl;
import com.icss.backend.modules.schedule.solver.TimetableSolution;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExplicitBatchMoveTest {
    final LessonRepository lessons=mock(LessonRepository.class);
    final TimeslotRepository slots=mock(TimeslotRepository.class);
    final SemesterRepository semesters=mock(SemesterRepository.class);
    final TeacherPreferenceRepository preferences=mock(TeacherPreferenceRepository.class);
    final ManualScheduleEntryRepository manual=mock(ManualScheduleEntryRepository.class);
    final ClassGroupRepository groups=mock(ClassGroupRepository.class);
    ScheduleSolverServiceImpl service;
    List<Timeslot> timeslots;
    List<Lesson> assigned;
    @BeforeEach void setup() {
        timeslots=TheoryLabSolverTest.slots();
        var first=TheoryLabSolverTest.lesson(1,TheoryLabBindingSupportTest.course(1,"甲班",2));
        var second=TheoryLabSolverTest.lesson(2,TheoryLabBindingSupportTest.course(2,"甲班",3));
        var semester=new Semester();semester.setId(1L);semester.setNeedsSchedule(1);
        first.getTeachingTask().setSemester(semester);second.getTeachingTask().setSemester(semester);
        first.setTimeslot(at(1,1));second.setTimeslot(at(1,4));assigned=List.of(first,second);
        when(lessons.findAssignedBySemesterId(1L)).thenReturn(assigned);
        when(slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc()).thenReturn(timeslots);
        when(semesters.findByIdForUpdate(1L)).thenReturn(Optional.of(semester));
        var rules=mock(ScheduleRuleService.class);
        when(rules.getLessonRules(1L)).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(6,6,6),false,true,1L));
        var score=ScoreManager.<TimetableSolution,BendableLongScore>create(TheoryLabSolverTest.factory(1));
        service=new ScheduleSolverServiceImpl(null,score,semesters,null,null,lessons,slots,mock(TeacherRepository.class),preferences,
                null,mock(SchedulePlanRepository.class),mock(SchedulePlanItemRepository.class),manual,
                groups,null,null,null,new ObjectMapper(),rules);
    }
    Timeslot at(int day,int period){return timeslots.stream().filter(slot->slot.getDayOfWeek()==day && slot.getPeriodNumber()==period).findFirst().orElseThrow();}
    BatchMoveRequest move(int index,int day,int period){var lesson=assigned.get(index);return new BatchMoveRequest(lesson.getId(),lesson.getTimeslot().getId(),at(day,period).getId());}
    @Test void unequalLengthSwapIsCheckedTogetherWithRealConstraintProviderAndNoWrites() {
        assertTrue(service.checkBatchMoves(1L,List.of(move(0,1,4),move(1,1,1))).isValid());
        assertEquals(1,assigned.get(0).getTimeslot().getPeriodNumber());assertEquals(4,assigned.get(1).getTimeslot().getPeriodNumber());
        verify(lessons,never()).save(any());
    }
    @Test void nativeTeacherAndClassConflictsAreNotBypassed() {
        assertFalse(service.checkBatchMoves(1L,List.of(move(0,1,4))).isValid());
        TeacherPreference forbidden=new TeacherPreference();forbidden.setTeacher(assigned.get(0).getTeachingTask().getTeacher());
        forbidden.setDayOfWeek(2);forbidden.setPeriodLabel("3-4");forbidden.setPreferenceLevel(-1);
        when(preferences.findBySemesterId(1L)).thenReturn(List.of(forbidden));
        assertFalse(service.checkBatchMoves(1L,List.of(move(0,2,3))).isValid());
        verify(lessons,never()).save(any());
    }
    @Test void staleSourceAndForeignSemesterCannotEnterSimulation() {
        var stale=move(0,2,1);stale.setSourceTimeslotId(999999L);
        assertThrows(BusinessException.class,()->service.checkBatchMoves(1L,List.of(stale)));
        assertThrows(BusinessException.class,()->service.checkBatchMoves(2L,List.of(move(0,2,1))));
        assertThrows(BusinessException.class,()->service.checkBatchMoves(1L,List.of(move(0,2,1),move(0,3,1))));
    }
    @Test void applyUsesTheSameCombinedValidationAndPreservesDurations() {
        var result=service.applyBatchMoves(1L,List.of(move(0,1,4),move(1,1,1)));
        assertEquals(2,result.size());assertEquals(4,assigned.get(0).getTimeslot().getPeriodNumber());
        assertEquals(1,assigned.get(1).getTimeslot().getPeriodNumber());
        assertEquals(2,assigned.get(0).getSpanUnits());assertEquals(3,assigned.get(1).getSpanUnits());
        verify(lessons,times(2)).save(any());
    }
    @Test void anUnmappedManualOnlyCourseCannotDisappearFromNativeConflictChecks() {
        var group=new ClassGroup();group.setId(1L);group.setClassName("甲班");when(groups.findBySemesterId(1L)).thenReturn(List.of(group));
        var saved=new ArrayList<ManualScheduleEntry>();
        for(var lesson:assigned) {
            var row=new ManualScheduleEntry();row.setCourseId(lesson.getTeachingTask().getCourse().getId());row.setClassName("甲班");
            row.setDay("周一");row.setStartUnit(lesson.getTimeslot().getPeriodNumber());row.setSpanUnits(lesson.getSpanUnits());saved.add(row);
        }
        when(manual.findBySemesterIdOrderBySortOrderAscIdAsc(1L)).thenReturn(saved);
        assertTrue(service.checkBatchMoves(1L,List.of(move(0,2,1))).isValid());
        var manualOnly=new ManualScheduleEntry();manualOnly.setCourseId(999L);manualOnly.setClassName("甲班");
        manualOnly.setDay("周二");manualOnly.setStartUnit(1);manualOnly.setSpanUnits(2);saved.add(manualOnly);
        assertThrows(BusinessException.class,()->service.checkBatchMoves(1L,List.of(move(0,2,1))));
        verify(lessons,never()).save(any());
    }
}
