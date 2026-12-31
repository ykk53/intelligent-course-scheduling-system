"""Conversation responsibilities extracted from the agent entry point."""
import json
from typing import Any
from schemas import ConversationState
from turn_policy import (explicit_start, is_cancellation, is_read_request,
                         positive_request, request_permissions, room_change_requested)
from agent_runtime import parsing


def _state_to_dict(state: dict | ConversationState) -> dict:
    if isinstance(state, ConversationState):
        return state.model_dump()
    return dict(state)


def state_from_legacy(metadata: dict[str, Any] | None) -> ConversationState:
    metadata = metadata or {}
    return ConversationState(
        semester_code=str(metadata.get("semester_code") or ""),
        task_id=str(metadata.get("task_id") or ""),
        last_lesson_id=int(metadata.get("last_lesson_id") or 0),
        pending_intent=str(metadata.get("pending_intent") or ""),
        pending_slots=parsing._json_string(metadata.get("pending_slots"), "{}"),
        last_agent_question=str(metadata.get("last_agent_question") or ""),
        context_summary=str(metadata.get("context_summary") or ""),
        soft_constraint_state=parsing._json_string(metadata.get("soft_constraint_state"), "{}"),
    )


def _extract_contextual_payload(user_input: str) -> tuple[str, str, dict[str, Any]]:
    text = user_input or ""
    marker = "【当前用户输入】"
    if marker not in text:
        return text, "", {}
    context_text, current_text = text.rsplit(marker, 1)
    history = ""
    state: dict[str, Any] = {}

    history_marker = "近期对话:"
    state_marker = "状态JSON:"
    if history_marker in context_text:
        history_part = context_text.split(history_marker, 1)[1]
        if state_marker in history_part:
            history_part = history_part.split(state_marker, 1)[0]
        history = history_part.strip()
    if state_marker in context_text:
        state_part = context_text.split(state_marker, 1)[1].strip()
        state = parsing._parse_json_object(state_part)

    return current_text.strip(), history, state


def _merge_missing_state(state: ConversationState, embedded_state: dict[str, Any]) -> ConversationState:
    merged = state.model_copy(deep=True)
    for key, value in embedded_state.items():
        if not hasattr(merged, key) or value is None or value == "":
            continue
        current = getattr(merged, key)
        if current in ("", "{}", None) or (key == "last_lesson_id" and not current):
            setattr(merged, key, value)
    return merged


