"""Changes responsibilities extracted from the agent entry point."""
import json
from typing import Any
from schemas import ConversationState
from turn_policy import (explicit_start, is_cancellation, is_read_request,
                         positive_request, request_permissions, room_change_requested)
from agent_runtime import conversation
from agent_runtime import parsing
from agent_runtime import results


def direct_draft_edit_result(user_input: str, state: ConversationState) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    if not parsing.DRAFT_SLOT_PATTERN.search(text):
        return None
    if not any(word in text for word in ["改到", "调到", "换到", "移动到", "移到", "挪到"]):
        return None
    semester_code = parsing._extract_semester_code(text) or state.semester_code
    if not semester_code:
        output = "请先说明要调整哪个学期的方案，或在页面顶部选择学期，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    raw = results._invoke_tool("apply_lesson_change", {
        "natural_request": user_input,
        "semester_code": semester_code,
        "confirmed": False,
    })
    try:
        parsed = json.loads(raw)
    except Exception:
        parsed = {}
    output = parsed.get("answer") or raw
    pending_action = parsed.get("pendingAction")
    state_update = conversation.build_state_update(state, output, ["apply_lesson_change"], False, user_input)
    return results._agent_result(
        output,
        ["apply_lesson_change"],
        state_update,
        "confirm_required" if pending_action else "show_result",
        pending_action,
    )


def direct_smalltalk_result(user_input: str, state: ConversationState) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    if room_change_requested(text):
        output = "当前仅安排和调整上课时间，教室由教务后续分配，暂不支持调整教室。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "show_result")
    if text not in {"你好", "您好", "嗨", "hi", "hello", "Hello", "HI"}:
        return None
    output = "你好！我是智能排课助手，可以帮你查询教师课表、班级课表、搜索课程、启动自动排课，或调整上课时间。"
    state_update = conversation.build_state_update(state, output, [], False, user_input)
    return results._agent_result(output, [], state_update, "show_result")


def direct_lesson_change_result(user_input: str, state: ConversationState) -> dict[str, Any] | None:
    if not parsing._looks_like_lesson_change_request(user_input):
        return None
    semester_code = parsing._extract_semester_code(user_input) or state.semester_code
    if not semester_code:
        output = "请先说明要调整哪个学期的课表，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    raw = results._invoke_tool("apply_lesson_change", {
        "natural_request": user_input,
        "semester_code": semester_code,
        "confirmed": False,
    })
    try:
        parsed = json.loads(raw)
    except Exception:
        parsed = {}

    output = parsed.get("answer") or raw
    pending_action = parsed.get("pendingAction")
    state_update = conversation.build_state_update(state, output, ["apply_lesson_change"], False, user_input)
    return results._agent_result(
        output,
        ["apply_lesson_change"],
        state_update,
        "confirm_required" if pending_action else "show_result",
        pending_action,
    )
