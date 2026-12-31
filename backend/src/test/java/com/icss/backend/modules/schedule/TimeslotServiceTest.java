package com.icss.backend.modules.schedule;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.TeachingTask;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.impl.TimeslotServiceImpl;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class TimeslotServiceTest {
    private final LessonRepository lessons = mock(LessonRepository.class);
    private final TimeslotRepository slots = mock(TimeslotRepository.class);
    private final ScheduleRuleService rules = mock(ScheduleRuleService.class);
    private final TimeslotServiceImpl service = new TimeslotServiceImpl(lessons, slots, rules);

    @Test void getTimeslot_periodEighteen_shouldReturnActualId() {
        prepare(1, new ScheduleRules(new ScheduleRules.PeriodCounts(6,6,6), false, false, 1L));
        Timeslot slot = new Timeslot(); slot.setId(987L); slot.setDayOfWeek(3); slot.setPeriodNumber(18);
        when(slots.findByDayOfWeekAndPeriodNumber(3,18)).thenReturn(Optional.of(slot));
        assertEquals(987L, service.getTimeslot(11L,3,18).id());
    }
    @Test void getTimeslot_disallowedCrossing_shouldRejectBeforeLookup() {
        prepare(2, ScheduleRules.defaults());
        assertThrows(BusinessException.class, () -> service.getTimeslot(11L,3,4));
        verifyNoInteractions(slots);
    }
    @Test void getTimeslot_invalidWeekday_shouldRejectWithoutLookup() {
        assertThrows(BusinessException.class, () -> service.getTimeslot(11L,6,1));
        verifyNoInteractions(lessons, slots, rules);
    }
    private void prepare(int span, ScheduleRules snapshot) {
        Semester semester = new Semester(); semester.setId(1L);
        TeachingTask task = new TeachingTask(); task.setSemester(semester);
        Lesson lesson = new Lesson(); lesson.setTeachingTask(task); lesson.setSpanUnits(span);
        when(lessons.findById(11L)).thenReturn(Optional.of(lesson));
        when(rules.getLessonRules(1L)).thenReturn(snapshot);
    }
}