def prepare_input_for_state(user_input: str, state: ConversationState) -> tuple[str, ConversationState, bool]:
    current = state.model_copy(deep=True)
    if is_cancellation(user_input):
        current.pending_intent = ""
        current.pending_slots = "{}"
        current.last_agent_question = ""
        user_input = positive_request(user_input)
    elif current.pending_intent and is_read_request(user_input) and parsing._guess_intent_from_user_input(user_input) != current.pending_intent:
        current.pending_intent = ""
        current.pending_slots = "{}"
        current.last_agent_question = ""
    slots = parsing._parse_json_object(current.pending_slots)
    prefilled = False
    teacher_name = parsing._extract_teacher_name(user_input)
    class_name = parsing._extract_class_name(user_input)
    explicit_intent = parsing._guess_intent_from_user_input(user_input)
    if not explicit_intent and current.pending_intent in {"query_teacher_schedule", "query_class_schedule"}:
        if teacher_name:
            explicit_intent = "query_teacher_schedule"
        elif class_name:
            explicit_intent = "query_class_schedule"
    if explicit_intent in {"query_teacher_schedule", "query_class_schedule"}:
        existing_semester = str(slots.get("semester_code") or "") or current.semester_code
        if explicit_intent != current.pending_intent:
            slots = {}
        current.pending_intent = explicit_intent
        semester = parsing._extract_semester_code(user_input)
        if teacher_name:
            slots["teacher_name"] = teacher_name
            slots.pop("class_name", None)
            prefilled = True
        if class_name:
            slots["class_name"] = class_name
            slots.pop("teacher_name", None)
            prefilled = True
        if semester:
            slots["semester_code"] = semester
            current.semester_code = semester
            prefilled = True
        elif existing_semester:
            slots["semester_code"] = existing_semester
            current.semester_code = existing_semester
        current.pending_slots = json.dumps(slots, ensure_ascii=False)

    if current.pending_intent:
        semester = parsing._extract_semester_code(user_input)
        task_id = parsing._extract_task_id(user_input)
        lesson_id = parsing._extract_lesson_id(user_input)

        if semester:
            slots["semester_code"] = semester
            current.semester_code = semester
            prefilled = True
        if parsing._slot_missing(slots, "task_id") and task_id:
            slots["task_id"] = task_id
            current.task_id = task_id
            prefilled = True
        if parsing._slot_missing(slots, "last_lesson_id") and lesson_id:
            slots["last_lesson_id"] = lesson_id
            current.last_lesson_id = int(lesson_id)
            prefilled = True

        current.pending_slots = json.dumps(slots, ensure_ascii=False)
        if current.pending_intent in {"start_auto_scheduling", "create_schedule_task"} and slots.get("semester_code") and explicit_start(user_input):
            return f"开始自动排课，学期 {slots['semester_code']}", current, True
        if current.pending_intent == "check_scheduling_progress" and slots.get("task_id"):
            return f"查询排课进度，任务ID是 {slots['task_id']}", current, True
        if current.pending_intent == "query_teacher_schedule" and slots.get("semester_code") and slots.get("teacher_name"):
            return f"{slots['semester_code']} {slots['teacher_name']}老师有什么课", current, True
        if current.pending_intent == "query_class_schedule" and slots.get("semester_code") and slots.get("class_name"):
            return f"{slots['semester_code']} {slots['class_name']}的课表", current, True

    return user_input, current, prefilled


def recover_state_from_history(
    user_input: str,
    state: ConversationState,
    chat_history_text: str,
) -> ConversationState:
    semester = parsing._extract_semester_code(user_input)
    if not semester or parsing._guess_intent_from_user_input(user_input):
        return state

    previous_query = _last_recoverable_query_message(chat_history_text)
    if previous_query:
        intent = parsing._guess_intent_from_user_input(previous_query)
        slots = {}
        if intent == "query_teacher_schedule":
            teacher_name = parsing._extract_teacher_name(previous_query)
            if teacher_name:
                slots["teacher_name"] = teacher_name
        elif intent == "query_class_schedule":
            class_name = parsing._extract_class_name(previous_query)
            if class_name:
                slots["class_name"] = class_name

        if slots:
            slots["semester_code"] = semester
            recovered = state.model_copy(deep=True)
            recovered.semester_code = semester
            recovered.pending_intent = intent
            recovered.pending_slots = json.dumps(slots, ensure_ascii=False)
            recovered.last_agent_question = recovered.last_agent_question or "已根据历史查询补全教师/班级，请确认学期。"
            return recovered

    if state.pending_intent in {"query_teacher_schedule", "query_class_schedule"}:
        slots = parsing._parse_json_object(state.pending_slots)
        if slots.get("teacher_name") or slots.get("class_name"):
            slots["semester_code"] = semester
            recovered = state.model_copy(deep=True)
            recovered.semester_code = semester
            recovered.pending_slots = json.dumps(slots, ensure_ascii=False)
            return recovered

    return state


def _last_user_message(chat_history_text: str) -> str:
    for role, content in reversed(_conversation_messages(chat_history_text)):
        if role == "user" and content:
            return content
    return ""


def _last_recoverable_query_message(chat_history_text: str) -> str:
    for role, content in reversed(_conversation_messages(chat_history_text)):
        if role != "user" or not content:
            continue
        if is_cancellation(content):
            return ""
        if parsing._guess_intent_from_user_input(content) in {"query_teacher_schedule", "query_class_schedule"}:
            return content
    return ""


