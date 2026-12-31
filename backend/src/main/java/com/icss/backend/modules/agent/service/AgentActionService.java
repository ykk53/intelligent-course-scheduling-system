package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.icss.backend.common.exception.BusinessException;
import com.icss.backend.common.security.AuthContext;
import com.icss.backend.common.security.UserSession;
import com.icss.backend.modules.agent.dto.*;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository;
import com.icss.backend.modules.agent.repository.AgentPendingActionRepository.Pending;
import com.icss.backend.modules.report.entity.Semester;
import com.icss.backend.modules.report.repository.SemesterRepository;
import com.icss.backend.modules.report.util.SemesterAccess;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import java.time.*;
import java.util.*;
import java.util.regex.Pattern;

/** Persist previews and execute only the server-owned action, atomically with its result. */
@Service
public class AgentActionService {
    private final AgentPendingActionRepository actions;
    private final SemesterRepository semesters;
    private final LessonChangeAssistantService lessons;
    private final SwapPartnerService swaps;
    private final ObjectMapper mapper;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.icss.backend.modules.agent.config.AgentProperties properties;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.beans.factory.ObjectProvider<com.icss.backend.modules.schedule.optimization.ScheduleOptimizationService> optimizations;
    public AgentActionService(AgentPendingActionRepository actions, SemesterRepository semesters,
                              LessonChangeAssistantService lessons, SwapPartnerService swaps, ObjectMapper mapper) {
        this.actions=actions; this.semesters=semesters; this.lessons=lessons; this.swaps=swaps; this.mapper=mapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentChatResponse previewOnly(AgentChatRequest request) {
        if (request.getPrompt().contains("撤销") || request.getPrompt().contains("撤回") || request.getPrompt().toLowerCase(Locale.ROOT).contains("undo"))
            throw new BusinessException(4002, "工具入口仅提供调课预览，撤销请由用户在当前会话明确发起");
        if (!StringUtils.hasText(request.getSessionId())) request.setSessionId("preview-" + UUID.randomUUID());
        if (request.getSessionId().length() > 200) throw new BusinessException(4002, "会话编号过长");
        AgentChatResponse result = preview(request);
        if (result == null) throw new BusinessException(4002, "无法生成调课预览，请补全班级、课程和目标时间");
        result.setSessionId(request.getSessionId());
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentChatResponse preview(AgentChatRequest request) {
        UserSession actor = actor(false);
        String code = semesterCode(request);
        Semester semester = StringUtils.hasText(code) ? semesters.findByCodeForUpdate(code).orElse(null) : null;
        // The local previews never call an external model while holding the semester lock.
        AgentChatResponse response = swaps.preview(request).orElseGet(() -> lessons.preview(request).orElse(null));
        return registerPreview(request,actor,code,semester,response);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentChatResponse previewAlternative(AgentChatRequest request,Map<String,Object> workflow) {
        String code=semesterCode(request);
        Semester semester=semesters.findByCodeForUpdate(code).orElseThrow(()->invalid());
        if(!code.equals(workflow.get("semesterCode")) || !(workflow.get("expiresAt") instanceof Number expiry) || expiry.longValue()<System.currentTimeMillis()
                || !actions.snapshot(semester.getId()).equals(workflow.get("snapshot_hash")))throw new BusinessException(4002,"备选已过期或课表已变化，请重新预览");
        SemesterAccess.writable(semester);
        var match=Pattern.compile("第([1-5])个").matcher(request.getPrompt());
        if(!match.find())throw new BusinessException(4002,"请说明备选编号");
        AgentChatResponse response=lessons.previewPersistedAlternative(request,workflow,Integer.parseInt(match.group(1)));
        return registerPreview(request,actor(false),code,semester,response);
    }

    private AgentChatResponse registerPreview(AgentChatRequest request,UserSession actor,String code,Semester semester,AgentChatResponse response) {
        if(response!=null && response.getWorkflow()!=null && semester!=null)response.getWorkflow().put("snapshot_hash",actions.snapshot(semester.getId()));
        if (response == null || response.getPendingAction() == null) return response;
        if (semester == null) throw new BusinessException(4002, "预览缺少有效学期，请重新预览");
        SemesterAccess.writable(semester);
        Map<String,Object> action = response.getPendingAction();
        String id = UUID.randomUUID().toString();
        LocalDateTime expires = LocalDateTime.now().plusMinutes(10);
        actions.invalidate(actor.getUserId(), request.getSessionId());
        actions.insert(new Pending(id, actor.getUserId(), request.getSessionId(), semester.getId(), json(action),
                actions.snapshot(semester.getId()), "PENDING", expires, null), String.valueOf(action.get("type")));
        Map<String,Object> reference = new LinkedHashMap<>(action);
        reference.put("actionId", id);
        reference.put("sessionId", request.getSessionId());
        reference.put("semesterCode", code);
        reference.put("expiresAt", expires.toString());
        response.setPendingAction(reference);
        return response;
    }

    /** Only a server-revalidated structured action reaches this method, inside the final conversation transaction. */
    @Transactional
    public void registerStructured(AgentChatRequest request,AgentChatResponse response,AgentChangeCandidateService.Prepared prepared) {
        String code=Objects.toString(prepared.scope().get("semester_code"),"");
        Semester semester=SemesterAccess.writable(semesters.findByCodeForUpdate(code).orElseThrow(this::invalid));
        if(actions.solving(semester.getId()))throw new BusinessException(4002,"该学期正在排课，请等待完成后重新预览");
        Map<String,Object> structured=action(prepared.actionJson());
        if(properties!=null)structured.put("runtimeBuild",properties.getLangchain().getRuntimeBuild());
        response.setAnswer(prepared.summary());response.setPendingAction(structured);
        registerPreview(request,actor(false),code,semester,response);
    }

    @Transactional
    public void lockSemester(String code) {
        if(StringUtils.hasText(code))semesters.findByCodeForUpdate(code).orElseThrow(this::invalid);
    }

    @Transactional
    public Map<String,Object> currentPreview(String session,String code) {
        var pending=actions.latest(actor(false).getUserId(),session).orElse(null);
        if(pending==null)return null;
        var semester=semesters.findById(pending.semester()).orElse(null);
        if(semester==null || !code.equals(semester.getCode()) || !pending.expires().isAfter(LocalDateTime.now()) || !currentRuntime(pending)
                || !pending.snapshot().equals(actions.snapshot(pending.semester()))) {
            return null;
        }
        Map<String,Object> result=new LinkedHashMap<>(action(pending.action()));
        result.put("actionId",pending.id());result.put("sessionId",session);result.put("semesterCode",code);result.put("expiresAt",pending.expires().toString());
        return result;
    }

    public record ActionState(String actionId,String status,AgentChatResponse result,String expiresAt) { }
    @Transactional
    public ActionState inspect(AgentActionRequest request) {
        Pending pending=bound(request,actor(false));
        String status;
        if("APPLIED".equals(pending.status()))status="applied";
        else if("CANCELLED".equals(pending.status()))status="cancelled";
        else if(!"PENDING".equals(pending.status()) || !pending.expires().isAfter(LocalDateTime.now()) || !currentRuntime(pending)
                || !pending.snapshot().equals(actions.snapshot(pending.semester())))status="expired";
        else status="pending";
        return new ActionState(pending.id(),status,status.equals("applied")?response(pending.result()):null,pending.expires().toString());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentChatResponse confirm(AgentActionRequest request) {
        if(optimizations!=null && optimizations.getObject().handles(request.getActionId()))return optimizations.getObject().confirm(request);
        UserSession actor = actor(true);
        Pending p = bound(request, actor);
        if ("APPLIED".equals(p.status())) return response(p.result());
        requirePending(p);
        if(!currentRuntime(p))throw new BusinessException(4002,"预览来自不同运行版本，请重新生成预览");
        SemesterAccess.writable(semesters.findByIdForUpdate(p.semester()).orElseThrow(() -> invalid()));
        if (actions.solving(p.semester())) throw new BusinessException(4002, "该学期正在排课，请等待完成后重新预览");
        if (!p.snapshot().equals(actions.snapshot(p.semester())))
            throw new BusinessException(4002, "课表或规则已变化，请重新预览并确认");
        Map<String,Object> stored=action(p.action());
        AgentChatResponse result = AgentTraceService.span("execution",()->lessons.confirm(stored));
        if("lesson_change".equals(stored.get("type")) && stored.get("payload") instanceof Map<?,?> payload) {
            Map<String,Object> verified=AgentTraceService.span("post_write_verification",()->actions.verifyLessonChange(payload));
            result.setVerification(verified);
            if(verified!=null)result.setAnswer(result.getAnswer()+"\n\n已复核实际课节和课表记录。");
        }
        if("lesson_batch".equals(stored.get("type")) && stored.get("payload") instanceof Map<?,?> payload
                && Boolean.TRUE.equals(payload.get("simultaneous")) && payload.get("moves") instanceof List<?> moves) {
            var verified=new ArrayList<Map<String,Object>>();
            for(Object item:moves) {
                if(!(item instanceof Map<?,?> move))throw new BusinessException(5004,"调课复核参数无效");
                verified.add(actions.verifyLessonChange(move));
            }
            result.setVerification(Map.of("status","verified","moves",verified));
            result.setAnswer(result.getAnswer()+"\n\n已逐项复核实际课节和课表记录。");
        }
        result.setTraceId(AgentTraceService.id());
        result.setSessionId(p.session());
        actions.finish(p.id(), "APPLIED", json(result));
        return result;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AgentChatResponse cancel(AgentActionRequest request) {
        if(optimizations!=null && optimizations.getObject().handles(request.getActionId()))return optimizations.getObject().cancelAction(request);
        Pending p = bound(request, actor(false));
        if ("APPLIED".equals(p.status())) throw new BusinessException(4002, "该操作已经执行，请使用撤销功能");
        AgentChatResponse result = new AgentChatResponse();
        result.setProvider("local");result.setModel("rules");result.setCreatedAt(Instant.now().toEpochMilli());
        result.setAnswer("已取消此次调课，没有修改课表。"); result.setSessionId(p.session());
        actions.finish(p.id(), "CANCELLED", json(result));
        lessons.clearSession(p.session());
        return result;
    }

    @Transactional
    public void invalidate(String sessionId) {
        if (StringUtils.hasText(sessionId)) actions.invalidate(actor(false).getUserId(), sessionId);
    }
    @Transactional
    public void invalidateIncludingOptimizations(String sessionId) {
        if (!StringUtils.hasText(sessionId)) return;
        if(optimizations!=null && optimizations.getObject().enabled())optimizations.getObject().invalidateSession(sessionId);
        actions.invalidate(actor(false).getUserId(),sessionId);
    }

    private Pending bound(AgentActionRequest request, UserSession actor) {
        String id = request.getActionId();
        if (!StringUtils.hasText(id) && request.getAction() != null) id = Objects.toString(request.getAction().get("actionId"), "");
        if (!StringUtils.hasText(id) || !StringUtils.hasText(request.getSessionId()) || !StringUtils.hasText(request.getSemesterCode()))
            throw new BusinessException(4002, "请使用当前会话的新预览确认操作");
        Pending found = actions.find(id, false).orElseThrow(() -> invalid());
        if (found.actor() != actor.getUserId() || !found.session().equals(request.getSessionId())) throw invalid();
        Semester semester = semesters.findByIdForUpdate(found.semester()).orElseThrow(() -> invalid());
        if (!request.getSemesterCode().equals(semester.getCode())) throw invalid();
        Pending locked = actions.find(id, true).orElseThrow(() -> invalid());
        if (locked.actor() != actor.getUserId() || !locked.session().equals(request.getSessionId())) throw invalid();
        return locked;
    }

    private void requirePending(Pending p) {
        if (!"PENDING".equals(p.status())) throw new BusinessException(4002, "该预览已取消或被后续请求替代，请重新预览");
        if (!p.expires().isAfter(LocalDateTime.now())) throw new BusinessException(4002, "预览已过期，请重新预览");
    }

    private boolean currentRuntime(Pending pending) {
        if(properties==null)return true;
        var value=action(pending.action());
        Object build=value.get("runtimeBuild");
        if(Set.of("schedule_optimization","schedule_optimization_undo").contains(Objects.toString(value.get("type"),"")))
            return optimizations!=null && optimizations.getObject().enabled() && (properties.getLangchain().getRuntimeBuild()+"/optimization-v1").equals(build);
        return "v3".equals(properties.getLangchain().getRuntimeProtocol())
                ? properties.getLangchain().getRuntimeBuild().equals(build) : build==null;
    }

    private UserSession actor(boolean admin) {
        UserSession user = AuthContext.get();
        if (user == null || user.getUserId() == null) throw new BusinessException(4010, "请先登录");
        if (admin && !user.getRoles().contains("ADMIN")) throw new BusinessException(4030, "没有执行调课的权限");
        return user;
    }

    private BusinessException invalid() { return new BusinessException(4002, "预览不存在或不属于当前用户、会话和学期，请重新预览"); }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new BusinessException(5000, "操作状态保存失败"); }
    }
    private Map<String,Object> action(String value) {
        try { return mapper.readValue(value, new TypeReference<Map<String,Object>>() { }); }
        catch (Exception e) { throw new BusinessException(5000, "操作状态读取失败"); }
    }
    private AgentChatResponse response(String value) {
        try { return mapper.readValue(value, AgentChatResponse.class); }
        catch (Exception e) { throw new BusinessException(5000, "操作结果读取失败"); }
    }
    public static String semesterCode(AgentChatRequest request) {
        var matcher = Pattern.compile("20\\d{2}-20\\d{2}-[12]").matcher(request.getPrompt());
        if (matcher.find()) return matcher.group();
        if (request.getInputs() != null) for (String key : List.of("semesterCode", "semester_code")) {
            Object value = request.getInputs().get(key);
            if (value instanceof String code && !code.isBlank()) return code.trim();
        }
        return "";
    }
}
