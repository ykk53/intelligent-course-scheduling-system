package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;
import java.util.regex.Pattern;

/** Server-owned descriptions of a user's completed choices; never restores tool references or authority. */
public final class AgentTaskContinuation {
    private AgentTaskContinuation() { }
    private static final List<String> SCOPE=List.of("semester_code","source","draft_slot","class_name","course_name");
    private static final String QUESTION="这门课在该班同时有理论课和实验/实践课。你想调整理论课、实验课，还是两部分一起调整？";
    public static Map<String,Object> scope(Map<String,Object> task) {
        if(!(task.get("semester_code") instanceof String code) || code.isBlank()
                || !(task.get("class_name") instanceof String group) || group.isBlank()
                || !(task.get("course_name") instanceof String course) || course.isBlank())return Map.of();
        var value=new LinkedHashMap<String,Object>();for(String key:SCOPE)value.put(key,task.getOrDefault(key,key.equals("source")?"saved":key.equals("draft_slot")?0:""));
        return Map.copyOf(value);
    }
    public static String taskType(String input) {
        String text=input.trim().replaceAll("[。！!\\s]+$","");
        text=text.replaceFirst("^(?:改成|换成|只调|只移|只选|选|就)","");
        return switch(text){case "理论","理论课","理论部分"->"theory";case "实验","实验课","实践","实践课","实验部分","实验/实践课"->"experimental_practical";case "一起","两部分","两部分一起","一起调整","两部分一起调整","都调","都移"->"both";default->"";};
    }
    public static int optionIndex(String input) {
        var match=Pattern.compile("^(?:选|选择|就选|用)?(?:备选|第)?([1-5一二三四五])(?:个|项|号)?[。！!\\s]*$").matcher(input.trim());
        if(!match.matches())return 0;String n=match.group(1);return "一二三四五".contains(n)?"一二三四五".indexOf(n)+1:Integer.parseInt(n);
    }
    private static String declaredType(String input,String title) {
        String value=input.replace(title,"");if(value.matches("(?s).*(?:不是|不要|别调|别移|不调|不移|不选).*"))return "";
        boolean theory=value.contains("理论课"),lab=value.contains("实验课") || value.contains("实践课");
        return theory && lab?value.contains("一起")?"both":"":theory?"theory":lab?"experimental_practical":"";
    }
    @SuppressWarnings("unchecked")
    public static Map<String,Object> prepare(Map<String,Object> state,List<Map<String,String>> history,String input,boolean scopeChanged) {
        var query=AgentQueryMemory.restore(state.get("query_task"));var output=new LinkedHashMap<String,Object>();output.put("query_task",query);
        if(AgentQueryMemory.explicitCancellation(input))return output;
        if(scopeChanged){if(optionIndex(input)>0)output.put("slot_selection_unavailable",true);return output;}
        if(state.get("task_selection") instanceof Map<?,?> saved && !scope(query).isEmpty() && scope(query).equals(saved.get("scope")))output.put("task_selection",saved);
        String type=taskType(input);int index=optionIndex(input);
        boolean follow=!type.isEmpty() || index>0 || AgentQueryMemory.acknowledgementWithoutChoice(input);
        if(!follow)return output;
        if(index>0)output.put("slot_selection_unavailable",true);
        var reply=state.get("response_context") instanceof Map<?,?> map?map:Map.of();
        if(history.isEmpty() || !"assistant".equals(history.get(history.size()-1).get("role"))
                || !Objects.equals(reply.get("last_reply"),history.get(history.size()-1).get("content")))return output;
        String phase=Objects.toString(reply.get("next_step"),"");
        if(!Set.of("choose_task","choose_slot").contains(phase))return output;
        // Older availability scopes dropped course_name. Recover a unique same-class
        // native read descriptor, not a name invented by the assistant or a model patch.
        if(!query.containsKey("course_name") && state.get("evidence_context") instanceof List<?> descriptions) {
            var names=new LinkedHashSet<String>();for(Object item:descriptions)if(item instanceof Map<?,?> description
                    && Set.of("read_timetable","analyze_timetable").contains(description.get("kind")) && description.get("scope") instanceof Map<?,?> old
                    && Objects.equals(query.get("semester_code"),old.get("semester_code")) && Objects.equals(query.get("class_name"),old.get("class_name"))
                    && Objects.equals(query.getOrDefault("source","saved"),old.get("source")) && Objects.equals(query.getOrDefault("draft_slot",0),old.getOrDefault("draft_slot",null)==null?0:old.get("draft_slot"))
                    && old.get("course_name") instanceof String name && !name.isBlank())names.add(name);
            if(names.size()==1)query.put("course_name",names.iterator().next());
        }
        var bound=scope(query);if(bound.isEmpty())return output;
        String chosen="";
        if(state.get("task_selection") instanceof Map<?,?> saved && bound.equals(saved.get("scope"))
                && Set.of("theory","experimental_practical","both").contains(Objects.toString(saved.get("task_type"),"")))chosen=saved.get("task_type").toString();
        if(!type.isEmpty())chosen=type;
        if(chosen.isEmpty()) {
            // Bounded migration: only an actual short user answer to the native
            // type question, after the actual pending request, with no new task since.
            int start=-1;for(int i=0;i<history.size();i++)if("user".equals(history.get(i).get("role")) && Objects.equals(state.get("pending_request"),history.get(i).get("content")))start=i;
            if(start>=0)for(int i=start+2;i<history.size();i++)if("user".equals(history.get(i).get("role"))) {
                String value=history.get(i).getOrDefault("content","");String candidate=taskType(value);
                if(!candidate.isEmpty() && history.get(i-1).getOrDefault("content","").endsWith(QUESTION))chosen=candidate;
                else if(candidate.isEmpty() && optionIndex(value)==0 && !AgentQueryMemory.acknowledgementWithoutChoice(value))chosen="";
            }
        }
        if(chosen.isEmpty())chosen=declaredType(Objects.toString(state.get("pending_request"),""),Objects.toString(query.get("course_name"),""));
        if(chosen.isEmpty()){if(index>0)output.put("slot_selection_unavailable",true);return output;}
        output.put("task_selection",Map.of("scope",bound,"task_type",chosen));output.put("continuing",true);
        if(index>0 && phase.equals("choose_slot")) {
            List<Map<String,Object>> options=List.of();
            if(reply.get("slot_choices") instanceof List<?> saved)options=saved.stream().filter(Map.class::isInstance).map(item->(Map<String,Object>)item).toList();
            else options=legacyOptions(state,query,chosen,Objects.toString(reply.get("last_reply"),""));
            String selectedType=chosen;
            var matches=options.stream().filter(option->Objects.equals(option.get("index"),index) && bound.equals(option.get("scope")) && selectedType.equals(option.get("task_type"))).toList();
            if(matches.size()==1){output.put("selected_slot",Map.copyOf(matches.get(0)));output.remove("slot_selection_unavailable");}
            else output.put("slot_selection_unavailable",true);
        }
        return output;
    }
    public static List<?> retainedOptions(Object value,Object selection) {
        if(!(value instanceof List<?> options) || options.size()>5 || !(selection instanceof Map<?,?> selected))return List.of();
        return options.stream().filter(item->item instanceof Map<?,?> option && Objects.equals(selected.get("scope"),option.get("scope")) && Objects.equals(selected.get("task_type"),option.get("task_type"))).toList();
    }
    private static List<Map<String,Object>> legacyOptions(Map<String,Object> state,Map<String,Object> query,String type,String answer) {
        if(type.equals("both") || !answer.contains(Objects.toString(query.get("class_name"))) || !answer.contains("《"+query.get("course_name")+"》"))return List.of();
        var ids=new LinkedHashSet<Long>();var versions=new LinkedHashSet<String>();
        if(state.get("evidence_context") instanceof List<?> descriptions)for(Object item:descriptions)if(item instanceof Map<?,?> description
                && description.get("scope") instanceof Map<?,?> old && Objects.equals(old.get("semester_code"),query.get("semester_code"))
                && Objects.equals(old.get("source"),query.getOrDefault("source","saved"))) {
            if(description.get("source_version") instanceof String version)versions.add(version);
            if(old.get("course_id") instanceof Number id)ids.add(id.longValue());
        }
        if(ids.size()!=1 || versions.size()!=1)return List.of();
        var matcher=Pattern.compile("备选([1-5])：周([一二三四五]) 第([0-9]+)-([0-9]+)节（(?:上午|下午|晚上)，连续([0-9]+)节）").matcher(answer);
        var options=new ArrayList<Map<String,Object>>();
        while(matcher.find()) {
            int start=Integer.parseInt(matcher.group(3)),end=Integer.parseInt(matcher.group(4)),span=Integer.parseInt(matcher.group(5));
            if(start<1 || span<1 || end-start+1!=span || Integer.parseInt(matcher.group(1))!=options.size()+1)return List.of();
            var choice=new LinkedHashMap<String,Object>();choice.put("scope",scope(query));choice.put("index",options.size()+1);choice.put("course_id",ids.iterator().next());choice.put("task_type",type);
            choice.put("source_version",versions.iterator().next());choice.put("target_day","一二三四五".indexOf(matcher.group(2))+1);choice.put("target_start",start);choice.put("period_count",span);options.add(Map.copyOf(choice));
        }
        Object response=state.get("response_context");if(!(response instanceof Map<?,?> reply) || !(reply.get("option_count") instanceof Number count) || count.intValue()!=options.size())return List.of();
        return List.copyOf(options);
    }
    public static Map<String,Object> captureTask(AgentRuntimeContexts.Context context,Map<String,Object> query,Object selection,String input,String pending) {
        if(scope(query).isEmpty() || !context.identityGuards().isEmpty())return Map.of();
        String type=selection instanceof Map<?,?> saved && scope(query).equals(saved.get("scope"))?Objects.toString(saved.get("task_type"),""):"";
        if(type.isEmpty())type=declaredType(input,Objects.toString(query.get("course_name"),""));
        if(type.isEmpty())type=declaredType(pending,Objects.toString(query.get("course_name"),""));
        if(!Set.of("theory","experimental_practical","both").contains(type))return Map.of();
        boolean read=false,matched=false;
        for(var observation:context.observations())if(Set.of("read_timetable","analyze_timetable").contains(observation.tool())) {
            read=true;for(var row:observation.result().path("facts").path("course_overview"))if(Objects.equals(query.get("class_name"),row.path("class_name").asText())
                    && Objects.equals(query.get("course_name"),row.path("course_name").asText()) && (type.equals("both") || type.equals(row.path("task_type").asText())))matched=true;
        }
        return !read || matched?Map.of("scope",scope(query),"task_type",type):Map.of();
    }
    public static List<Map<String,Object>> captureOptions(AgentRuntimeContexts.Context context,JsonNode result,Map<String,Object> query) {
        if(!"choose_slot".equals(result.path("reply").path("next_step").asText()) || scope(query).isEmpty())return List.of();
        var declared=new HashSet<String>();result.path("reply").path("fact_refs").forEach(ref->declared.add(ref.asText()));
        var output=new ArrayList<Map<String,Object>>();
        for(var observation:context.observations())if(observation.tool().equals("find_available_slots") && observation.result().path("status").asText().equals("ok")) {
            var data=observation.result();String source=data.path("source_ref").asText(),ref=data.path("facts").path("row_ref").asText();if(!context.hasRow(ref))continue;
            if(data.path("facts").path("joint").asBoolean()) {
                int number=0;
                for(var option:data.path("facts").path("options")) {
                    String prefix="备选"+(++number)+"：";
                    var proofs=new HashSet<String>();data.path("evidence_refs").forEach(proof->proofs.add(proof.asText()));
                    boolean shown=declared.stream().map(context::requireReplyFact).anyMatch(fact->fact.kind().equals("available_slot") && fact.text().startsWith(prefix) && proofs.containsAll(fact.evidenceRefs()));
                    if(!shown)continue;
                    var moves=new ArrayList<Map<String,Object>>();
                    for(var move:option.path("moves")) {
                        var original=context.requireRow(source,move.path("row_ref").asText());
                        var savedMove=new LinkedHashMap<String,Object>();savedMove.put("task_type",moves.isEmpty()?"theory":"experimental_practical");savedMove.put("course_id",original.courseId());savedMove.put("origin_day",original.day());savedMove.put("origin_start",original.startPeriod());savedMove.put("period_count",original.periodCount());
                        savedMove.put("target_day",move.path("target_day").asInt());savedMove.put("target_start",move.path("target_start").asInt());moves.add(Map.copyOf(savedMove));
                    }
                    if(moves.size()!=2)continue;
                    var choice=new LinkedHashMap<String,Object>();choice.put("scope",scope(query));choice.put("index",number);choice.put("task_type","both");choice.put("moves",List.copyOf(moves));
                    choice.put("source_version",data.path("source_version").asText());choice.put("validation_version",data.path("facts").path("validation_version").asText());output.add(Map.copyOf(choice));
                }
                continue;
            }
            var row=context.requireRow(source,ref);String kind="unknown";
            for(var read:context.observations())for(var item:read.result().path("facts").path("course_overview"))if(item.path("course_id").asLong()==row.courseId())kind=item.path("task_type").asText("unknown");
            int index=0;for(var option:data.path("facts").path("options")) {
                index++;String prefix="备选"+index+"：";boolean displayed=false;
                var proofs=new HashSet<String>();data.path("evidence_refs").forEach(proof->proofs.add(proof.asText()));
                for(String fact:declared){var nativeFact=context.requireReplyFact(fact);
                    if(nativeFact.kind().equals("available_slot") && nativeFact.text().startsWith(prefix) && proofs.containsAll(nativeFact.evidenceRefs()))displayed=true;}
                if(!displayed)continue;
                var value=new LinkedHashMap<String,Object>();value.put("index",index);value.put("scope",scope(query));value.put("course_id",row.courseId());value.put("task_type",kind);
                value.put("source_version",row.sourceVersion());value.put("origin_day",row.day());value.put("origin_start",row.startPeriod());value.put("period_count",row.periodCount());
                value.put("target_day",option.path("day").asInt());value.put("target_start",option.path("start").asInt());
                value.put("validation_version",data.path("facts").path("validation_version").asText());output.add(Map.copyOf(value));
            }
        }
        // Two separate searches may each expose '备选1'. Never bind an ambiguous ordinal.
        var indices=new HashSet<Object>();for(var option:output)if(!indices.add(option.get("index")))return List.of();
        return List.copyOf(output);
    }
    public static void validate(AgentRuntimeContexts.Context context,List<AgentChangeSelection.Move> moves) {
        var choice=context.selectedSlot();if(choice.isEmpty())return;
        if(choice.get("moves") instanceof List<?> selected) {
            if(!"both".equals(choice.get("task_type")) || selected.size()!=2 || moves.size()!=2 || !(choice.get("scope") instanceof Map<?,?> bound))throw mismatch();
            var seen=new HashSet<Long>();
            for(var move:moves) {
                var row=move.original();
                if(!seen.add(row.courseId()) || !Objects.equals(choice.get("source_version"),row.sourceVersion())
                        || !Objects.equals(bound.get("semester_code"),row.scope().get("semester_code")) || !Objects.equals(bound.get("source"),row.scope().get("source"))
                        || !Objects.equals(bound.get("draft_slot"),row.scope().getOrDefault("draft_slot",0))
                        || context.observedCourseRows(row.sourceRef(),row.courseId()).stream().noneMatch(item->Objects.equals(bound.get("class_name"),item.className())))throw mismatch();
                var matches=selected.stream().filter(Map.class::isInstance).map(Map.class::cast).filter(item->item.get("course_id") instanceof Number id && id.longValue()==row.courseId()).toList();
                if(matches.size()!=1)throw mismatch();var target=matches.get(0);
                if(!Objects.equals(target.get("origin_day"),row.day()) || number(target.get("origin_start"))!=row.startPeriod() || number(target.get("period_count"))!=row.periodCount()
                        || number(target.get("target_day"))!=move.targetDay() || number(target.get("target_start"))!=move.targetStart())throw mismatch();
            }
            return;
        }
        if(moves.size()!=1)throw mismatch();var move=moves.get(0);var row=move.original();
        if(!(choice.get("scope") instanceof Map<?,?> bound) || !Objects.equals(bound.get("semester_code"),row.scope().get("semester_code"))
                || !Objects.equals(bound.get("source"),row.scope().get("source")) || !Objects.equals(bound.get("draft_slot"),row.scope().getOrDefault("draft_slot",0))
                || !(choice.get("course_id") instanceof Number id) || id.longValue()!=row.courseId()
                || !Objects.equals(choice.get("source_version"),row.sourceVersion())
                || !Objects.equals(choice.get("period_count"),row.periodCount()) || !Objects.equals(choice.get("target_day"),move.targetDay()) || !Objects.equals(choice.get("target_start"),move.targetStart())
                || context.observedCourseRows(row.sourceRef(),row.courseId()).stream().noneMatch(observed->Objects.equals(bound.get("class_name"),observed.className()))
                || choice.containsKey("origin_day") && !Objects.equals(choice.get("origin_day"),row.day()) || choice.containsKey("origin_start") && !Objects.equals(choice.get("origin_start"),row.startPeriod()))throw mismatch();
        boolean typeMatches=false;for(var read:context.observations())for(var item:read.result().path("facts").path("course_overview"))if(item.path("course_id").asLong()==row.courseId()
                && Objects.equals(choice.get("task_type"),item.path("task_type").asText()) && Objects.equals(bound.get("course_name"),item.path("course_name").asText()))typeMatches=true;
        if(!typeMatches)throw mismatch();
    }
    public static void validateBusinessVersion(AgentRuntimeContexts.Context context,String version) {
        if(context.selectedSlot().get("validation_version") instanceof String old && !old.isBlank() && !old.equals(version))throw mismatch();
    }
    private static BusinessException mismatch(){return new BusinessException(4091,"所选备选与当前课节或来源不一致，请重新查询备选；本次未执行调课");}
    private static long number(Object value){return value instanceof Number number?number.longValue():-1;}
}
