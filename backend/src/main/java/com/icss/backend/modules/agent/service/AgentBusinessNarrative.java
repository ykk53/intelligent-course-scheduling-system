package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;
import java.util.regex.Pattern;

/** LLM wording with server-compiled factual clauses. References are checked again at final commit.
 * This checks bindings/explicit claims, not unrestricted natural-language semantic truth. */
public final class AgentBusinessNarrative {
    private static final Pattern SLOT=Pattern.compile("\\{\\{(fact:[a-f0-9-]{36})}}");
    private static final Pattern UNBOUND=Pattern.compile("[0-9０-９]|周[一二三四五六日天]|星期[一二三四五六日天]|第[一二三四五六七八九十百]+[节课天号]|(?:已(?:经)?(?:移到|移动|调整|调好|执行|排好|完成|生效|成功))|(?:调|排|改)好了|操作成功|完成调课|已(?:经)?确认.{0,6}(?:执行|调课|调整|预览)|(?:调整|预览|调课).{0,4}已(?:经)?确认|调课.{0,6}生效|时间.{0,4}兼容|(?:可(?:以)?|能).{0,3}放心.{0,3}(?:选|调)|(?:保证|一定|肯定|全部|唯一|只有)|(?:没有|无|不会).{0,6}(?:冲突|课程|可用|课时)|(?:都|均).{0,4}(?:可用|无课|空闲)");
    private AgentBusinessNarrative(){}
    public static boolean present(JsonNode result){return result.path("reply").isObject() && !result.path("reply").path("text").asText().isBlank();}
    public static Set<String> validate(AgentRuntimeContexts.Context context,JsonNode result) {
        if(!present(result))return Set.of();var reply=result.path("reply");
        reply.fieldNames().forEachRemaining(k->{if(!Set.of("text","fact_refs","next_step").contains(k))throw invalid();});
        String text=reply.path("text").asText();if(text.length()>1200 || text.isBlank() || !reply.path("fact_refs").isArray() || reply.path("fact_refs").size()>8)throw invalid();
        Set<String> declared=new LinkedHashSet<>();for(var ref:reply.path("fact_refs")){if(!ref.isTextual() || !declared.add(ref.asText()))throw invalid();context.requireReplyFact(ref.asText());}
        Set<String> embedded=new LinkedHashSet<>();var matcher=SLOT.matcher(text);while(matcher.find())embedded.add(matcher.group(1));
        if(!embedded.equals(declared))throw invalid();String prose=SLOT.matcher(text).replaceAll("");
        if(context.hasToolAttempts() && declared.isEmpty() && !result.path("status").asText().equals("failed"))throw invalid();
        String supported=String.join("\n",declared.stream().map(ref->context.requireReplyFact(ref).text()).toList());
        var names=new TreeSet<String>(Comparator.comparingInt(String::length).reversed().thenComparing(Comparator.naturalOrder()));
        for(var observation:context.observations())for(var row:observation.result().path("facts").path("placements"))
            for(String field:List.of("course_name","class_name","teacher_name")){String name=row.path(field).asText();if(name.length()>=2)names.add(name);}
        for(String name:names)if(prose.contains(name)){if(!supported.contains(name))throw invalid();prose=prose.replace(name,"");}
        if(prose.contains("{{") || prose.contains("}}") || prose.contains("fact:") || UNBOUND.matcher(prose).find())throw invalid();
        if(!declared.isEmpty() && !result.path("evidence_refs").isArray())throw invalid();
        var cited=new HashSet<String>();for(var ref:result.path("evidence_refs"))cited.add(ref.asText());
        for(String ref:declared)if(!cited.containsAll(context.requireReplyFact(ref).evidenceRefs()))throw invalid();
        for(String ref:declared){var fact=context.requireReplyFact(ref);if(fact.kind().equals("comparison_metric") && declared.stream().map(context::requireReplyFact).noneMatch(scope->scope.kind().equals("comparison_scope") && scope.evidenceRefs().equals(fact.evidenceRefs())))throw invalid();}
        String next=reply.path("next_step").asText("none");
        if(!Set.of("none","confirm_identity","choose_task","choose_optimization_tasks","search_slots","choose_slot","provide_target","review_preview").contains(next))throw invalid();
        boolean metadataOnly=!declared.isEmpty() && declared.stream().allMatch(ref->context.requireReplyFact(ref).kind().equals("context"));
        if(!context.identityGuards().isEmpty() && !metadataOnly && (!next.equals("confirm_identity") || declared.stream().noneMatch(ref->context.requireReplyFact(ref).kind().equals("identity_question"))))throw invalid();
        if(next.equals("confirm_identity") && context.identityGuards().isEmpty())throw invalid();
        if(next.equals("choose_task") && declared.stream().noneMatch(ref->context.requireReplyFact(ref).kind().equals("task_choice")))throw invalid();
        if(next.equals("choose_optimization_tasks") && declared.stream().noneMatch(ref->context.requireReplyFact(ref).kind().equals("optimization_task_choice")))throw invalid();
        if(next.equals("choose_slot") && declared.stream().noneMatch(ref->context.requireReplyFact(ref).kind().equals("available_slot")))throw invalid();
        if(Set.of("search_slots","provide_target").contains(next) && declared.stream().noneMatch(ref->context.requireReplyFact(ref).kind().equals("course_block")))throw invalid();
        return Set.copyOf(declared);
    }
    public static String render(AgentRuntimeContexts.Context context,JsonNode result,Map<String,Object> pending) {
        var refs=validate(context,result);
        if((result.path("reply").path("next_step").asText().equals("review_preview") || refs.stream().anyMatch(ref->context.requireReplyFact(ref).kind().equals("preview"))) && (pending==null || !(pending.get("actionId") instanceof String)))throw invalid();
        for(String ref:refs)if(context.requireReplyFact(ref).kind().equals("preview") && !context.requireReplyFact(ref).text().contains(Objects.toString(pending.get("summary"),"")))throw invalid();
        String text=result.path("reply").path("text").asText();var matcher=SLOT.matcher(text);var output=new StringBuffer();
        while(matcher.find())matcher.appendReplacement(output,java.util.regex.Matcher.quoteReplacement(context.requireReplyFact(matcher.group(1)).text()));matcher.appendTail(output);
        if(pending!=null && pending.get("actionId") instanceof String)output.append("\n\n调整预览已准备，请核对后点击确认；目前尚未执行。");
        else if(!context.identityGuards().isEmpty())output.append("\n\n也可以说“取消查询”或新建会话。");
        return output.toString();
    }
    public static Map<String,Object> continuation(JsonNode result) {
        if(!present(result))return Map.of();return Map.of("next_step",result.path("reply").path("next_step").asText("none"));
    }
    private static BusinessException invalid(){return new BusinessException(4402,"回复中的事实引用或下一步未通过校验，本次未执行操作");}
}
