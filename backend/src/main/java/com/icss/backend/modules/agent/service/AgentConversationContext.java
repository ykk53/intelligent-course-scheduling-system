package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Durable intent context, separate from query focus and request-local evidence. */
public final class AgentConversationContext {
    private AgentConversationContext() { }
    private static final Set<String> PHASES=Set.of("confirm_identity","choose_task","search_slots","choose_slot","provide_target","review_preview","needs_reread","optimization_calculating","optimization_review","optimization_applied");
    private static String text(Object value,int limit){return value instanceof String s?s.substring(0,Math.min(limit,s.length())):"";}
    private static List<String> notes(Object value){return value instanceof List<?> list?list.stream().filter(String.class::isInstance).map(v->text(v,160)).filter(s->!s.isBlank()).distinct().limit(5).toList():List.of();}
    public static Map<String,Object> restore(Object value) {
        var memory=new LinkedHashMap<String,Object>();memory.put("version",1);
        if(!(value instanceof Map<?,?> old) || !Integer.valueOf(1).equals(old.get("version")))return memory;
        if(old.get("turn_count") instanceof Number number)memory.put("turn_count",Math.max(0,Math.min(1000000,number.intValue())));
        if(old.get("active_task") instanceof Map<?,?> task) {
            var active=new LinkedHashMap<String,Object>();
            for(String key:List.of("original_request","goal","pending_question")){String item=text(task.get(key),1000);if(!item.isBlank())active.put(key,item);}
            var scope=AgentQueryMemory.restore(task.get("scope"));if(!scope.isEmpty())active.put("scope",scope);
            String type=text(task.get("task_type"),40);if(Set.of("theory","experimental_practical","both").contains(type))active.put("task_type",type);
            if(task.get("optimization") instanceof Map<?,?> optimization) {
                Map<String,Object> ref=new LinkedHashMap<>();for(String key:List.of("preparation_id","status","mode")){String item=text(optimization.get(key),80);if(!item.isBlank())ref.put(key,item);}
                if(optimization.get("revision") instanceof Number n && n.longValue()>0)ref.put("revision",n.longValue());
                if(!ref.isEmpty())active.put("optimization",ref);
            }
            String phase=text(task.get("phase"),40);if(PHASES.contains(phase))active.put("phase",phase);
            active.put("intent_notes",notes(task.get("intent_notes")));
            if(task.get("time_preferences") instanceof Map<?,?> preferences) {
                var times=new LinkedHashMap<String,Object>();String part=text(preferences.get("required_part"),20);
                if(Set.of("any","morning","afternoon","evening","daytime").contains(part))times.put("required_part",part);
                for(String key:List.of("preferred_day","preferred_start"))if(preferences.get(key) instanceof Number number && number.intValue()>=0 && number.intValue()<=18)times.put(key,number.intValue());
                if(preferences.get("avoid_friday_afternoon") instanceof Boolean avoid)times.put("avoid_friday_afternoon",avoid);
                if(!times.isEmpty())active.put("time_preferences",times);
            }
            if(task.get("preference_revision") instanceof Number number)active.put("preference_revision",Math.max(0,number.intValue()));
            if(task.get("offered_option_count") instanceof Number number)active.put("offered_option_count",Math.max(0,Math.min(5,number.intValue())));
            if(!active.isEmpty())memory.put("active_task",active);
        }
        var last=AgentQueryMemory.restore(old.get("last_query"));if(!last.isEmpty())memory.put("last_query",last);
        return memory;
    }
    @SuppressWarnings("unchecked")
    private static Map<String,Object> active(Map<String,Object> memory) {
        return memory.get("active_task") instanceof Map<?,?> map?new LinkedHashMap<>((Map<String,Object>)map):new LinkedHashMap<>();
    }
    public static Map<String,Object> forTurn(Map<String,Object> state,Map<String,Object> query,String pending) {
        var memory=restore(state.get("conversation_memory"));
        if(!memory.containsKey("active_task") && !pending.isBlank()) {
            var task=new LinkedHashMap<String,Object>();task.put("original_request",text(pending,1000));task.put("goal",text(pending,1000));task.put("scope",AgentQueryMemory.restore(query));
            if(state.get("response_context") instanceof Map<?,?> response) {
                String phase=text(response.get("next_step"),40);if(PHASES.contains(phase))task.put("phase",phase);
                task.put("pending_question",text(response.get("last_reply"),1000));
                if(response.get("option_count") instanceof Number count)task.put("offered_option_count",Math.min(5,count.intValue()));
            }
            if(state.get("task_selection") instanceof Map<?,?> selection && AgentTaskContinuation.scope(query).equals(selection.get("scope")))task.put("task_type",selection.get("task_type"));
            if(state.get("discussion") instanceof Map<?,?> discussion)task.put("intent_notes",notes(discussion.get("preferences")));
            memory.put("active_task",task);
        }
        return restore(memory);
    }
    public static Map<String,Object> selection(Object value,Map<String,Object> query) {
        var task=active(restore(value));var bound=AgentTaskContinuation.scope(AgentQueryMemory.restore(task.get("scope")));
        String type=text(task.get("task_type"),40);
        return !bound.isEmpty() && bound.equals(AgentTaskContinuation.scope(query)) && Set.of("theory","experimental_practical","both").contains(type)
                ?Map.of("scope",bound,"task_type",type):Map.of();
    }
    public static String activeSemester(Object value){return text(AgentQueryMemory.restore(active(restore(value)).get("scope")).get("semester_code"),20);}
    public static Map<String,Object> previewStatus(Object value,boolean hasPending) {
        var memory=restore(value);var task=active(memory);
        if(!hasPending && "review_preview".equals(task.get("phase"))){task.put("phase","needs_reread");task.put("offered_option_count",0);memory.put("active_task",task);}
        return memory;
    }
    private static boolean sameTask(Map<String,Object> left,Map<String,Object> right) {
        if(!AgentQueryMemory.hasEntity(left) || !AgentQueryMemory.hasEntity(right))return false;
        var bound=AgentTaskContinuation.scope(left);if(!bound.isEmpty())return bound.equals(AgentTaskContinuation.scope(right));
        for(String key:List.of("semester_code","source","teacher_name","class_name","course_name"))if(!Objects.equals(left.getOrDefault(key,key.equals("source")?"saved":""),right.getOrDefault(key,key.equals("source")?"saved":"")))return false;
        return Objects.equals(left.getOrDefault("draft_slot",0),right.getOrDefault("draft_slot",0));
    }
    public static boolean replacesTask(Object value,Map<String,Object> query,boolean resuming) {
        var task=active(restore(value));return !resuming && !task.isEmpty() && !sameTask(AgentQueryMemory.restore(task.get("scope")),query);
    }
    private static boolean nativeScopeMatches(AgentRuntimeContexts.Context context,JsonNode result,Map<String,Object> query) {
        var actual=result.path("scope");String source=result.path("source_ref").asText();
        if(!context.hasSource(source) || !AgentQueryMemory.hasEntity(query) || !Objects.equals(query.get("semester_code"),actual.path("semester_code").asText())
                || !Objects.equals(query.getOrDefault("source","saved"),actual.path("source").asText()) || !Objects.equals(query.getOrDefault("draft_slot",0),actual.path("draft_slot").asInt()))return false;
        var filters=new LinkedHashMap<String,String>();for(String field:List.of("class_name","course_name","teacher_name"))if(query.get(field) instanceof String value && !value.isBlank())filters.put(field,value);
        if(filters.entrySet().stream().allMatch(item->item.getValue().equals(actual.path(item.getKey()).asText())))return true;
        for(var observation:context.observations())if(source.equals(observation.result().path("source_ref").asText()))
            for(var row:observation.result().path("facts").path("course_overview"))if((!actual.path("course_id").isIntegralNumber() || actual.path("course_id").equals(row.path("course_id")))
                    && filters.entrySet().stream().allMatch(item->item.getValue().equals(row.path(item.getKey()).asText())))return true;
        return false;
    }
    public static String nativeTaskType(AgentRuntimeContexts.Context context,JsonNode result) {
        var selection=context.rememberedTaskSelection();if(!(selection.get("scope") instanceof Map<?,?> selected))return "";
        var query=AgentQueryMemory.restore(selected);String type=text(selection.get("task_type"),40);
        if(!Set.of("theory","experimental_practical","both").contains(type) || !nativeScopeMatches(context,result,query))return "";
        var types=new HashSet<String>();for(var row:result.path("facts").path("course_overview"))if(Objects.equals(query.get("class_name"),row.path("class_name").asText()) && Objects.equals(query.get("course_name"),row.path("course_name").asText()))types.add(row.path("task_type").asText());
        return type.equals("both")?types.containsAll(Set.of("theory","experimental_practical"))?type:"":types.contains(type)?type:"";
    }
    public static boolean dialogueRestatesTimetable(String text) {
        return java.util.regex.Pattern.compile("(?:周[一二三四五六日天]|星期[一二三四五六日天])\\s*第?\\s*[0-9一二三四五六七八九十]+\\s*(?:[-–至到]\\s*[0-9一二三四五六七八九十]+)?\\s*节|连续\\s*[0-9一二三四五六七八九十]+\\s*节|(?:备选|共|合计|总计)\\s*[0-9一二三四五六七八九十]+\\s*(?:[:：个项门课节])").matcher(text).find();
    }
    public static Map<String,Object> capture(AgentRuntimeContexts.Context context,Object previous,Map<String,Object> saved,
            JsonNode result,String input,String answer,Map<String,Object> pendingPreview) {
        var memory=restore(previous);int count=memory.get("turn_count") instanceof Number n?n.intValue():0;memory.put("turn_count",Math.min(1000000,count+1));
        if("cancel_query".equals(result.path("query_control").asText())){memory.remove("active_task");memory.remove("last_query");return memory;}
        var query=AgentQueryMemory.restore(saved.get("query_task"));memory.put("last_query",query);
        var task=active(memory);
        if(!context.optimizationTask.isEmpty()) {
            var optimization=context.optimizationTask;String status=Objects.toString(optimization.get("status"),"");
            if(status.equals("CANCELLED")){memory.remove("active_task");return restore(memory);}
            String name=Objects.toString(optimization.get("class_name"),"");String mode=Objects.toString(optimization.get("mode"),"");
            var optimizationTask=new LinkedHashMap<String,Object>();optimizationTask.put("original_request",task.containsKey("optimization")?task.getOrDefault("original_request",input):text(input,1000));
            optimizationTask.put("goal",text((mode.equals("BALANCE")?"均衡":"补入待排任务：")+name+"；"+optimization.getOrDefault("requirements_text",""),1000));
            optimizationTask.put("scope",Map.of("semester_code",context.writeSemester,"source","saved","class_name",name));
            optimizationTask.put("phase",status.equals("READY")?"optimization_review":status.equals("APPLIED")?"optimization_applied":"optimization_calculating");
            optimizationTask.put("optimization",optimization);memory.put("active_task",optimizationTask);return restore(memory);
        }
var oldScope=AgentQueryMemory.restore(task.get("scope"));
        boolean dialogue=AgentResponseComposer.conversational(result);
        String phase=saved.get("response_context") instanceof Map<?,?> response?text(response.get("next_step"),40):"none";
        boolean same=!task.isEmpty() && sameTask(oldScope,query);
        boolean nativeAction=context.observations().stream().anyMatch(observation->
                (observation.tool().equals("find_available_slots") && Set.of("ok","empty").contains(observation.result().path("status").asText())
                || observation.tool().equals("check_change_candidates") && observation.result().path("status").asText().equals("ok")) && nativeScopeMatches(context,observation.result(),query));
        boolean workflow=!dialogue && (PHASES.contains(phase) || nativeAction) && !"failed".equals(result.path("status").asText()) && (task.isEmpty() || same || nativeAction);
        if(workflow) {
            if(!same){task.clear();String goal=text(saved.get("pending_request"),1000);if(goal.isBlank())goal=text(input,1000);task.put("original_request",goal);task.put("goal",goal);}
            task.put("scope",query);task.put("phase",PHASES.contains(phase)?phase:"needs_reread");task.put("pending_question",text(answer,1000));
            String effective=result.path("state_patch").path("goal").asText("");if(!effective.isBlank())task.put("goal",text(effective,1000));
            var selection=saved.get("task_selection") instanceof Map<?,?> selected?selected:Map.of();
            if(AgentTaskContinuation.scope(query).equals(selection.get("scope")) && selection.get("task_type") instanceof String type)task.put("task_type",type);
            else if(context.selectedSlot().get("task_type") instanceof String type)task.put("task_type",type);
            var intent=new ArrayList<String>();result.path("state_patch").path("preferences").forEach(item->{if(item.isTextual())intent.add(item.asText());});
            if(!intent.isEmpty())task.put("intent_notes",notes(intent));
            int options=saved.get("response_context") instanceof Map<?,?> response && response.get("slot_choices") instanceof List<?> list?list.size():0;
            task.put("offered_option_count",options);
            for(var observation:context.observations())if(observation.tool().equals("find_available_slots") && Set.of("ok","empty").contains(observation.result().path("status").asText()) && nativeScopeMatches(context,observation.result(),query)) {
                var preferences=new LinkedHashMap<String,Object>();String part=observation.result().path("facts").path("required_part").asText();
                if(Set.of("any","morning","afternoon","evening","daytime").contains(part))preferences.put("required_part",part);
                for(String key:List.of("preferred_day","preferred_start","avoid_friday_afternoon"))if(observation.result().path("facts").path("search_preferences").has(key)) {
                    var item=observation.result().path("facts").path("search_preferences").path(key);preferences.put(key,item.isBoolean()?item.asBoolean():item.asInt());
                }
                if(!preferences.isEmpty() && !preferences.equals(task.get("time_preferences"))) {
                    int revision=task.get("preference_revision") instanceof Number n?n.intValue():0;
                    task.put("time_preferences",preferences);task.put("preference_revision",revision+1);
                }
            }
        }
        // An explanation or unrelated read updates focus, not the unfinished task.
        // Failed collection may keep intent, but cannot resurrect yesterday's menu.
        if(!task.isEmpty()) {
            if(!dialogue && context.observations().stream().anyMatch(item->Set.of("stale","unavailable","forbidden").contains(item.result().path("status").asText()))) {
                task.put("offered_option_count",0);if(pendingPreview==null)task.put("phase","needs_reread");
            }
            memory.put("active_task",task);
        }
        return restore(memory);
    }
}
