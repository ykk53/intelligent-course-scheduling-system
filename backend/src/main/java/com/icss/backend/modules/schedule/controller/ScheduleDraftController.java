package com.icss.backend.modules.schedule.controller;

import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.dto.ScheduleDraftDiffVO;
import com.icss.backend.modules.schedule.dto.ScheduleDraftSaveRequest;
import com.icss.backend.modules.schedule.dto.ScheduleDraftVO;
import com.icss.backend.modules.schedule.dto.ScheduleSaveRequest;
import com.icss.backend.modules.schedule.dto.ScheduleParticipationPreview;
import com.icss.backend.modules.schedule.service.ScheduleDraftService;
import org.springframework.web.bind.annotation.*;
import java.util.List;

@RestController
@RequestMapping("/api/schedules/drafts")
public class ScheduleDraftController {
    private final ScheduleDraftService service;
    public ScheduleDraftController(ScheduleDraftService service) { this.service = service; }
    @GetMapping
    public ApiResponse<List<ScheduleDraftVO>> list(@RequestParam String semester) {
        return ApiResponse.success(service.list(semester));
    }
    @PostMapping("/participation-preview")
    @RequireRole({"ADMIN"})
    public ApiResponse<ScheduleParticipationPreview> previewParticipation(@RequestParam String semester,
            @RequestBody ScheduleSaveRequest request) {
        return ApiResponse.success(service.previewParticipation(semester, request));
    }
    @GetMapping("/diff")
    public ApiResponse<ScheduleDraftDiffVO> diff(@RequestParam String semester,
            @RequestParam int fromSlot, @RequestParam int toSlot) {
        return ApiResponse.success(service.diff(semester, fromSlot, toSlot));
    }
    @GetMapping("/{slot}")
    public ApiResponse<ScheduleDraftVO> detail(@RequestParam String semester, @PathVariable int slot) {
        return ApiResponse.success(service.detail(semester, slot));
    }
    @PutMapping("/{slot}")
    @RequireRole({"ADMIN"})
    public ApiResponse<ScheduleDraftVO> save(@RequestParam String semester, @PathVariable int slot,
            @RequestBody ScheduleDraftSaveRequest request) {
        return ApiResponse.success(service.save(semester, slot, request));
    }
    @DeleteMapping("/{slot}")
    @RequireRole({"ADMIN"})
    public ApiResponse<List<ScheduleDraftVO>> delete(@RequestParam String semester, @PathVariable int slot,
            @RequestParam Long draftId, @RequestParam Long expectedVersion) {
        return ApiResponse.success(service.delete(semester, slot, draftId, expectedVersion));
    }
}
