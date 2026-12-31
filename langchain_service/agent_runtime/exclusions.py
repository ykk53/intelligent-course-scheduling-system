"""Exclusions responsibilities extracted from the agent entry point."""
from typing import Any
from schemas import ConversationState
from tools._async_bridge import run_async
from backend_client import get_backend_client
from agent_runtime import conversation
from agent_runtime import parsing
from agent_runtime import results


def direct_exclusion_result(user_input: str, state: ConversationState) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    intent = parsing._exclusion_intent(text)
    if not intent:
        return None
    semester_code = parsing._extract_semester_code(text) or state.semester_code
    if not semester_code:
        output = "请提供学期编号，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    client = get_backend_client()
    try:
        settings = run_async(client.get_schedule_exclusions(semester_code))
    except Exception as exc:
        output = f"查询排除课程失败: {exc}"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return dict(results._agent_result(output, [], state_update, "show_result"), success=False)

    if intent == "list":
        if "恢复" in text:
            output = (
                "排除设置是只读查询，助手不能直接恢复课程；"
                "请到“排课设置 → 排除课程”中操作。自动排除（集中实践）不能恢复。"
                + _format_excluded_courses(semester_code, settings, "手动")
            )
        else:
            output = _format_excluded_courses(semester_code, settings, text)
    else:
        output = _explain_exclusions(semester_code, settings, text)
    state_update = conversation.build_state_update(state, output, ["query_schedule_exclusions"], False, user_input)
    return results._agent_result(
        output, ["query_schedule_exclusions"], state_update, "show_result"
    )


def _format_excluded_courses(semester_code: str, settings, text: str) -> str:
    courses = settings.courses or []
    manual = [item for item in courses if item.excluded and not item.automatic]
    automatic = [item for item in courses if item.excluded and item.automatic]
    manual_only = "手动" in text and "自动" not in text
    automatic_only = "自动" in text and "手动" not in text
    lines = [
        f"{semester_code} 共排除 {len(manual) + len(automatic)} 门课程"
        f"（手动 {len(manual)} / 自动 {len(automatic)}；自动为集中实践）。"
    ]
    if not automatic_only:
        lines.extend(["", f"手动排除（{len(manual)} 门）："])
        if manual:
            lines.extend(f"- {_excluded_course_line(item)}" for item in manual)
        else:
            lines.append("- 无")
    if not manual_only:
        lines.extend(["", f"系统自动排除（集中实践，{len(automatic)} 门）："])
        if automatic:
            lines.extend(f"- {_excluded_course_line(item)}" for item in automatic[:15])
            if len(automatic) > 15:
                lines.append(f"- 其余 {len(automatic) - 15} 门未列出")
        else:
            lines.append("- 无")
    lines.extend([
        "",
        "排除设置是只读查询；恢复手动排除的课程请在“排课设置 → 排除课程”中操作。",
    ])
    return "\n".join(lines)


def _explain_exclusions(semester_code: str, settings, text: str) -> str:
    courses = settings.courses or []
    names = sorted(
        {item.courseName for item in courses if item.courseName},
        key=len,
        reverse=True,
    )
    matched_name = next((name for name in names if name in text), "")
    if not matched_name:
        return "请说明具体课程名称，例如“GIS开发大赛实训为什么没排？”"

    records = [item for item in courses if item.courseName == matched_name]
    teacher_hint = parsing._extract_teacher_name(text)
    if teacher_hint:
        records = [item for item in records if teacher_hint in (item.teacher or "")]
    else:
        mentioned_teacher = next(
            (item.teacher for item in records if item.teacher and item.teacher in text), "")
        if mentioned_teacher:
            records = [item for item in records if item.teacher == mentioned_teacher]
    class_hint = parsing._extract_class_name(text)
    if class_hint:
        filtered = [item for item in records if class_hint in (item.classGroup or "")]
        if filtered:
            records = filtered

    if not records:
        return f"没有找到课程“{matched_name}”在当前学期的教学任务。"

    plan = None
    try:
        plan = run_async(get_backend_client().get_plan_schedule(semester_code))
    except Exception:
        plan = None

    excluded = [item for item in records if item.excluded]
    active = [item for item in records if not item.excluded]
    lines: list[str] = []
    if len(records) <= 4:
        lines.append(f"“{matched_name}”共有 {len(records)} 条教学任务记录：")
        for index, item in enumerate(records, 1):
            lines.append(_exclusion_record_line(index, item, plan))
    else:
        if excluded:
            lines.append(
                f"“{matched_name}”共有 {len(records)} 条教学任务记录，"
                f"其中 {len(excluded)} 条已排除：")
            for item in excluded[:6]:
                reason = "系统自动排除（集中实践）" if item.automatic else "已手动排除，可在设置页恢复"
                lines.append(
                    f"- 教师: {item.teacher or '-'} | 班级: {_classes_text(item.classGroup) or '-'}："
                    + reason)
            if len(excluded) > 6:
                lines.append(f"- 其余 {len(excluded) - 6} 条已排除记录未列出")
            if active:
                lines.append(f"其余 {len(active)} 条教学任务未被排除。")
        else:
            lines.append(f"“{matched_name}”共有 {len(records)} 条教学任务记录，均未被排除。")
        if active:
            teachers = sorted({item.teacher for item in active if item.teacher})
            if teachers:
                lines.append("涉及教师：" + "、".join(teachers[:8]))
            matches = _plan_matches_for_records(plan, active)
            if matches:
                suffix = "等" if len(matches) > 6 else ""
                lines.append("当前方案中已有安排：" + "；".join(matches[:6]) + suffix + "。")
            else:
                lines.append("当前方案没有它们的记录，可能是教学任务未分配或数据未同步。")
    lines.extend(["", "以上为只读查询；恢复手动排除的课程请在设置页操作。"])
    return "\n".join(lines)


