package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;

/** Choice batches describe a single server reply and can only select within that reply. */
final class AgentChatChoices {
    private AgentChatChoices() {}

    static void accept(JsonNode click, Map<String,Object> state, Map<String,Object> continuation,
                       AgentRuntimeContexts.Context context, boolean scopeChanged) {
        if (click == null || click.isNull()) return;
        if (scopeChanged || !(state.get("response_context") instanceof Map<?,?> reply)
                || !click.path("batch").isTextual() || !click.path("batch").textValue().equals(reply.get("choice_batch")))
            throw stale();
        if ("slots".equals(click.path("kind").asText()) && "choose_slot".equals(reply.get("next_step"))) {
            if (!click.path("index").isIntegralNumber() || !(reply.get("slot_choices") instanceof List<?> choices)) throw stale();
            var query=AgentQueryMemory.restore(state.get("query_task"));
            var scope=AgentTaskContinuation.scope(query);
            var matches=choices.stream().filter(Map.class::isInstance).map(Map.class::cast)
                    .filter(slot -> Objects.equals(slot.get("index"),click.path("index").intValue()) && scope.equals(slot.get("scope"))).toList();
            if(matches.size()!=1 || !context.writeSemester.equals(scope.get("semester_code"))) throw stale();
            var slot=matches.get(0);
            continuation.put("selected_slot",slot);
            continuation.put("task_selection",Map.of("scope",scope,"task_type",slot.get("task_type")));
            continuation.put("continuing",true);
            continuation.remove("slot_selection_unavailable");
            return;
        }
        if (!"pool".equals(click.path("kind").asText()) || !"choose_optimization_tasks".equals(reply.get("next_step")) ||
            !(reply.get("optimization_selection") instanceof Map<?,?> selection) ||
            !context.writeSemester.equals(selection.get("semester_code")) || !(selection.get("limit") instanceof Number limit)
                || !(reply.get("pool_ids") instanceof List<?> offered)) throw stale();
        var ids = new LinkedHashSet<Long>();
        if (!click.path("ids").isArray() || click.path("ids").isEmpty() || click.path("ids").size()>limit.intValue()) throw stale();
        var allowed=new HashSet<Long>();
        for(var value:offered) if(value instanceof Number n) allowed.add(n.longValue());
        for(var id:click.path("ids")) if(!id.isIntegralNumber() || !allowed.contains(id.longValue()) || !ids.add(id.longValue())) throw stale();
        context.pickedPoolIds=Set.copyOf(ids);
        context.pickedPoolClass=Objects.toString(selection.get("class_name"),"");
    }

    static Map<String,Object> slots(String batch,List<Map<String,Object>> choices) {
        var options=new ArrayList<Map<String,Object>>();
        for(var choice:choices) {
            var moves=new ArrayList<Map<String,Object>>();
            if(choice.get("moves") instanceof List<?> group) {
                for(var item:group) if(item instanceof Map<?,?> move) moves.add(displayMove(move));
            } else moves.add(displayMove(choice));
            options.add(Map.of("index",choice.get("index"),"moves",moves));
        }
        return Map.of("kind","slots","batch",batch,"options",options);
    }

    private static Map<String,Object> displayMove(Map<?,?> move) {
        String kind=switch(Objects.toString(move.get("task_type"),"")) {
            case "theory" -> "理论"; case "experimental_practical" -> "实验/实践"; default -> "课程";
        };
        return Map.of("kind",kind,"originDay",move.get("origin_day"),"targetDay",move.get("target_day"),
                "start",move.get("target_start"),"span",move.get("period_count"));
    }

    static BusinessException stale() {
        return new BusinessException(4002,"这组选择已变化，请使用最新回复中的选项或重新查询。");
    }
}
