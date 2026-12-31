package com.icss.backend.modules.schedule;
import com.icss.backend.modules.schedule.dto.SwapCheckResult;
import com.icss.backend.modules.schedule.entity.*;
import com.icss.backend.modules.schedule.repository.*;
import com.icss.backend.modules.schedule.service.*;
import com.icss.backend.modules.system.dto.ScheduleRules;
import com.icss.backend.modules.report.entity.Semester;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AlternativeSlotPartTest {
    @Test void eveningIsFilteredBeforeTheLimitedChecksAndEveryPeriodOfTheBlockMustBeEvening(){
        var lessons=mock(LessonRepository.class);var slots=mock(TimeslotRepository.class);var preferences=mock(TeacherPreferenceRepository.class);
        var rules=mock(ScheduleRuleService.class);var solver=mock(ScheduleSolverService.class);
        var service=new AlternativeSlotService(lessons,slots,preferences,rules,solver);
        var semester=new Semester();semester.setId(1L);var task=new TeachingTask();task.setSemester(semester);
        var values=new ArrayList<Timeslot>();for(int day=1;day<=5;day++)for(int p=1;p<=12;p++){var slot=new Timeslot();slot.setId((long)(day*100+p));slot.setDayOfWeek(day);slot.setPeriodNumber(p);values.add(slot);}
        var target=new Lesson();target.setId(7L);target.setTeachingTask(task);target.setSpanUnits(2);target.setTimeslot(values.get(0));
        when(lessons.findById(7L)).thenReturn(Optional.of(target));when(lessons.findAssignedBySemesterId(1L)).thenReturn(List.of(target));
        when(slots.findAllByOrderByDayOfWeekAscPeriodNumberAsc()).thenReturn(values);
        when(rules.getLessonRules(1L)).thenReturn(new ScheduleRules(new ScheduleRules.PeriodCounts(4,4,4),false,true,1L));
        when(solver.checkSwap(anyLong(),anyLong())).thenReturn(SwapCheckResult.ok());
        var result=service.findAlternatives(7L,null,null,3,true,"晚上");assertEquals(3,result.size());
        assertTrue(result.stream().allMatch(option->option.getStartUnit()>=9 && option.getStartUnit()+option.getSpan()-1<=12));
        verify(solver,never()).checkSwap(eq(7L),longThat(id->id%100<9));
        clearInvocations(solver);when(solver.checkSwap(anyLong(),anyLong())).thenReturn(SwapCheckResult.fail(List.of("blocked")));
        assertTrue(service.findAlternatives(7L,null,null,3,true,"晚上").isEmpty());verify(solver,never()).checkSwap(eq(7L),longThat(id->id%100<9));
    }
}
