package com.icss.backend.modules.schedule.controller;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.RequireRole;
import com.icss.backend.modules.schedule.optimization.*;
import jakarta.validation.Validator;
import org.springframework.web.bind.annotation.*;
import static com.icss.backend.modules.schedule.optimization.OptimizationContracts.*;

@RestController
@RequestMapping("/api/schedule/optimizations")
public class ScheduleOptimizationController {
    private final ScheduleOptimizationService service;
    private final ObjectMapper mapper;
    private final Validator validator;
    public ScheduleOptimizationController(ScheduleOptimizationService service,ObjectMapper mapper,Validator validator){this.service=service;this.mapper=mapper;this.validator=validator;}
    @GetMapping("/capabilities") public ApiResponse<java.util.Map<String,Object>> capabilities(){return ApiResponse.success(java.util.Map.of("enabled",service.enabled(),"version",VERSION,"maxCandidates",3,"defaultMaxMoves",12,"hardMaxMoves",24,"maxRequestedTasks",20,"maxBudgetMillis",60000));}
    @GetMapping("/current") public ApiResponse<View> current(@RequestParam String sessionId){return ApiResponse.success(service.current(sessionId));}
    @PostMapping("/prepare") @RequireRole({"ADMIN"}) public ApiResponse<View> prepare(@RequestBody JsonNode body){return ApiResponse.success(service.prepare(read(body,Prepare.class)));}
    @GetMapping("/{id}") public ApiResponse<View> get(@PathVariable String id,@RequestParam String sessionId){return ApiResponse.success(service.get(id,sessionId));}
    @PostMapping("/{id}/revise") @RequireRole({"ADMIN"}) public ApiResponse<View> revise(@PathVariable String id,@RequestBody JsonNode body){return ApiResponse.success(service.revise(id,read(body,Revision.class)));}
    @PostMapping("/{id}/select") @RequireRole({"ADMIN"}) public ApiResponse<java.util.Map<String,Object>> select(@PathVariable String id,@RequestBody JsonNode body){return ApiResponse.success(service.select(id,read(body,Select.class)));}
    @PostMapping("/{id}/cancel") public ApiResponse<View> cancel(@PathVariable String id,@RequestBody JsonNode body){return ApiResponse.success(service.cancel(id,read(body,Cancel.class)));}
    @PostMapping("/{id}/undo") @RequireRole({"ADMIN"}) public ApiResponse<View> undo(@PathVariable String id,@RequestBody JsonNode body){return ApiResponse.success(service.undo(id,read(body,Undo.class)));}
    @GetMapping("/tasks/{taskId}/report") public ApiResponse<java.util.Map<String,Object>> report(@PathVariable String taskId){return ApiResponse.success(service.report(taskId));}
    private <T>T read(JsonNode node,Class<T> type){try{T value=mapper.copy().disable(MapperFeature.ALLOW_COERCION_OF_SCALARS).readerFor(type).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).with(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).with(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS).readValue(node);if(!validator.validate(value).isEmpty())throw new IllegalArgumentException();return value;}catch(Exception e){throw new BusinessException(4001,"优化参数包含未知字段、错误类型或超出范围");}}
}
