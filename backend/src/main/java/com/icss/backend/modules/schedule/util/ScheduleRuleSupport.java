package com.icss.backend.modules.schedule.util;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.system.dto.ScheduleRules;
import java.util.List;

public final class ScheduleRuleSupport {
    private ScheduleRuleSupport() { }

    public static List<Timeslot> attach(List<Lesson> lessons, List<Timeslot> slots, ScheduleRules rules) {
        List<Timeslot> active = slots.stream()
                .filter(slot -> slot.getDayOfWeek() != null && slot.getDayOfWeek() >= 1 && slot.getDayOfWeek() <= 5
                        && slot.getPeriodNumber() != null && slot.getPeriodNumber() >= 1
                        && slot.getPeriodNumber() <= rules.totalPeriods()).toList();
        for (Lesson lesson : lessons) {
            lesson.setScheduleRules(rules);
            int span = lesson.getSpanUnits() == null ? 1 : lesson.getSpanUnits();
            List<Timeslot> legal = active.stream()
                    .filter(slot -> TheoryLabLessonSupport.legalStart(lesson, slot, active, rules)).toList();
            if (legal.isEmpty()) throw new BusinessException(4002, "当前节数和跨段规则无法容纳 " + span + " 节连课");
            lesson.setTimeslotRange(legal);
        }
        return active;
    }
}
