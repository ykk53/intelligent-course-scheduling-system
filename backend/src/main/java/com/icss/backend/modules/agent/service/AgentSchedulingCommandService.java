package com.icss.backend.modules.agent.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import com.icss.backend.modules.schedule.service.ScheduleSolverService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import java.util.Map;

/** Solver writes use the authenticated human's identity, never the model's service account. */
@Service
public class AgentSchedulingCommandService {
    private final SemesterRepository semesters;
    private final ScheduleSolverService solver;
    public AgentSchedulingCommandService(SemesterRepository semesters, ScheduleSolverService solver) {this.semesters=semesters;this.solver=solver;}
    public AgentChatResponse start(AgentChatRequest request) {
        var actor=AuthContext.get();
        if(actor==null || !actor.getRoles().contains("ADMIN"))throw new BusinessException(4030,"没有启动排课的权限");
        if(!AgentTurnPolicy.explicitStart(request.getPrompt()))throw new BusinessException(4002,"请明确发出开始排课指令");
        String code=AgentActionService.semesterCode(request);
        AgentChatResponse response=new AgentChatResponse();response.setSessionId(request.getSessionId());response.setProvider("local");response.setModel("rules");response.setCreatedAt(java.time.Instant.now().toEpochMilli());
        if(!StringUtils.hasText(code)) {
            response.setAnswer("请说明学期，补充后再明确回复“开始排课”。尚未启动排课。");
            response.setStateUpdate(Map.of("pending_intent","start_auto_scheduling","pending_slots","{}","last_agent_question",response.getAnswer(),
                    "schema_version",2,"task",Map.of("intent","start_schedule","phase","collecting","slots",Map.of(),"missing_slots",java.util.List.of("semester_code"),"original_request",request.getPrompt())));
            return response;
        }
        var semester=semesters.findByCode(code).orElseThrow(()->new BusinessException(4004,"学期不存在，请重新选择"));SemesterAccess.writable(semester);
        String task=solver.startSolve(semester.getId(),actor.getUserId());
        response.setAnswer("排课任务已启动。\n任务ID: "+task+"\n学期: "+code);
        response.setStateUpdate(Map.of("semester_code",code,"task_id",task,"pending_intent","","pending_slots","{}","last_agent_question","",
                "schema_version",2,"task",Map.of("intent","start_schedule","phase","completed","slots",Map.of("semester_code",code,"task_id",task),"missing_slots",java.util.List.of(),"original_request",request.getPrompt())));
        return response;
    }
}
