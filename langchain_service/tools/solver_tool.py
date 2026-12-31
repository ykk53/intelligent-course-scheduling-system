"""Tools for interacting with the Timefold solver."""

from langchain_core.tools import tool

from backend_client import get_backend_client
from schemas import ScheduleTaskVO
from tools._async_bridge import run_async
from turn_policy import scheduling_start_allowed


@tool
def start_auto_scheduling(semester_code: str) -> str:
    """说明某学期的启动请求；模型工具不执行求解写入，须通过已登录的 Java 聊天入口。
        参数：
        semester_code：学期代码，例如“2025-2026-2”。
    """
    if not scheduling_start_allowed():
        return "尚未启动排课。请用户明确发出“开始排课”指令；查询、讨论和补充学期不能启动排课。"
    return "已识别明确的启动请求，但模型工具没有执行权限。请通过已登录应用的排课助手启动，由 Java 校验当前用户权限后执行。尚未启动排课。"


@tool
def check_scheduling_progress(task_id: str) -> str:
    """Check progress for a scheduling task.

    Args:
        task_id: Task ID returned by start_auto_scheduling.
    """
    client = get_backend_client()
    try:
        result = run_async(client.get_task_result(task_id))
    except Exception as exc:
        return f"查询失败: {exc}"

    return format_task_progress(result)


def format_task_progress(result: ScheduleTaskVO) -> str:
    status_text = {
        "pending": "等待中",
        "running": "运行中",
        "completed": "已完成",
        "failed": "失败",
    }
    status = status_text.get(result.status, result.status or "未知")

    if result.status == "completed":
        placements = result.placements or []
        day_names = {1: "周一", 2: "周二", 3: "周三", 4: "周四", 5: "周五"}
        lines = [f"排课状态: {status}（共 {len(placements)} 条排课结果）"]
        for placement in sorted(placements, key=lambda item: (item.dayOfWeek or 0, item.startUnit or 0)):
            day = day_names.get(placement.dayOfWeek, f"周{placement.dayOfWeek}")
            period = (
                f"第{placement.startUnit}-{placement.startUnit + placement.spanUnits - 1}节"
                if placement.startUnit and placement.spanUnits
                else "-"
            )
            course = placement.courseName or "-"
            teacher = placement.teacherName or "-"
            lines.append(f"  {day} {period} | {course} | {teacher}")
        return "\n".join(lines)

    if result.status == "failed":
        return f"排课状态: 失败\n错误信息: {result.errorMessage or '未知错误'}"
    if result.status == "running":
        return f"排课状态: 运行中\n进度: {result.progress if result.progress is not None else '计算中'}"
    return f"排课状态: {status}"


def describe_solver_tool() -> str:
    return "Use start_auto_scheduling and check_scheduling_progress for solver operations."

