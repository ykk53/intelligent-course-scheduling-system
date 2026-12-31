"""Results responsibilities extracted from the agent entry point."""
from typing import Any
from tools import AGENT_TOOLS


def _agent_result(
    output: str,
    tool_calls: list[str],
    state_update: dict[str, Any],
    action: str | None = None,
    pending_action: dict[str, Any] | None = None,
) -> dict[str, Any]:
    result = {
        "output": output,
        "tool_calls": tool_calls,
        "state_update": state_update,
        "metadata": {
            "semester_code": state_update["semester_code"],
            "task_id": state_update["task_id"],
            "last_lesson_id": state_update["last_lesson_id"],
        },
        "need_user_reply": bool(state_update["pending_intent"]),
        "action": action or ("ask_user" if state_update["pending_intent"] else ("call_backend" if tool_calls else "show_result")),
    }
    if pending_action:
        result["pendingAction"] = pending_action
        result["pending_action"] = pending_action
    return result


def _invoke_tool(tool_name: str, args: dict[str, Any]) -> str:
    for tool in AGENT_TOOLS:
        if tool.name == tool_name:
            return tool.invoke(args)
    return f"查询失败: 未找到工具 {tool_name}。"
