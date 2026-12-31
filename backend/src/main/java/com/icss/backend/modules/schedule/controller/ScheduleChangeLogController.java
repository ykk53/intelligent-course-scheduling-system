package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.dto.ScheduleChangeLogVO;
import com.icss.backend.modules.schedule.service.ScheduleChangeLogService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/schedules/changes")
public class ScheduleChangeLogController {

    private final ScheduleChangeLogService service;

    public ScheduleChangeLogController(ScheduleChangeLogService service) {
        this.service = service;
    }

    @GetMapping
    public ApiResponse<List<ScheduleChangeLogVO>> list(
            @RequestParam("semester") String semester,
            @RequestParam(value = "limit", defaultValue = "20") int limit
    ) {
        return ApiResponse.success(service.listRecent(semester, limit));
    }

    @PostMapping("/{id}/undo")
    @RequireRole({"ADMIN"})
    public ApiResponse<ScheduleChangeLogService.UndoResult> undo(@PathVariable Long id,@RequestParam(value="sessionId",required=false) String sessionId) {
        return ApiResponse.success(service.undoById(id,sessionId));
    }
}
