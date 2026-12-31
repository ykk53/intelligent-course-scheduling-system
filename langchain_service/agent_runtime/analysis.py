"""Analysis responsibilities extracted from the agent entry point."""
from typing import Any
from schemas import ConversationState
from tools.course_query_tool import _format_entity_candidates, teacher_weekday_answer
from tools._async_bridge import run_async
from backend_client import get_backend_client
from agent_runtime import conversation
from agent_runtime import exclusions
from agent_runtime import parsing
from agent_runtime import results
from agent_runtime.task_models import TaskSlots


def direct_schedule_analysis_result(
    user_input: str,
    state: ConversationState,
    *,
    slots: TaskSlots | None = None,
) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    analysis_words = [
        "分析", "评估", "评价", "检查", "合理", "质量", "有没有问题", "有什么问题",
        "负载", "课时", "空档", "课多", "课少",
    ]
    if slots is None and not any(word in text for word in analysis_words):
        return None
    teacher_name = slots.teacher_name if slots is not None else parsing._extract_teacher_name(text)
    class_name = slots.class_name if slots is not None else parsing._extract_class_name(text)
    if slots is None and not teacher_name and not class_name and "排课" not in text and "课表" not in text:
        return None

    semester_code = (slots.semester_code if slots is not None else parsing._extract_semester_code(text)) or state.semester_code
    if not semester_code:
        output = "请提供学期编号，例如 2025-2026-2。"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "ask_user")

    client = get_backend_client()
    teacher_name, class_name, scope_error, scope_ask_user = _resolve_scope(
        client, semester_code, teacher_name, class_name
    )
    if scope_error:
        state_update = conversation.build_state_update(state, scope_error, [], False, user_input)
        return dict(results._agent_result(
            scope_error, [], state_update, "ask_user" if scope_ask_user else "show_result"
        ), success=scope_ask_user)
    try:
        analysis = run_async(client.get_schedule_analysis(
            semester_code, teacher_name or "", class_name or ""
        ))
    except Exception as exc:
        output = f"分析失败: {exc}"
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return dict(results._agent_result(output, [], state_update, "show_result"), success=False)

    if analysis is None or analysis.itemCount == 0:
        output = (
            analysis.message
            if analysis is not None and analysis.message
            else "该学期还没有可分析的已发布排课方案。"
        )
        state_update = conversation.build_state_update(state, output, [], False, user_input)
        return results._agent_result(output, [], state_update, "show_result")

    excluded_summary = exclusions._fetch_exclusion_summary(client, semester_code)
    output = _format_schedule_analysis(
        analysis, teacher_name, class_name, excluded_summary=excluded_summary)
    state_update = conversation.build_state_update(state, output, ["analyze_schedule"], False, user_input)
    return results._agent_result(output, ["analyze_schedule"], state_update, "show_result")


