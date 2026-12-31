package com.icss.backend.modules.agent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.InternalServiceEndpoint;
import com.icss.backend.modules.agent.dto.RuntimeToolResult;
import com.icss.backend.modules.agent.service.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/agent/runtime/tools")
public class AgentRuntimeToolController {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(AgentRuntimeToolController.class);
    private final AgentRuntimeContexts contexts;
    private final AgentReadTools tools;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AgentChangeCandidateService candidates;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AgentSupplementaryReadTools supplementary;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private AgentOptimizationTools optimizations;
    private final com.fasterxml.jackson.databind.ObjectMapper replyMapper=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
    public AgentRuntimeToolController(AgentRuntimeContexts contexts, AgentReadTools tools) {this.contexts=contexts;this.tools=tools;}
    public record ToolRequest(JsonNode arguments) { }

    @InternalServiceEndpoint
    @PostMapping("/{tool}")
    public ApiResponse<RuntimeToolResult> read(@PathVariable String tool, @RequestHeader("X-Agent-Tool-Context") String ref,
                                             @RequestBody ToolRequest request) {
        var context = contexts.require(ref);
        context.attemptedTool();
        if (!contexts.acquireTool()) return ApiResponse.success(RuntimeToolResult.failure("unavailable", "tool_busy"));
        try {
            RuntimeToolResult result = AgentOptimizationTools.TOOLS.contains(tool)
                    ? optimizations==null?RuntimeToolResult.failure("unavailable","optimization_unavailable"):optimizations.execute(context,tool,request.arguments())
                    : AgentSupplementaryReadTools.TOOLS.contains(tool)
                    ? supplementary==null?RuntimeToolResult.failure("unavailable","native_reader_unavailable"):supplementary.execute(context,tool,request.arguments())
                    : "check_change_candidates".equals(tool)
                    ? candidates==null?RuntimeToolResult.failure("unavailable","candidate_checker_unavailable"):candidates.check(context,request.arguments())
                    : tools.execute(context, tool, request.arguments());
            contexts.require(ref); // reset/expiry during a read must invalidate its result too
            return ApiResponse.success(AgentReplyFacts.publish(context,tool,result,replyMapper));
        } catch (BusinessException error) {
            if (error.getCode() == 4091) throw error;
            LOG.warn("Runtime tool rejected: trace={} tool={} code={}",context.traceId,AgentRuntimeContexts.TOOLS.contains(tool)?tool:"unregistered",error.getCode());
            String status=error.getCode()==4030?"forbidden":"unavailable";
            String code=error instanceof RuntimeToolArgumentException invalid?invalid.safeCode():"business_"+error.getCode();
            context.rememberFailure(tool,request.arguments(),status,code);
            var failure=RuntimeToolResult.failure(status,code);
            if(code.equals("complete_course_required") && "find_available_slots".equals(tool)) {
                var original=context.requireRow(request.arguments().path("source_ref").asText(),request.arguments().path("row_ref").asText());
                var retry=java.util.Map.of("semester_code",original.scope().get("semester_code"),"source","saved","course_id",original.courseId(),"class_name","");
                failure=new RuntimeToolResult(status,null,java.util.List.of(),java.util.Map.of(),null,java.util.Map.of("retry_read",retry),java.util.List.of(),java.util.List.of(),false,null,
                        java.util.Map.of("code",code,"hint","先调用read_timetable并使用facts.retry_read的完整课程范围（source_ref留空），取得同课全部合班行后再重试。不要重复原来单班读取，也不要换课或猜时间。"));
            }
            return ApiResponse.success(AgentReplyFacts.publish(context,tool,failure,replyMapper));
        } finally {contexts.releaseTool();}
    }
}
