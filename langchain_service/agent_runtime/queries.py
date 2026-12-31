"""Queries responsibilities extracted from the agent entry point."""
import re
from typing import Any
from schemas import ConversationState
from tools.course_query_tool import _format_entity_candidates, teacher_weekday_answer
from agent_runtime import conversation
from agent_runtime import parsing
from agent_runtime import results


def direct_course_query_result(user_input: str, state: ConversationState, prefilled: bool) -> dict[str, Any] | None:
    slots = parsing._parse_json_object(state.pending_slots)
    pending_intent = state.pending_intent
    inferred_intent = parsing._guess_intent_from_user_input(user_input)
    if inferred_intent == "analyze_schedule":
        return None
    explicit_teacher_name = parsing._extract_teacher_name(user_input)
    explicit_class_name = parsing._extract_class_name(user_input)
    intent = inferred_intent or (
        pending_intent if pending_intent in {"query_teacher_schedule", "query_class_schedule"} else ""
    )
    if explicit_teacher_name:
        intent = "query_teacher_schedule"
        slots.pop("class_name", None)
        slots["teacher_name"] = explicit_teacher_name
    elif explicit_class_name:
        intent = "query_class_schedule"
        slots.pop("teacher_name", None)
        slots["class_name"] = explicit_class_name
    if intent not in {"query_teacher_schedule", "query_class_schedule"}:
        return None

    semester_code = (
        parsing._extract_semester_code(user_input)
        or str(slots.get("semester_code") or "")
        or state.semester_code
    )
    teacher_name = str(slots.get("teacher_name") or "") or explicit_teacher_name
    class_name = str(slots.get("class_name") or "") or explicit_class_name

    if intent == "query_teacher_schedule":
        if teacher_name and semester_code:
            output = results._invoke_tool("query_teacher_schedule", {
                "teacher_name": teacher_name,
                "semester_code": semester_code,
            })
            completed_state = state.model_copy(deep=True)
            completed_state.semester_code = semester_code
            state_update = conversation.build_state_update(
                completed_state, output, ["query_teacher_schedule"], True, user_input
            )
            return results._agent_result(output, ["query_teacher_schedule"], state_update, "call_backend")
        if teacher_name and not semester_code:
            output = f"要查询{teacher_name}老师的课程，请提供学期编号，例如 2025-2026-2。"
            state_update = conversation.build_state_update(state, output, [], prefilled, user_input)
            return results._agent_result(output, [], state_update, "ask_user")

    if intent == "query_class_schedule":
        if class_name and semester_code:
            output = results._invoke_tool("query_class_schedule", {
                "class_name": class_name,
                "semester_code": semester_code,
            })
            completed_state = state.model_copy(deep=True)
            completed_state.semester_code = semester_code
            state_update = conversation.build_state_update(
                completed_state, output, ["query_class_schedule"], True, user_input
            )
            return results._agent_result(output, ["query_class_schedule"], state_update, "call_backend")
        if class_name and not semester_code:
            output = f"要查询{class_name}的课表，请提供学期编号，例如 2025-2026-2。"
            state_update = conversation.build_state_update(state, output, [], prefilled, user_input)
            return results._agent_result(output, [], state_update, "ask_user")

    return None


def direct_class_followup_result(
    user_input: str,
    state: ConversationState,
    chat_history_text: str,
) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    if not re.fullmatch(r"(20\d{2}|\d{2})\s*级?", text):
        return None
    class_name = _last_class_from_history(chat_history_text)
    if not class_name:
        return None
    semester_code = state.semester_code or parsing._extract_semester_code(
        conversation._last_recoverable_query_message(chat_history_text)
    )
    if not semester_code:
        return None
    combined = f"{text}{class_name}"
    output = results._invoke_tool("query_class_schedule", {
        "class_name": combined,
        "semester_code": semester_code,
    })
    completed_state = state.model_copy(deep=True)
    completed_state.semester_code = semester_code
    state_update = conversation.build_state_update(completed_state, output, ["query_class_schedule"], True, user_input)
    return results._agent_result(output, ["query_class_schedule"], state_update, "call_backend")


