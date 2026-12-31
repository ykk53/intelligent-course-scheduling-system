"""Drafts responsibilities extracted from the agent entry point."""
from typing import Any
from schemas import ConversationState
from tools._async_bridge import run_async
from backend_client import get_backend_client
from agent_runtime import analysis
from agent_runtime import conversation
from agent_runtime import exclusions
from agent_runtime import parsing
from agent_runtime import results
from agent_runtime.task_models import TaskSlots


def direct_draft_result(user_input: str, state: ConversationState, *, slots: TaskSlots | None = None) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    intent = 'analyze_draft' if slots is not None else parsing._draft_intent(text)
    if not intent or (slots is None and parsing.BARE_DRAFT_CHOICE_PATTERN.match(text)):
        return None
    semester_code = (slots.semester_code if slots is not None else parsing._extract_semester_code(text)) or state.semester_code
    if not semester_code:
        output = "请先说明要查看哪个学期的方案，或在页面顶部选择学期，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    client = get_backend_client()
    if intent == "list_drafts":
        try:
            drafts = run_async(client.list_schedule_drafts(semester_code))
        except Exception as exc:
            return _draft_failure(state, user_input, f"方案列表查询失败: {exc}")
        output = _format_draft_list(semester_code, drafts)
        state_update = conversation.build_state_update(state, output, ["list_schedule_drafts"], False, user_input)
        return results._agent_result(output, ["list_schedule_drafts"], state_update, "call_backend")

    draft_slots = [slots.draft_slot] if slots is not None and slots.draft_slot else parsing._draft_slots(text)
    if intent == "diff_drafts":
        if len(draft_slots) < 2:
            output = "请说明要对比哪两个方案，例如“对比方案1和方案2”。"
            state_update = conversation.build_state_update(state, output, [], False, user_input)
            return results._agent_result(output, [], state_update, "ask_user")
        try:
            diff = run_async(client.diff_schedule_drafts(semester_code, draft_slots[0], draft_slots[1]))
        except Exception as exc:
            return _draft_failure(state, user_input, f"方案对比失败: {exc}")
        output = _format_draft_diff(diff)
        state_update = conversation.build_state_update(state, output, ["diff_schedule_drafts"], False, user_input)
        return results._agent_result(output, ["diff_schedule_drafts"], state_update, "call_backend")

    slot = draft_slots[0] if draft_slots else 0
    if not slot:
        output = "请说明要分析哪个方案，例如“分析方案2”。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")
    teacher_name = slots.teacher_name if slots is not None else parsing._extract_teacher_name(text)
    class_name = slots.class_name if slots is not None else parsing._extract_class_name(text)
    teacher_name, class_name, scope_error, scope_ask_user = analysis._resolve_scope(
        client, semester_code, teacher_name, class_name
    )
    if scope_error:
        state_update = conversation.build_state_update(state, scope_error, [], False, user_input)
        return dict(results._agent_result(
            scope_error, [], state_update, "ask_user" if scope_ask_user else "show_result"
        ), success=scope_ask_user)
    try:
        analysis_result = run_async(client.get_schedule_analysis(
            semester_code, teacher_name or "", class_name or "", draft_slot=slot
        ))
    except Exception as exc:
        return _draft_failure(state, user_input, f"方案分析失败: {exc}")
    if analysis_result is None or analysis_result.itemCount == 0:
        output = (
            analysis_result.message if analysis_result is not None and analysis_result.message
            else f"方案{slot} 还没有可分析的课表记录。"
        )
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "show_result")
    label = f"方案{slot}"
    if analysis_result.planName:
        label += f"《{analysis_result.planName}》"
    output = analysis._format_schedule_analysis(
        analysis_result, teacher_name, class_name, plan_label=label,
        excluded_summary=exclusions._fetch_exclusion_summary(client, semester_code),
    )
    state_update = conversation.build_state_update(state, output, ["analyze_schedule"], False, user_input)
    return results._agent_result(output, ["analyze_schedule"], state_update, "show_result")


def _draft_failure(state: ConversationState, user_input: str, output: str) -> dict[str, Any]:
    state_update = conversation.build_state_update(state, output, [], False, user_input)
    return dict(results._agent_result(output, [], state_update, "show_result"), success=False)


def _format_draft_list(semester_code: str, drafts) -> str:
    if not drafts:
        return f"{semester_code} 还没有保存的方案。"
    lines = [f"{semester_code} 的方案（最多3个位置）："]
    for draft in drafts:
        if not draft.name:
            lines.append(f"- 方案{draft.slot}：空")
            continue
        status = "有效" if draft.valid else f"已失效：{draft.invalidReason or '教学任务已更新'}"
        saved_at = (draft.updatedAt or "").replace("T", " ")[:16]
        lines.append(
            f"- 方案{draft.slot}《{draft.name}》：v{draft.version}，{draft.courseCount} 门课程，"
            f"{saved_at or '时间未记录'} 保存，{status}"
        )
    lines.append("可以继续说“分析方案2”或“对比方案1和方案2”。")
    return "\n".join(lines)


def _format_draft_diff(diff) -> str:
    if diff.message:
        return diff.message
    from_label = f"方案{diff.fromSlot}" + (f"《{diff.fromName}》" if diff.fromName else "")
    to_label = f"方案{diff.toSlot}" + (f"《{diff.toName}》" if diff.toName else "")
    lines = [
        f"{from_label} → {to_label}（v{diff.fromVersion} → v{diff.toVersion}）",
        f"课程数：{diff.fromCourseCount} → {diff.toCourseCount}",
        f"改动：移动 {diff.movedCount} 条，新增 {diff.addedCount} 条，删除 {diff.removedCount} 条",
    ]
    if diff.affectedTeachers:
        lines.append(
            f"涉及教师（{len(diff.affectedTeachers)}）："
            + "、".join(diff.affectedTeachers[:12])
        )
    if diff.affectedClasses:
        lines.append(
            f"涉及班级（{len(diff.affectedClasses)}）："
            + "、".join(diff.affectedClasses[:12])
        )
    lines.append("规则快照：" + ("有变化" if diff.rulesChanged else "未变化"))
    changes = (
        [("移动", item) for item in diff.moved]
        + [("新增", item) for item in diff.added]
        + [("删除", item) for item in diff.removed]
    )
    if not changes:
        lines.append("两个方案的课表完全一致。")
        return "\n".join(lines)
    lines.append("变动明细（最多10条）：")
    for kind, item in changes[:10]:
        name = item.courseName or f"课程{item.courseId or '-'}"
        scope = " ".join(part for part in [item.teacherName, item.className] if part)
        scope_text = f"（{scope}）" if scope else ""
        if kind == "移动":
            lines.append(f"- 移动：{name}{scope_text} {item.fromTime or '-'} → {item.toTime or '-'}")
        elif kind == "新增":
            lines.append(f"- 新增：{name}{scope_text} {item.toTime or '-'}")
        else:
            lines.append(f"- 删除：{name}{scope_text} {item.fromTime or '-'}")
    if len(changes) > 10:
        lines.append(f"- 其余 {len(changes) - 10} 条未列出")
    return "\n".join(lines)
