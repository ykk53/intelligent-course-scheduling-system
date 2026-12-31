package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.*;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;

/** Composes natural conversation separately from server-owned business facts and actions. */
public final class AgentResponseComposer {
    private final ObjectMapper mapper;
    public AgentResponseComposer(ObjectMapper mapper){this.mapper=mapper;}
    public static boolean conversational(JsonNode result){return result.path("response_kind").asText("business").equals("conversation");}
    public static void validate(AgentRuntimeContexts.Context context,JsonNode result,String status,String previewIntent) {
        String kind=result.path("response_kind").asText("business");var text=result.path("dialogue");
        if(!Set.of("conversation","business").contains(kind) || !text.isMissingNode() && (!text.isTextual() || text.asText().length()>600))throw invalid();
        if(!conversational(result))return;
        boolean structured=!result.path("fact_sections").isEmpty() || !result.path("fact_row_refs").isEmpty()
                || !result.path("advice").isEmpty() || !result.path("action_proposal").isNull()
                || !result.path("state_patch").path("focus_refs").isEmpty() || AgentBusinessNarrative.present(result);
        if(!status.equals("answer") || text.asText().isBlank() || !previewIntent.equals("keep") || structured
                || AgentConversationContext.dialogueRestatesTimetable(text.asText()) || context.hasToolAttempts() || !context.observations().isEmpty()
                || context.evidence(context.evidenceRefs()).stream().anyMatch(e->!"runtime_context".equals(e.get("kind"))))throw invalid();
    }
    public String compose(AgentRuntimeContexts.Context context,Map<String,Object> trusted,JsonNode result,String status,Map<String,Object> pending,Set<String> rows) {
        if(!conversational(result)) {
            if(AgentBusinessNarrative.present(result))return AgentBusinessNarrative.render(context,result,pending);
            if("grounded_narrative_v1".equals(trusted.get("response_policy"))) {
                if(!context.identityGuards().isEmpty()){AgentReplyFacts.guards(context);return context.replyFacts().stream().filter(f->f.kind().equals("identity_question")).map(AgentRuntimeContexts.Context.ReplyFact::text).findFirst().orElse("请补充要确认的完整名称。")+"\n\n也可以说“取消查询”或新建会话。";}
                return "这次尚未形成完整回复，未执行课表修改。已取得的记录可展开查看。";
            }
            return new AgentNativeFactRenderer(mapper).render(context,trusted,result.path("advice"),status,pending,result.path("fact_sections"),rows);
        }
        String text=result.path("dialogue").asText().trim();
        if(!context.identityGuards().isEmpty())text+="\n\n之前查询的对象仍待确认；可回复完整姓名，也可说“取消查询”或点击“新建会话”退出。";
        if(pending!=null && pending.get("actionId") instanceof String)text+="\n\n当前调整预览仍待你确认，尚未执行。";
        return text;
    }
    /** Pure projection of the same frozen native records; detail remains available separately. */
    public String summary(AgentRuntimeContexts.Context context,JsonNode result,String status,Map<String,Object> pending) {
        if(AgentBusinessNarrative.present(result) || conversational(result) || !status.equals("answer") || pending!=null || !context.identityGuards().isEmpty())return null;
        for(var section:result.path("fact_sections"))if(section.asText().equals("change_target"))return null;
        var observations=context.observations();
        if(observations.stream().anyMatch(o->!Set.of("read_timetable","analyze_timetable","resolve_entities","list_timetable_sources").contains(o.tool())))return null;
        var sources=observations.stream().filter(o->Set.of("read_timetable","analyze_timetable").contains(o.tool()) && context.hasSource(o.result().path("source_ref").asText())).toList();
        if(sources.isEmpty() || sources.stream().map(o->o.result().path("source_ref").asText()).distinct().count()!=1)return null;
        var selected=sources.stream().filter(o->o.tool().equals("read_timetable")).findFirst().orElse(sources.get(0)).result();
        if(!Set.of("ok","empty").contains(selected.path("status").asText()))return null;
        var facts=selected.path("facts");var scope=selected.path("scope");var analysis=facts.path("analysis");
        var wanted=new HashSet<String>();for(var ref:result.path("fact_row_refs"))wanted.add(ref.asText());
        List<JsonNode> rows=new ArrayList<>();for(var row:facts.path("placements"))if(wanted.isEmpty() || wanted.contains(row.path("row_ref").asText()))rows.add(row);
        if(rows.isEmpty() && wanted.isEmpty())for(var row:facts.path("course_overview"))rows.add(row);
        boolean partialFocus=!wanted.isEmpty() && rows.size()!=facts.path("total_matching").asInt(-1);
        var lines=new ArrayList<String>();long total=facts.path("total_matching").asLong(-1);
        if(total==0)lines.add("这个范围没有匹配的课表记录。");
        else if(partialFocus)lines.add("已找到所选课程的"+rows.size()+"条明细：");
        else if(total>=0) {
            long periods=0;boolean known=analysis.path("dailyLoads").isArray() && analysis.path("itemCount").asLong(-1)==total;
            for(var day:analysis.path("dailyLoads")){if(!day.path("classPeriodCount").isIntegralNumber())known=false;periods+=day.path("classPeriodCount").asLong();}
            lines.add("共"+total+"个班级课块"+(known?"，合计"+periods+"课时":"")+"。");
            if(scope.path("day").asInt(0)>0 && known)for(var day:analysis.path("dailyLoads"))for(var part:day.path("partLoads"))lines.add(part.path("partName").asText()+"："+part.path("classPeriodCount").asInt()+"课时。");
        }
        for(var row:rows.stream().limit(6).toList())lines.add("- "+plain(row.path("course_name").asText())+(row.path("task_type").asText("unknown").equals("unknown")?"":"（"+plain(row.path("task_type_label").asText())+"）")+" · "+plain(row.path("class_name").asText())+" · "+plain(row.path("time_label").asText())+"（"+row.path("period_count").asText()+"节）");
        if(rows.size()>6 || selected.path("truncated").asBoolean() || facts.path("overview_truncated").asBoolean())lines.add("更多课程明细可展开下方详情；这里的明细不是全部记录。");
        lines.add("范围："+AgentNativeFactRenderer.scope(scope)+"。");
        return String.join("\n\n",lines);
    }
    private static String plain(String value){return value.replace("\\","\\\\").replace("*","\\*").replace("_","\\_").replace("[","\\[").replace("]","\\]").replace("<","\\<").replace(">","\\>").replace("\n"," ").replace("\r"," ");}
    public static List<Map<String,Object>> publicEvidence(AgentRuntimeContexts.Context context,JsonNode result) {
        if(conversational(result))return List.of();
        boolean askedContext=false;for(var section:result.path("fact_sections"))if(section.asText().equals("context"))askedContext=true;
        boolean includeContext=askedContext;
        if(AgentBusinessNarrative.present(result))for(var ref:result.path("reply").path("fact_refs"))if(Set.of("context","preview").contains(context.requireReplyFact(ref.asText()).kind()))includeContext=true;
        final boolean showContext=includeContext;
        return context.evidence(context.evidenceRefs()).stream().filter(e->showContext || !"runtime_context".equals(e.get("kind"))).toList();
    }
    private static BusinessException invalid(){return new BusinessException(4402,"助手回复的对话与业务事实边界未通过校验，本次未执行操作");}
}
