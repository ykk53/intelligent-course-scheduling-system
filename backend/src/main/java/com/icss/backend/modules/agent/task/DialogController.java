package com.icss.backend.modules.agent.task;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.api.ApiResponse;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.RequireRole;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;

import static com.icss.backend.modules.agent.task.TaskContracts.invalid;

/** The inbox is only a set of user-owned pointers/drafts. Never persist a credential,
 * preview digest, file, permission, or positive confirmation. No read starts work. */
@RestController
@RequestMapping("/api/agent/dialog")
@RequireRole({"ADMIN","USER"})
public class DialogController {
    private final TaskService tasks;
    private final DialogPlanner planner;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public DialogController(TaskService tasks,DialogPlanner planner,JdbcTemplate jdbc,ObjectMapper mapper) {
        this.tasks=tasks;this.planner=planner;this.jdbc=jdbc;this.mapper=mapper;
    }

    @ModelAttribute
    public void privateResponse(HttpServletResponse response){response.setHeader("Cache-Control","private, no-store");}

    @PostMapping("/plan")
    public ApiResponse<DialogPlanner.Decision> plan(@Valid @RequestBody DialogPlanner.Input request) {
        tasks.dialogActor(request.semester());
        if(request.text().matches("^(?:请|帮我|请帮我)?(?:按|沿用|使用)(?:我|我的)?(?:上次|之前|原来|常用|保存)(?:的)?(?:排课|试排)?偏好(?:来|进行)?(?:排课|试排)[。！!]*$")){
            var pref=tasks.preference();
            if(pref==null||pref.trialText().isBlank())
                return ApiResponse.success(new DialogPlanner.Decision("clarify","","还没有保存试排偏好，这次有什么要求？","guard"));
            String requirements=pref.trialText().strip();
            TaskPlanner.safeGoal(requirements);
            if(TaskWorkflow.wantsFlow(requirements)||requirements.matches("(?s).*(导入|删除|新增|发布|修改|执行|跳过|审批|写入).*"))
                return ApiResponse.success(new DialogPlanner.Decision("clarify","","保存的偏好包含其他操作，请单独说明试排要求。","guard"));
            if(!tasks.tools().trial())throw new BusinessException(4030,"当前账号不能试排");
            return ApiResponse.success(new DialogPlanner.Decision("trial","试排，"+requirements,"","preference"));
        }
        return ApiResponse.success(planner.plan(request,tasks.tools()));
    }

    public record Draft(@NotBlank @Size(max=4000) String goal,
                        @NotBlank @Pattern(regexp="chat|report|trial|operation|history|preference") String route,
                        @Size(max=64) String session,@Size(max=80) String messageId,Boolean interrupted,
                        @Size(max=255) String fileName,@Size(max=512) String subject,
                        UUID taskId,UUID opId,Operation.Action action,
                        @Size(max=12) Map<@NotBlank @Size(max=32) String,@NotNull @Size(max=255) String> fields,
                        UUID requestId,@Size(max=1000) String detail,@Size(max=20) String term,
                        @Size(max=1000) String plan) {
        void check() {
            if(fields!=null && !fields.isEmpty() && (action==null || !action.keys.containsAll(fields.keySet())))
                throw invalid("暂存内容包含未知字段");
            if(session!=null && session.startsWith("@"))throw invalid("会话不匹配");
            for(String part:new String[]{goal,detail,plan,subject,fileName})if(part!=null)TaskPlanner.safeGoal(part);
            if(fields!=null)fields.values().forEach(TaskPlanner::safeGoal);
        }
    }
    public record Inbox(@NotBlank @Size(max=20) String semester,@Min(0) long version,
                        @NotNull @Size(max=40) List<@NotNull @Valid Draft> items) {}
    private String key(String semester){return "@dialog-v1:"+semester;}

    @GetMapping("/inbox")
    public ApiResponse<Inbox> get(@RequestParam String semester) {
        long actor=tasks.dialogActor(semester);
        var state=jdbc.query("""
                SELECT state_json,version FROM agent_conversation
                WHERE actor_id=? AND session_id=? AND semester_code=?
                """,(rs,n)->{
            try {
                return new Inbox(semester,rs.getLong(2),List.of(mapper.readValue(rs.getString(1),Draft[].class)));
            }catch(java.io.IOException ex){throw invalid("无法读取上次的对话草稿，请稍后再试");}
        },actor,key(semester),semester);
        return ApiResponse.success(state.isEmpty()?new Inbox(semester,0,List.of()):state.get(0));
    }

    @PutMapping("/inbox")
    @Transactional
    public ApiResponse<Inbox> save(@Valid @RequestBody Inbox request) {
        String term=request.semester();
        long actor=tasks.dialogActor(term);
        request.items().forEach(Draft::check);
        String json;
        try {json=mapper.writeValueAsString(request.items());}
        catch(java.io.IOException ex){throw invalid("无法保存对话草稿");}
        if(json.length()>96000)throw invalid("暂存内容过长，请先处理不再需要的事项");
        if(request.version()==0)jdbc.update("""
            INSERT INTO agent_conversation(actor_id,session_id,semester_code,state_json,messages_json)
            VALUES(?,?,?,'[]','[]') ON DUPLICATE KEY UPDATE version=version
            """,actor,key(term),term);
        if(jdbc.update("""
            UPDATE agent_conversation SET state_json=?,version=version+1,updated_at=NOW(6)
            WHERE actor_id=? AND session_id=? AND semester_code=? AND version=?
            """,json,actor,key(term),term,request.version())!=1)
            throw new BusinessException(4090,"另一窗口已更新未完成事项，请重新读取后再继续");
        return ApiResponse.success(new Inbox(term,request.version()+1,request.items()));
    }
}