def _last_class_from_history(chat_history_text: str) -> str:
    for role, content in reversed(conversation._conversation_messages(chat_history_text)):
        if role != "user" or not content:
            continue
        name = parsing._extract_class_name(content)
        if name:
            return name
    return ""


def direct_teacher_followup_result(
    user_input: str,
    state: ConversationState,
    chat_history_text: str,
) -> dict[str, Any] | None:
    text = user_input or ""
    if not re.search(r"(他|她|这位老师|该老师)", text):
        return None
    if not any(word in text for word in ["课", "上课", "周", "星期"]):
        return None
    if parsing._extract_teacher_name(text):
        return None

    slots = parsing._parse_json_object(state.pending_slots)
    teacher_name = str(slots.get("teacher_name") or "") or _last_teacher_from_history(chat_history_text)
    semester_code = parsing._extract_semester_code(text) or state.semester_code
    if not semester_code:
        semester_code = parsing._extract_semester_code(conversation._last_recoverable_query_message(chat_history_text))
    if not teacher_name or not semester_code:
        return None

    weekday_match = re.search(r"(周[一二三四五六日天]|星期[一二三四五六日天])", text)
    if weekday_match:
        weekday = weekday_match.group(0).replace("星期", "周").replace("周天", "周日")
        weekday_output = teacher_weekday_answer(teacher_name, semester_code, weekday)
        if weekday_output:
            completed_state = state.model_copy(deep=True)
            completed_state.semester_code = semester_code
            state_update = conversation.build_state_update(
                completed_state, weekday_output, ["query_teacher_schedule"], True, user_input
            )
            return results._agent_result(
                weekday_output, ["query_teacher_schedule"], state_update, "call_backend"
            )

    output = results._invoke_tool("query_teacher_schedule", {
        "teacher_name": teacher_name,
        "semester_code": semester_code,
    })
    if weekday_match and "当前已排课表" not in output and "最新排课方案" not in output:
        output = (
            output.rstrip()
            + f"\n\n说明：当前课表快照没有具体的星期和节次数据，无法判断{teacher_name}老师"
            + f"{weekday_match.group(0)}是否有课。"
        )
    completed_state = state.model_copy(deep=True)
    completed_state.semester_code = semester_code
    state_update = conversation.build_state_update(completed_state, output, ["query_teacher_schedule"], True, user_input)
    return results._agent_result(output, ["query_teacher_schedule"], state_update, "call_backend")


def _last_teacher_from_history(chat_history_text: str) -> str:
    for role, content in reversed(conversation._conversation_messages(chat_history_text)):
        if role != "user" or not content:
            continue
        name = parsing._extract_teacher_name(content)
        if name:
            return name
    return ""


def direct_search_result(user_input: str, state: ConversationState, prefilled: bool) -> dict[str, Any] | None:
    if parsing._guess_intent_from_user_input(user_input) != "search_courses":
        return None
    semester_code = parsing._extract_semester_code(user_input) or state.semester_code
    keyword = parsing._extract_search_keyword(user_input)
    if not semester_code:
        output = "请提供学期编号，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], prefilled, user_input)
        return results._agent_result(output, [], state_update, "ask_user")
    if not keyword:
        output = "请告诉我要搜索的课程名称、教师或关键词。"
        state_update = conversation.build_state_update(state, output, [], prefilled, user_input)
        return results._agent_result(output, [], state_update, "ask_user")
    output = results._invoke_tool("search_courses", {
        "semester_code": semester_code,
        "keyword": keyword,
    })
    completed_state = state.model_copy(deep=True)
    completed_state.semester_code = semester_code
    state_update = conversation.build_state_update(completed_state, output, ["search_courses"], True, user_input)
    return results._agent_result(output, ["search_courses"], state_update, "call_backend")
