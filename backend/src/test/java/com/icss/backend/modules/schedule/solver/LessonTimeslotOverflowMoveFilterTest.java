package com.icss.backend.modules.schedule.solver;

import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LessonTimeslotOverflowMoveFilterTest {

    private final LessonTimeslotOverflowMoveFilter filter = new LessonTimeslotOverflowMoveFilter();

    @Test
    void rejectsTwoPeriodLessonStartingAtLastPeriod() {
        Lesson lesson = new Lesson();
        lesson.setSpanUnits(2);

        Timeslot timeslot = new Timeslot();
        timeslot.setPeriodNumber(12);

        assertFalse(filter.isLegalStart(lesson, timeslot));
    }

    @Test
    void acceptsTwoPeriodLessonStartingBeforeLastPeriod() {
        Lesson lesson = new Lesson();
        lesson.setSpanUnits(2);

        Timeslot timeslot = new Timeslot();
        timeslot.setPeriodNumber(11);

        assertTrue(filter.isLegalStart(lesson, timeslot));
    }
}
