"""Availability responsibilities extracted from the agent entry point."""
from typing import Any
from schemas import ConversationState
from tools._async_bridge import run_async
from backend_client import get_backend_client
from agent_runtime import conversation
from agent_runtime import parsing
from agent_runtime import results


def direct_free_busy_result(
    user_input: str,
    state: ConversationState,
) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    kind = parsing._free_busy_kind(text)
    if not kind:
        return None
    if any(word in text for word in ["他", "她", "这位老师", "该老师"]):
        return None
    semester_code = parsing._extract_semester_code(text) or state.semester_code
    if not semester_code:
        output = "请先说明学期，或在页面顶部选择学期，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    client = get_backend_client()
    try:
        plan = run_async(client.get_plan_schedule(semester_code))
        rules = run_async(client.get_schedule_rules(semester_code))
    except Exception as exc:
        output = f"查询课表失败: {exc}"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return dict(results._agent_result(output, [], state_update, "show_result"), success=False)

    if plan is None or not plan.itemCount or not plan.placements:
        output = "该学期还没有已发布的排课方案，暂时无法判断空课情况。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return dict(results._agent_result(output, [], state_update, "show_result"), success=False)

    scope = parsing._free_busy_scope(text, rules.periodCounts)
    if scope is None:
        output = "请说明要查询的星期和时段，例如“周三下午”或“周一第1-2节”。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    day, start, end = scope
    label = parsing._scope_label(day, start, end, rules.periodCounts)
    wants_free = parsing._wants_free(text)
    if kind == "classes":
        output = _free_busy_classes(
            plan, semester_code, label, day, start, end, wants_free)
    elif kind == "teachers":
        output = _free_busy_teachers(
            plan, semester_code, label, day, start, end, wants_free)
    else:
        output = _free_busy_entities(
            plan, text, label, day, start, end, wants_free)

    state_update = conversation.build_state_update(state, output, ["query_free_busy"], False, user_input)
    return results._agent_result(output, ["query_free_busy"], state_update, "show_result")


def _free_busy_classes(
    plan,
    semester_code: str,
    label: str,
    day: int,
    start: int,
    end: int,
    wants_free: bool,
) -> str:
    names = sorted({item.className for item in plan.placements if item.className})
    matches = {
        name: _entity_matches(plan, "class", name, day, start, end)
        for name in names
    }
    selected = [
        name for name in names
        if (not matches[name] if wants_free else bool(matches[name]))
    ]
    heading = "没课的班级" if wants_free else "有课的班级"
    if not selected:
        return f"{semester_code} {label} 没有{heading}。"
    lines = [f"{semester_code} {label} {heading}（{len(selected)} 个）："]
    for index in range(0, len(selected), 10):
        lines.append("、".join(selected[index:index + 10]))
    return "\n".join(lines)


def _free_busy_teachers(
    plan,
    semester_code: str,
    label: str,
    day: int,
    start: int,
    end: int,
    wants_free: bool,
) -> str:
    names = sorted({item.teacherName for item in plan.placements if item.teacherName})
    matches = {
        name: _entity_matches(plan, "teacher", name, day, start, end)
        for name in names
    }
    selected = [
        name for name in names
        if (not matches[name] if wants_free else bool(matches[name]))
    ]
    heading = "有空的老师" if wants_free else "有课的老师"
    if not selected:
        return f"{semester_code} {label} 没有{heading}。"
    lines = [f"{semester_code} {label} {heading}（{len(selected)} 位）："]
    for index in range(0, len(selected), 10):
        lines.append("、".join(selected[index:index + 10]))
    return "\n".join(lines)


def _free_busy_entities(
    plan,
    text: str,
    label: str,
    day: int,
    start: int,
    end: int,
    wants_free: bool,
) -> str:
    teacher_names = sorted(
        {item.teacherName for item in plan.placements if item.teacherName},
        key=len,
        reverse=True,
    )
    class_names = sorted(
        {item.className for item in plan.placements if item.className},
        key=len,
        reverse=True,
    )
    teachers = [name for name in teacher_names if name in text]
    classes = [name for name in class_names if name in text]
    teacher_hint = parsing._extract_teacher_name(text)
    if teacher_hint and teacher_hint not in teachers:
        if teacher_hint in teacher_names:
            teachers.insert(0, teacher_hint)
        else:
            return f"未找到教师：{teacher_hint}"
    unknown_teacher = "老师" in text and not teachers
    if not teachers and not classes:
        if unknown_teacher:
            return "请提供教师全名，例如“演庚庚”，我再帮你查空课情况。"
        return "请说明要查询的教师姓名或班级，例如“王琦晖周三下午有课吗？”。"

    answers = []
    for name in teachers:
        matches = _entity_matches(plan, "teacher", name, day, start, end)
        answers.append(_format_entity_answer(
            "teacher", name, label, matches, wants_free))
    for name in classes:
        matches = _entity_matches(plan, "class", name, day, start, end)
        answers.append(_format_entity_answer(
            "class", name, label, matches, wants_free))
    if unknown_teacher:
        answers.append("另外，教师姓名不完整，请提供全名后再查教师空课情况。")
    return "\n\n".join(answers)


def _entity_matches(
    plan,
    entity_type: str,
    name: str,
    day: int,
    start: int,
    end: int,
) -> list[Any]:
    result = []
    for item in plan.placements or []:
        if entity_type == "teacher":
            if (item.teacherName or "") != name:
                continue
        elif (item.className or "") != name:
            continue
        item_day = item.dayOfWeek
        if item_day is None and item.day:
            item_day = parsing._parse_weekday(item.day)
        if item_day != day:
            continue
        item_start = item.startUnit or 0
        item_end = item_start + (item.span or 1) - 1
        if item_end < start or end < item_start:
            continue
        result.append(item)
    result.sort(key=lambda value: (
        value.startUnit or 0,
        value.className or "",
        value.courseName or "",
    ))
    return result


def _format_entity_answer(
    entity_type: str,
    name: str,
    label: str,
    matches: list[Any],
    wants_free: bool,
) -> str:
    if wants_free:
        heading = (
            f"{name} {label}：没有空，已排 {len(matches)} 条"
            if matches else f"{name} {label}：有空（没有课）。"
        )
    else:
        heading = (
            f"{name} {label}：有课（{len(matches)} 条）"
            if matches else f"{name} {label}：没有课。"
        )
    lines = [heading]
    for item in matches[:10]:
        day_name = item.day or parsing.FREE_BUSY_DAYS[item.dayOfWeek or 0]
        item_start = item.startUnit or 0
        item_span = item.span or 1
        item_end = item_start + item_span - 1
        period = (
            f"第{item_start}节" if item_start == item_end
            else f"第{item_start}-{item_end}节"
        )
        scope = (
            f"班级: {item.className or '-'}"
            if entity_type == "teacher"
            else f"教师: {item.teacherName or '-'}"
        )
        lines.append(
            f"- {day_name} {period} | {item.courseName or '-'} | {scope}"
        )
    if len(matches) > 10:
        lines.append(f"- 其余 {len(matches) - 10} 条未列出")
    return "\n".join(lines)
