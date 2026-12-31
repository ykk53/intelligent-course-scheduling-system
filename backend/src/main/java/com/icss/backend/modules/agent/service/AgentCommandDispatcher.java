package com.icss.backend.modules.agent.service;

import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.modules.agent.dto.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Accept only known preview proposals. Confirmation still uses the round-one action store. */
@Service
public class AgentCommandDispatcher {
    private static final Set<String> PREVIEWS=Set.of("move_lesson","batch_move","swap_lessons","alternative_choice");
    private final AgentActionService actions;
    private final LessonChangeAssistantService lessons;
    private final AgentConversationMemoryService memory;
    public AgentCommandDispatcher(AgentActionService actions,LessonChangeAssistantService lessons,AgentConversationMemoryService memory) { this.actions=actions;this.lessons=lessons;this.memory=memory; }

    public AgentChatResponse dispatch(AgentChatRequest original,AgentChatResponse interpreted) {
        AgentBackendCommand command=interpreted.getBackendCommand();
        if(command==null) { interpreted.setPendingAction(null);return interpreted; }
        if(command.kind()==null) throw new BusinessException(4002,"解析结果缺少命令类型");
        String code=AgentActionService.semesterCode(original);
        if(command.semesterCode()==null || !command.semesterCode().equals(code))
            throw new BusinessException(4002,"解析结果与当前学期不一致，请重新描述");
        if(command.previewRequest()==null || command.previewRequest().isBlank() || command.previewRequest().length()>4000)
            throw new BusinessException(4002,"预览命令不完整，请重新描述");
        AgentChatRequest request=new AgentChatRequest();request.setSessionId(original.getSessionId());
        request.setInputs(Map.of("semesterCode",code));request.setPrompt(command.previewRequest());
        AgentChatResponse response;
        if("alternative_choice".equals(command.kind())) {
            Map<String,Object> state=memory.state(original.getSessionId());
            if(!(state.get("task") instanceof Map<?,?> task) || !(task.get("workflow") instanceof Map<?,?> raw))throw new BusinessException(4002,"没有当前备选，请重新描述调课需求");
            Map<String,Object> workflow=new LinkedHashMap<>();raw.forEach((key,value)->workflow.put(String.valueOf(key),value));
            response=actions.previewAlternative(request,workflow);
        }
        else if(PREVIEWS.contains(command.kind())) response=actions.previewOnly(request);
        else if("change_history".equals(command.kind())) {
            request.setPrompt("查看调课历史");response=lessons.preview(request).orElseThrow(()->new BusinessException(4002,"无法查询调课历史"));
        } else if("undo".equals(command.kind())) {
            // A model proposal cannot authorize undo; only an explicit original human request can.
            if(!AgentTurnPolicy.explicitUndo(original.getPrompt())) throw new BusinessException(4002,"撤销需要你明确回复“撤销上一次调课”");
            var actor=com.icss.backend.common.security.AuthContext.get();
            if(actor==null || !actor.getRoles().contains("ADMIN")) throw new BusinessException(4030,"没有撤销调课的权限");
            request.setPrompt(original.getPrompt());response=lessons.preview(request).orElseThrow(()->new BusinessException(4002,"没有可撤销操作"));
        } else throw new BusinessException(4002,"不支持的后端命令");
        response.setSessionId(original.getSessionId());response.setRouting(interpreted.getRouting());
        response.setRuntimeTrace(interpreted.getRuntimeTrace());
        projectTask(interpreted,response);
        return response;
    }

    private void projectTask(AgentChatResponse interpreted,AgentChatResponse response) {
        Map<String,Object> state=new LinkedHashMap<>(interpreted.getStateUpdate()==null?Map.of():interpreted.getStateUpdate());
        Object raw=state.get("task");
        if(raw instanceof Map<?,?> old) {
            Map<String,Object> task=new LinkedHashMap<>();old.forEach((key,value)->task.put(String.valueOf(key),value));
            boolean pending=response.getPendingAction()!=null;
            boolean collecting="clarify".equals(response.getNextAction());
            task.put("phase",pending?"awaiting_confirmation":collecting?"collecting":"completed");
            task.put("missing_slots",collecting && response.getMissingSlots()!=null?response.getMissingSlots():List.of());
            if(pending) task.put("pending_action_id",response.getPendingAction().get("actionId"));
            if(response.getWorkflow()!=null)task.put("workflow",response.getWorkflow());
            else if(pending)task.put("workflow",Map.of("kind","lesson_move","stage","awaiting_confirmation","actionId",response.getPendingAction().get("actionId")));
            if(pending && "lesson_change".equals(response.getPendingAction().get("type"))
                    && response.getPendingAction().get("payload") instanceof Map<?,?> payload) {
                Map<String,Object> slots=new LinkedHashMap<>();
                if(task.get("slots") instanceof Map<?,?> previous) previous.forEach((key,value)->slots.put(String.valueOf(key),value));
                Map<String,String> fields=Map.of("classNames","class_name","courseName","course_name",
                        "sourceDay","source_day","sourcePeriod","source_period","targetDay","day","targetPeriod","period");
                fields.forEach((from,to)->{if(payload.get(from)!=null)slots.put(to,payload.get(from));});
                task.put("slots",slots);
                task.put("intent","move_lesson");
            }
            state.put("task",task);
            state.put("pending_intent",collecting?task.get("intent"):"");
            state.put("pending_slots",collecting?task.get("slots"):"{}");
            Map<String,Object> routing=new LinkedHashMap<>(interpreted.getRouting()==null?Map.of():interpreted.getRouting());
            routing.put("phase",task.get("phase"));response.setRouting(routing);
        }
        response.setStateUpdate(state);
    }
}
