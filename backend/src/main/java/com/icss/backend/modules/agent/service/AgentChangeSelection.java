package com.icss.backend.modules.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.icss.backend.common.exception.BusinessException;
import java.util.*;

/** Request-local candidate input only. Creates neither a pending action nor execution authority. */
public final class AgentChangeSelection {
    private AgentChangeSelection() { }

    public record Move(String rowRef, AgentRuntimeContexts.Context.ObservedRow original,
                       int targetDay, int targetStart) { }
    public record Selection(String sourceRef, String sourceVersion, Map<String,Object> scope,
                            List<Move> moves) { }

    /** writeSemester must come from the Java page context, never model arguments or read scope. */
    public static Selection parse(AgentRuntimeContexts.Context context, String writeSemester, JsonNode input) {
        closed(input, Set.of("source_ref", "moves"));
        String source = text(input.get("source_ref"));
        JsonNode moves = input.get("moves");
        if (writeSemester == null || writeSemester.isBlank() || !context.semesters.contains(writeSemester)
                || moves == null || !moves.isArray() || moves.isEmpty() || moves.size() > 12) throw invalid();
        var result = new ArrayList<Move>();
        var courses = new HashSet<Long>();
        AgentRuntimeContexts.Context.ObservedRow first = null;
        for (JsonNode move : moves) {
            closed(move, Set.of("row_ref", "target_day", "target_start"));
            String rowRef = text(move.get("row_ref"));
            var original = context.requireRow(source, rowRef);
            context.checkFocusedRow(original);
            if(!Set.of("saved","draft").contains(Objects.toString(original.scope().get("source"))))throw new BusinessException(4001,"最新求解方案只读；请先保存课表或另存草稿，再生成调整预览");
            if (!writeSemester.equals(original.scope().get("semester_code"))) throw invalid();
            if (first == null) first = original;
            else if (!first.sourceVersion().equals(original.sourceVersion()) || !first.scope().equals(original.scope())
                    || !first.rules().equals(original.rules())) throw invalid();
            // Native draft edits move a whole course group: never collapse two rows silently.
            if (!courses.add(original.courseId())) throw invalid();
            int day = integer(move.get("target_day"));
            int start = integer(move.get("target_start"));
            if (day < 1 || day > 5 || start < 1
                    || (long) start + original.periodCount() - 1 > original.rules().totalPeriods()
                    || !original.rules().isLegalStart(start, original.periodCount())) throw invalid();
            if (List.of("周一","周二","周三","周四","周五","周六","周日").get(day - 1).equals(original.day())
                    && start == original.startPeriod()) throw invalid();
            result.add(new Move(rowRef, original, day, start));
        }
        AgentTaskContinuation.validate(context,result);
        return new Selection(source, first.sourceVersion(), first.scope(), List.copyOf(result));
    }

    private static void closed(JsonNode node, Set<String> keys) {
        if (node == null || !node.isObject() || node.size() != keys.size()) throw invalid();
        var names = node.fieldNames();
        while (names.hasNext()) if (!keys.contains(names.next())) throw invalid();
    }
    private static String text(JsonNode node) {
        if (node == null || !node.isTextual() || node.textValue().isBlank() || node.textValue().length() > 160) throw invalid();
        return node.textValue();
    }
    private static int integer(JsonNode node) {
        if (node == null || !node.isIntegralNumber() || !node.canConvertToInt()) throw invalid();
        return node.intValue();
    }
    private static BusinessException invalid() { return new BusinessException(4001,"调课候选参数无效，请重新读取来源并选择课节和目标时间"); }
}
