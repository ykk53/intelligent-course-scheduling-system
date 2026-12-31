package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.modules.schedule.service.TimeslotService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class TimeslotController {
    private final TimeslotService service;
    public TimeslotController(TimeslotService service) { this.service = service; }
    @GetMapping("/api/schedule/timeslot")
    public ApiResponse<TimeslotService.TimeslotVO> getTimeslot(@RequestParam Long lessonId,
            @RequestParam Integer dayOfWeek, @RequestParam Integer periodNumber) {
        return ApiResponse.success(service.getTimeslot(lessonId, dayOfWeek, periodNumber));
    }
}
