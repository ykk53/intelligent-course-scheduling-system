package com.icss.backend.modules.schedule.controller;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.requirements.RequirementContracts.*;
import com.icss.backend.modules.schedule.service.ScheduleRequirementService;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/schedules/requirements")
public class ScheduleRequirementController {
    private final ScheduleRequirementService service;
    private final ObjectMapper mapper;
    public ScheduleRequirementController(ScheduleRequirementService service,ObjectMapper mapper){this.service=service;this.mapper=mapper;}
    @PostMapping("/prepare") @RequireRole({"ADMIN"})
    public ApiResponse<View> prepare(@RequestBody JsonNode body){return ApiResponse.success(service.prepare(read(body,Prepare.class)));}
    @PutMapping("/{id}") @RequireRole({"ADMIN"})
    public ApiResponse<View> revise(@PathVariable String id,@RequestBody JsonNode body){return ApiResponse.success(service.revise(id,read(body,Revise.class)));}
    @GetMapping("/{id}")
    public ApiResponse<View> get(@PathVariable String id){return ApiResponse.success(service.get(id));}
    @GetMapping("/tasks/{taskId}/report")
    public ApiResponse<java.util.Map<String,Object>> report(@PathVariable String taskId){return ApiResponse.success(service.report(taskId));}
    private <T>T read(JsonNode body,Class<T> type){try{return mapper.copy().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).with(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
            .with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).with(DeserializationFeature.FAIL_ON_IGNORED_PROPERTIES).readValue(body);
        }catch(Exception e){throw new BusinessException(4001,"要求参数包含未知字段、无效枚举或错误类型");}}
}
