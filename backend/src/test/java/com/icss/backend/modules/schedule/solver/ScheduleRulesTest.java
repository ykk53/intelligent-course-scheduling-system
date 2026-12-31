package com.icss.backend.modules.schedule.solver;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.util.ScheduleRuleSupport;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ScheduleRulesTest {
    @Test void legalStart_crossingMorningBoundary_shouldDependOnSwitch() {
        assertFalse(ScheduleRules.defaults().isLegalStart(4, 2));
        assertTrue(new ScheduleRules(new ScheduleRules.PeriodCounts(4, 4, 4), false, true, 1L).isLegalStart(4, 2));
    }
    @Test void legalStart_eighteenthPeriod_shouldAllowSingleAndRejectOverflow() {
        ScheduleRules rules = new ScheduleRules(new ScheduleRules.PeriodCounts(6, 6, 6), false, true, 1L);
        assertTrue(rules.isLegalStart(18, 1)); assertFalse(rules.isLegalStart(18, 2));
        assertFalse(rules.isLegalStart(0, 1)); assertFalse(rules.isLegalStart(1, 0));
    }
    @Test void legalStart_bothSegmentBoundaries_shouldRejectWhenDisabled() {
        assertFalse(ScheduleRules.defaults().isLegalStart(8, 2));
        assertTrue(ScheduleRules.defaults().isLegalStart(9, 4));
    }
    @Test void attach_noLegalRange_shouldRejectRatherThanUseAllSlots() {
        Lesson lesson = new Lesson(); lesson.setSpanUnits(4);
        var rules = new ScheduleRules(new ScheduleRules.PeriodCounts(1, 1, 1), false, false, 0L);
        assertThrows(BusinessException.class, () -> ScheduleRuleSupport.attach(List.of(lesson), slots(18), rules));
    }
    @Test void attach_totalPeriods_shouldFilterSlotsAndUseSameSnapshot() {
        Lesson lesson = new Lesson(); lesson.setSpanUnits(2);
        var rules = new ScheduleRules(new ScheduleRules.PeriodCounts(2, 2, 2), true, false, 8L);
        assertEquals(6, ScheduleRuleSupport.attach(List.of(lesson), slots(18), rules).size());
        assertEquals(List.of(1, 3, 5), lesson.getTimeslotRange().stream().map(Timeslot::getPeriodNumber).toList());
        assertSame(rules, lesson.getScheduleRules());
    }
    @Test void moveFilter_dynamicRules_shouldRejectCrossingAndAcceptPeriodEighteen() {
        Lesson lesson = new Lesson(); lesson.setSpanUnits(2); lesson.setScheduleRules(ScheduleRules.defaults());
        assertFalse(new LessonTimeslotOverflowMoveFilter().isLegalStart(lesson, slots(4).get(3)));
        lesson.setScheduleRules(new ScheduleRules(new ScheduleRules.PeriodCounts(6, 6, 6), true, true, 2L));
        lesson.setSpanUnits(1);
        assertTrue(new LessonTimeslotOverflowMoveFilter().isLegalStart(lesson, slots(18).get(17)));
    }
    private List<Timeslot> slots(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(index -> { Timeslot slot = new Timeslot(); slot.setId((long) index); slot.setDayOfWeek(1); slot.setPeriodNumber(index); return slot; }).toList();
    }
}