def _format_schedule_analysis(
    analysis,
    teacher_name: str,
    class_name: str,
    plan_label: str | None = None,
    excluded_summary: str | None = None,
) -> str:
    scope = " / ".join(name for name in [teacher_name, class_name] if name) or "整学期"
    header = plan_label or analysis.planName or "最新方案"
    lines = [
        f"{scope} 排课质量分析（{header}，{analysis.itemCount} 条班级记录）",
    ]
    if excluded_summary:
        lines.append(excluded_summary)
    if teacher_name and analysis.topTeachers:
        top_teacher = analysis.topTeachers[0]
        lines.append(
            f"教师负载：{top_teacher.weeklyPeriods} 节/周；"
            f"上课 {top_teacher.daysWithClasses} 天；单日最高 {top_teacher.maxDailyPeriods} 节"
        )
    if class_name and analysis.topClasses:
        top_class = analysis.topClasses[0]
        lines.append(
            f"班级负载：{top_class.weeklyPeriods} 节/周；"
            f"单日最高 {top_class.maxDailyPeriods} 节；空档 {top_class.gapCount} 节；"
            f"周五下午 {top_class.fridayAfternoonCount} 节"
        )
    if not teacher_name and not class_name:
        lines.append(
            f"规模：{analysis.teacherCount} 位教师、{analysis.classCount} 个班级、{analysis.courseCount} 门课程"
        )
        lines.append(
            f"时段：上午 {analysis.morningPeriods} 节 / 下午 {analysis.afternoonPeriods} 节 / 晚上 {analysis.eveningPeriods} 节"
        )
        if analysis.topTeachers:
            top_teacher = analysis.topTeachers[0]
            lines.append(
                f"教师负载：最高 {top_teacher.weeklyPeriods} 节/周（{top_teacher.teacherName}），"
                f"单日最高 {top_teacher.maxDailyPeriods} 节"
            )
        if analysis.topClasses:
            top_class = analysis.topClasses[0]
            lines.append(
                f"班级负载：最高 {top_class.weeklyPeriods} 节/周（{top_class.className}），"
                f"单日最高 {top_class.maxDailyPeriods} 节；周五下午 {analysis.fridayAfternoonCount} 节"
            )
    elif teacher_name and not class_name:
        lines.append(f"周五下午：{analysis.fridayAfternoonCount} 节")
    lines.append(
        f"冲突：教师时间冲突 {analysis.teacherOverlapCount} 处；"
        f"班级时间重叠 {analysis.classOverlapCount} 处"
    )
    if analysis.classOverlapCount:
        lines.append("说明：当前方案规则允许课程重叠，班级时间重叠属于软约束。")
    if analysis.issues:
        lines.append("主要问题：")
        lines.extend(f"- {issue}" for issue in analysis.issues)
    if analysis.classOverlapExamples:
        lines.append("班级重叠示例：")
        lines.extend(f"- {example}" for example in analysis.classOverlapExamples[:3])
    return "\n".join(lines)


def _resolve_scope(
    client,
    semester_code: str,
    teacher_name: str,
    class_name: str,
) -> tuple[str, str, str | None, bool]:
    try:
        if teacher_name:
            resolution = run_async(client.resolve_entity("teacher", teacher_name, semester_code))
            if resolution.status == "ambiguous":
                return "", "", _format_entity_candidates("教师", teacher_name, resolution), True
            if resolution.status == "not_found" or not resolution.canonicalName:
                return "", "", f"未找到教师：{teacher_name}", False
            teacher_name = resolution.canonicalName
        if class_name:
            resolution = run_async(client.resolve_entity("class", class_name, semester_code))
            if resolution.status == "ambiguous":
                return "", "", _format_entity_candidates("班级", class_name, resolution), True
            if resolution.status == "not_found" or not resolution.canonicalName:
                return "", "", f"未找到班级：{class_name}", False
            class_name = resolution.canonicalName
    except Exception as exc:
        return "", "", f"分析失败: {exc}", False
    return teacher_name, class_name, None, False


def direct_friday_afternoon_policy_result(
    user_input: str,
    state: ConversationState,
) -> dict[str, Any] | None:
    text = (user_input or "").strip()
    if "周五下午" not in text:
        return None
    if not any(word in text for word in ["为什么", "不能", "不排", "禁排", "规定"]):
        return None
    semester_code = parsing._extract_semester_code(text) or state.semester_code
    if not semester_code:
        return None
    try:
        analysis = run_async(get_backend_client().get_schedule_analysis(semester_code))
    except Exception:
        return None
    if analysis is None or analysis.itemCount == 0:
        return None
    if analysis.fridayAfternoonCount > 0:
        output = (
            f"当前 {semester_code} 方案（{analysis.planName or '最新方案'}）里，"
            f"周五下午实际排了 {analysis.fridayAfternoonCount} 节班级课，"
            "系统并没有硬性禁止周五下午排课。\n\n"
            "是否能排取决于该方案保存时的节次规则；当前方案允许在周五下午排课。"
            "如果学校有“周五下午不排课”的规定，需要把规定文档接入知识库后再结合条款回答。"
        )
    else:
        output = (
            f"当前 {semester_code} 方案里周五下午没有排课，但这不等于系统硬性禁排；"
            "是否有这条规定，需要看学校文件或该方案保存的节次规则。"
        )
    state_update = conversation.build_state_update(state, output, ["query_schedule_rule"], False, user_input)
    return results._agent_result(output, ["query_schedule_rule"], state_update, "show_result")
