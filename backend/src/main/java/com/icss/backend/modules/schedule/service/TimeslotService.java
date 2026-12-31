package com.icss.backend.modules.schedule.service;

public interface TimeslotService {
    record TimeslotVO(Long id, Integer dayOfWeek, Integer periodNumber) { }
    TimeslotVO getTimeslot(Long lessonId, Integer dayOfWeek, Integer periodNumber);
}