def _conversation_messages(chat_history_text: str) -> list[tuple[str, str]]:
    if not chat_history_text:
        return []
    messages = []
    current_role = ""
    current_lines: list[str] = []
    for line in chat_history_text.splitlines():
        if line.startswith("用户：") or line.startswith("助手："):
            if current_role and current_lines:
                messages.append((current_role, "\n".join(current_lines).strip()))
            current_role = "user" if line.startswith("用户：") else "assistant"
            current_lines = [line.split("：", 1)[1]]
        elif current_role:
            current_lines.append(line)
    if current_role and current_lines:
        messages.append((current_role, "\n".join(current_lines).strip()))
    return messages


def build_state_update(
    state: ConversationState,
    output: str,
    tool_calls: list[str],
    prefilled: bool,
    user_input: str = "",
) -> dict[str, Any]:
    updated = state.model_copy(deep=True)
    should_extract_business_ids = bool(tool_calls or prefilled) or not parsing._looks_like_question(output)
    semester = parsing._extract_semester_code(output) if should_extract_business_ids else ""
    task_id = parsing._extract_task_id_from_output(output)
    lesson_id = parsing._extract_lesson_id(output)
    if semester:
        updated.semester_code = semester
    if task_id:
        updated.task_id = task_id
    if lesson_id:
        updated.last_lesson_id = int(lesson_id)

    pending_intent, pending_slots, question = infer_pending_state(
        updated, output, tool_calls, prefilled, user_input
    )
    updated.pending_intent = pending_intent
    updated.pending_slots = json.dumps(pending_slots, ensure_ascii=False)
    updated.last_agent_question = question
    updated.context_summary = summarize_context(updated, output)
    if not updated.soft_constraint_state:
        updated.soft_constraint_state = "{}"
    return updated.model_dump()


def infer_pending_state(
    state: ConversationState,
    output: str,
    tool_calls: list[str],
    prefilled: bool,
    user_input: str = "",
) -> tuple[str, dict[str, Any], str]:
    text = output or ""
    if tool_calls or (prefilled and not parsing._looks_like_question(text)):
        return "", {}, ""
    input_intent = parsing._guess_intent_from_user_input(user_input)
    if not state.pending_intent and not input_intent:
        return "", {}, ""
    if parsing._looks_like_question(text):
        if "学期" in text or "学期编号" in text:
            intent = state.pending_intent or input_intent or parsing._guess_intent_from_question(text) or "start_auto_scheduling"
            slots = parsing._parse_json_object(state.pending_slots)
            teacher_name = parsing._extract_teacher_name(user_input)
            class_name = parsing._extract_class_name(user_input)
            if intent == "query_teacher_schedule" and teacher_name:
                slots["teacher_name"] = teacher_name
            if intent == "query_class_schedule" and class_name:
                slots["class_name"] = class_name
            slots.setdefault("semester_code", None)
            return intent, slots, text.strip()
        if "任务ID" in text or "任务 ID" in text:
            slots = parsing._parse_json_object(state.pending_slots)
            slots.setdefault("task_id", None)
            return state.pending_intent or "check_scheduling_progress", slots, text.strip()
        if "课程ID" in text or "lessonId" in text or "课程序号" in text:
            slots = parsing._parse_json_object(state.pending_slots)
            slots.setdefault("last_lesson_id", None)
            return state.pending_intent or "modifying_lesson", slots, text.strip()
    return "", {}, ""


def summarize_context(state: ConversationState, output: str) -> str:
    parts = []
    if state.semester_code:
        parts.append(f"当前学期为 {state.semester_code}")
    if state.task_id:
        parts.append(f"当前排课任务ID为 {state.task_id}")
    if state.last_lesson_id:
        parts.append(f"最近操作课程ID为 {state.last_lesson_id}")
    if state.pending_intent:
        parts.append(f"正在补全 {state.pending_intent}")
    if not parts:
        return state.context_summary or ""
    return "；".join(parts) + "。"
