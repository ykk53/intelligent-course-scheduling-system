package com.icss.backend.modules.agent.service;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.*;

/** Server-derived query intent descriptions, never evidence/row/candidate authority. */
public final class AgentQueryMemory {
    private AgentQueryMemory(){}
    public static final List<String> FILTERS=List.of("semester_code","source","draft_slot","teacher_name","class_name","course_name","day");
    public static Map<String,Object> restore(Object value) {
        var result=new LinkedHashMap<String,Object>();
        if(value instanceof Map<?,?> map)for(String key:FILTERS)if(map.get(key) instanceof String || map.get(key) instanceof Integer || map.get(key) instanceof Long)result.put(key,map.get(key));
        return result;
    }
    public static Map<String,Object> capture(AgentRuntimeContexts.Context context,Object previous) {
        var result=restore(previous);
        for(var observation:context.observations()) {
            if(!Set.of("read_timetable","analyze_timetable").contains(observation.tool()))continue;
            var scope=observation.result().path("scope");
            if(!Set.of("saved","draft","latest_plan").contains(scope.path("source").asText()))continue;
            // A newly read scope replaces the old task, rather than leaking
            // an omitted old course or draft slot into the next semester.
            result.clear();
            for(String key:FILTERS)if(scope.hasNonNull(key))result.put(key,scalar(scope.path(key)));
            var previousTask=restore(previous);
            if(scope.path("class_name").asText().isBlank() && scope.path("course_id").isIntegralNumber() && previousTask.get("class_name") instanceof String className)
                for(var row:observation.result().path("facts").path("course_overview"))if(className.equals(row.path("class_name").asText())){result.put("class_name",className);break;}
            if(!scope.path("source").asText().equals("draft"))result.put("draft_slot",0);
            if(scope.path("course_id").isIntegralNumber() && scope.path("course_name").asText().isBlank()) {
                var names=new LinkedHashSet<String>();for(var row:observation.result().path("facts").path("course_overview"))if(row.path("course_id").equals(scope.path("course_id")) && !row.path("course_name").asText().isBlank())names.add(row.path("course_name").asText());
                if(names.size()==1)result.put("course_name",names.iterator().next());
            }
        }
        for(var guard:context.identityGuards()) {
            // A newly failed resolution starts a new unresolved task. Do not
            // carry an unrelated old course/class into a teacher correction.
            for(var observation:context.observations()) {
                var resolution=observation.result().path("facts").path("resolution");
                if(!Objects.toString(guard.get("query")).equals(resolution.path("query").asText())
                        || !Objects.toString(guard.get("entity_type")).equals(resolution.path("type").asText())
                        || !Set.of("not_found","ambiguous").contains(resolution.path("status").asText()))continue;
                if(!context.resumingQuery()) {
                    result.clear();
                    // A multi-entity request may resolve the class before failing on its course.
                    // Carry those actual same-turn identities, not unrelated older filters.
                    for(var prior:context.observations()) {
                        var nativeResolution=prior.result().path("facts").path("resolution");
                        String canonical=nativeResolution.path("canonicalName").asText(nativeResolution.path("canonical_name").asText());
                        if(!"resolved".equals(nativeResolution.path("status").asText()) || canonical.isBlank()
                                || !Objects.equals(guard.get("semester_code"),prior.result().path("scope").path("semester_code").asText()))continue;
                        String field=switch(nativeResolution.path("type").asText()){case "class"->"class_name";case "teacher"->"teacher_name";case "course"->"course_name";default->"";};
                        if(!field.isEmpty())result.put(field,canonical);
                    }
                }
                for(String field:FILTERS)if(observation.arguments().hasNonNull(field))result.put(field,scalar(observation.arguments().path(field)));
                var requested=context.requestedSources().getOrDefault(Objects.toString(guard.get("semester_code")),Set.of());
                if(requested.size()==1){String[] parts=requested.iterator().next().split(":");result.put("source",parts[0]);result.put("draft_slot",Integer.parseInt(parts[1]));}
            }
            result.put("semester_code",guard.get("semester_code"));
            String key=switch(Objects.toString(guard.get("entity_type"))){case "teacher"->"teacher_name";case "class"->"class_name";default->"course_name";};
            result.put(key,guard.get("query"));
        }
        var retained=context.nativeTaskClass();if(Objects.equals(retained.get("semester_code"),result.get("semester_code")) && retained.get("class_name") instanceof String name)result.put("class_name",name);
        return result;
    }
    private static Object scalar(JsonNode value){return value.isIntegralNumber()?value.intValue():value.asText();}
    public static boolean hasEntity(Map<String,Object> task){return List.of("teacher_name","class_name","course_name").stream().anyMatch(k->task.get(k) instanceof String s && !s.isBlank());}
    public static boolean acknowledgementWithoutChoice(String input){return input.trim().matches("(?i)(?:是的|是|对|对的|好的|好|嗯|恩|可以|行|同意|没问题|没错|ok|okay|yes)[。，！!\\s]*");}
    public static Map<String,Object> corrected(Map<String,Object> task,AgentRuntimeContexts.Context context) {
        var result=restore(task);
        for(var identity:context.confirmedIdentities()) {
            if(result.containsKey("semester_code") && !Objects.equals(result.get("semester_code"),identity.get("semester_code")))continue;
            String field=switch(Objects.toString(identity.get("entity_type"))){case "class"->"class_name";case "teacher"->"teacher_name";default->"course_name";};
            result.put("semester_code",identity.get("semester_code"));result.put(field,identity.get("canonical_name"));
        }
        return result;
    }
    /** Actual user text is task context only, never evidence or execution authority.
     * Legacy guarded sessions recover from user messages, never assistant prose. */
    public static String pendingRequest(Object saved,List<Map<String,String>> recent,Object guards) {
        if(saved instanceof String text && !text.isBlank() && text.length()<=4000)return text;
        if(guards instanceof List<?> list)for(int i=recent.size()-1;i>=0;i--) {
            var message=recent.get(i);String text=message.getOrDefault("content","");
            if(!"user".equals(message.get("role")) || text.isBlank() || text.length()>4000)continue;
            for(Object item:list)if(item instanceof Map<?,?> guard && guard.get("query") instanceof String query && !query.isBlank() && text.contains(query))return text;
        }
        return "";
    }
    public static String capturePendingRequest(AgentRuntimeContexts.Context context,String previous,String input,boolean resuming,boolean cancelled,boolean preview) {
        if(cancelled || preview)return "";
        boolean newUnresolved=context.observations().stream().anyMatch(observation->{
            var resolution=observation.result().path("facts").path("resolution");
            return Set.of("not_found","ambiguous").contains(resolution.path("status").asText())
                    && context.identityGuards().stream().anyMatch(guard->Objects.equals(guard.get("query"),resolution.path("query").asText()) && Objects.equals(guard.get("entity_type"),resolution.path("type").asText()));
        });
        if(!context.identityGuards().isEmpty() && (previous.isBlank() || newUnresolved && !resuming))return input;
        if(context.identityGuards().isEmpty() && context.hasToolAttempts() && !resuming)return "";
        return previous;
    }
    public static boolean explicitCancellation(String input){return input.trim().matches("(?:请|帮我|那就)?(?:取消|结束|放弃)(?:这个|本次|当前|刚才的|刚才)?查询[。！!]?|(?:先)?不查了[。！!]?|取消[。！!]?");}
}
