package com.icss.backend.modules.schedule.service.impl;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.schedule.entity.Lesson;
import com.icss.backend.modules.schedule.entity.Timeslot;
import com.icss.backend.modules.schedule.repository.LessonRepository;
import com.icss.backend.modules.schedule.repository.TimeslotRepository;
import com.icss.backend.modules.schedule.service.ScheduleRuleService;
import com.icss.backend.modules.schedule.service.TimeslotService;
import com.icss.backend.modules.system.dto.ScheduleRules;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TimeslotServiceImpl implements TimeslotService {
    private final LessonRepository lessons;
    private final TimeslotRepository slots;
    private final ScheduleRuleService rules;
    public TimeslotServiceImpl(LessonRepository lessons, TimeslotRepository slots, ScheduleRuleService rules) {
        this.lessons = lessons;
        this.slots = slots;
        this.rules = rules;
    }
    @Override
    @Transactional(readOnly = true)
    public TimeslotVO getTimeslot(Long lessonId, Integer dayOfWeek, Integer periodNumber) {
        if (dayOfWeek == null || dayOfWeek < 1 || dayOfWeek > 5 || periodNumber == null || lessonId == null) {
            throw new BusinessException(4001, "必须提供课节编号、星期和节次");
        }
        Lesson lesson = lessons.findById(lessonId).orElseThrow(() -> new BusinessException(4004, "课节不存在"));
        ScheduleRules snapshot = rules.getLessonRules(lesson.getTeachingTask().getSemester().getId());
        if (!snapshot.isLegalStart(periodNumber, lesson.getSpanUnits())) {
            throw new BusinessException(4002, "目标时段不符合该课表的节次和跨段规则");
        }
        Timeslot slot = slots.findByDayOfWeekAndPeriodNumber(dayOfWeek, periodNumber)
                .orElseThrow(() -> new BusinessException(4004, "时间槽不存在，请检查 SQL 补丁"));
        return new TimeslotVO(slot.getId(), slot.getDayOfWeek(), slot.getPeriodNumber());
    }
}
