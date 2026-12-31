"""Tools for validating and applying lesson changes."""

import json

from langchain_core.tools import tool

from backend_client import get_backend_client
from tools._async_bridge import run_async


def day_period_to_timeslot_id(day_of_week: int, period_number: int, lesson_id: int) -> int:
    """Resolve the actual database ID within the lesson's saved timetable rules."""
    if not 1 <= day_of_week <= 5 or not 1 <= period_number <= 18 or lesson_id <= 0:
        raise ValueError("请提供有效课节编号、星期 1–5 和节次 1–18")
    return run_async(get_backend_client().resolve_timeslot(lesson_id, day_of_week, period_number))


@tool
def validate_lesson_swap(
    lesson_id: int,
    target_day: int,
    target_period: int,
) -> str:
    """检查将某门课程调整到新的星期几和节次是否有效。

        在应用课表变更之前，请务必使用此功能进行检查。
        参数：
        lesson_id：要调整的课程ID。
        target_day：目标星期几。1=周一，2=周二，3=周三，4=周四，5=周五。
        target_period：目标开始节次，从1到18，且必须满足该课表保存时的节次规则。
    """
    client = get_backend_client()
    try:
        timeslot_id = day_period_to_timeslot_id(target_day, target_period, lesson_id)
        result = run_async(client.check_swap(lesson_id, timeslot_id))
    except Exception as exc:
        return "验证失败: 请检查课节、目标时间或后端连接。"

    if result.valid:
        payload = {
            "valid": True,
            "message": "该调课操作通过了硬约束检查，可以继续请求用户确认。",
            "lesson_id": lesson_id,
            "target_timeslot_id": timeslot_id,
        }
    else:
        payload = {
            "valid": False,
            "message": "该调课操作违反约束，不能直接执行。",
            "violations": result.violations,
        }
    return json.dumps(payload, ensure_ascii=False)


def describe_schedule_tool() -> str:
    return "Use validate_lesson_swap and apply_lesson_change when the user wants to modify a lesson."


@tool
def find_alternative_slots(
    lesson_id: int,
    target_day: int = 0,
    target_period: int = 0,
    limit: int = 3,
) -> str:
    """在调课冲突时查找可用的备选时段。

    当 validate_lesson_swap 或 apply_lesson_change 返回硬约束冲突时使用。
    参数：
    lesson_id：要调整的课程ID。
    target_day：原本想改到的星期几，1=周一..5=周五，0 表示未指定。
    target_period：原本想改到的开始节次，0 表示未指定。
    limit：最多返回几个备选，1-5。
    """
    client = get_backend_client()
    try:
        result = run_async(client.find_alternatives(lesson_id, target_day, target_period, limit))
    except Exception as exc:
        return f"查询备选时段失败: {exc}"
    lines = []
    if result.violations:
        lines.append("目标时段不可用：" + "、".join(result.violations))
    if not result.alternatives:
        lines.append("没有找到可用的备选时段。")
        return "\n".join(lines)
    lines.append("可用备选时段：")
    for index, slot in enumerate(result.alternatives, 1):
        lines.append(f"{index}. {slot.label}（{slot.reason}） | timeslotId={slot.timeslotId}")
    lines.append("回复“用第N个方案”即可继续确认。")
    return "\n".join(lines)
@tool
def apply_lesson_change(
    lesson_id: int = 0,
    target_day: int = 0,
    target_period: int = 0,
    natural_request: str = "",
    semester_code: str = "",
    confirmed: bool = False,
    action_json: str = "",
) -> str:
    """Prepare a lesson-change preview. Final execution requires the user's UI confirmation.

    Args:
        lesson_id: Lesson ID to move. Use this when the lesson was already identified.
        target_day: Target day of week. 1=Mon, 2=Tue, 3=Wed, 4=Thu, 5=Fri.
        target_period: Target start period, from 1 to 18, subject to the lesson's saved timetable rules.
        natural_request: Original Chinese change request, such as "把软工241周五下午的数据结构课改到周三上午一二节".
        semester_code: Semester code used with natural_request.
        confirmed: Legacy argument. True is rejected; the model cannot grant execution permission.
        action_json: Legacy argument. Cannot execute a change through this tool.
    """
    client = get_backend_client()
    if confirmed:
        return "模型工具不能执行最终调课。请使用预览返回的动作编号，在当前会话中点击确认执行。"
    if natural_request and not confirmed:
        if not semester_code:
            return "调课预检查失败: 缺少学期编号。"
        try:
            result = run_async(client.preview_agent_lesson_change(natural_request, semester_code))
        except Exception as exc:
            return f"调课预检查失败: {exc}"
        return json.dumps(result, ensure_ascii=False)

    if not lesson_id or not target_day or not target_period:
        return "修改失败: 缺少 lesson_id、target_day 或 target_period。"

    if not confirmed:
        return "修改失败: 请先校验调课并取得用户明确确认。"