def _exclusion_record_line(index: int, item, plan) -> str:
    scope = (
        f"教师: {item.teacher or '-'} | 班级: {_classes_text(item.classGroup) or '-'}"
        + (f" | 教学班: {item.teachingClass}" if item.teachingClass else "")
    )
    if item.automatic:
        return f"{index}. {scope}：系统自动排除（集中实践课程），不进入每周课表。"
    if item.excluded:
        return (
            f"{index}. {scope}：已手动排除，不参与每周排课；"
            "可在“排课设置 → 排除课程”中恢复。")
    matches = _plan_matches_for_course(plan, item)
    if matches:
        return (
            f"{index}. {scope}：未被排除；当前方案中已有安排："
            + "；".join(matches[:3]) + "。")
    return (
        f"{index}. {scope}：未被排除；当前方案没有它的记录，"
        "可能是教学任务未分配或数据未同步。")


def _plan_matches_for_records(plan, records) -> list[str]:
    matches: list[str] = []
    for item in records:
        for match in _plan_matches_for_course(plan, item):
            if match not in matches:
                matches.append(match)
    return matches


def _excluded_course_line(course) -> str:
    scope = f"教师: {course.teacher or '-'} | 班级: {_classes_text(course.classGroup) or '-'}"
    if course.teachingClass:
        scope += f" | 教学班: {course.teachingClass}"
    return f"【{course.courseName or '-'}】{scope}"


def _classes_text(value: str | None) -> str:
    raw = (value or "").replace("；", ";").replace("，", ";").replace(",", ";")
    return "、".join(part.strip() for part in raw.split(";") if part.strip())


def _plan_matches_for_course(plan, course) -> list[str]:
    if plan is None or not plan.placements:
        return []
    class_names = set(_classes_text(course.classGroup).split("、")) if course.classGroup else set()
    matches = []
    for item in plan.placements:
        if (item.courseName or "") != (course.courseName or ""):
            continue
        if course.teacher and item.teacherName and course.teacher != item.teacherName:
            continue
        if class_names and item.className and item.className not in class_names:
            continue
        start = item.startUnit or 0
        span = item.span or 1
        end = start + span - 1
        period = f"第{start}节" if end == start else f"第{start}-{end}节"
        matches.append(f"{item.day or '-'} {period}（{item.className or '-'}）")
    return matches


def _exclusion_summary(settings) -> str:
    courses = settings.courses or []
    manual = sum(1 for item in courses if item.excluded and not item.automatic)
    automatic = sum(1 for item in courses if item.excluded and item.automatic)
    return (
        f"排除课程：{manual + automatic} 门"
        f"（手动 {manual} / 自动 {automatic}，自动为集中实践）"
    )


def _fetch_exclusion_summary(client, semester_code: str) -> str | None:
    try:
        settings = run_async(client.get_schedule_exclusions(semester_code))
    except Exception:
        return None
    return _exclusion_summary(settings)
