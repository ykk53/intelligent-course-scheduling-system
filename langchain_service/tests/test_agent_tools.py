"""Intent-routing checks for the LangChain scheduling agent.

Run with:
    python tests/test_agent_tools.py

By default this file runs deterministic keyword checks that do not require an
LLM or Java backend. Set RUN_AGENT_SMOKE=1 to also invoke the real agent.
"""

import os
import sys
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT))


@dataclass
class Case:
    text: str
    expected: str | None


CASES = [
    Case("张老师有什么课，学期是2025-2026-2", "query_teacher_schedule"),
    Case("软件工程1班的课表，2025-2026-2", "query_class_schedule"),
    Case("有哪些数学课，学期2025-2026-2", "search_courses"),
    Case("开始排课，学期2025-2026-2", "start_auto_scheduling"),
    Case("排课怎么样了，任务ID是abc123", "check_scheduling_progress"),
    Case("把lessonId 12调到周三第三节", "validate_lesson_swap"),
    Case("确认执行刚才的调课，lessonId 12到周三第三节", "apply_lesson_change"),
    Case("你好", None),
]


def heuristic_route(text: str) -> str | None:
    if any(word in text for word in ["确认执行", "应用", "确认修改"]):
        return "apply_lesson_change"
    if any(word in text for word in ["调到", "调课", "换时间"]):
        return "validate_lesson_swap"
    if any(word in text for word in ["进度", "怎么样", "任务ID", "结果"]):
        return "check_scheduling_progress"
    if any(word in text for word in ["开始排课", "自动排课", "重新排课"]):
        return "start_auto_scheduling"
    if any(word in text for word in ["哪些", "搜索", "课程", "数学课"]):
        return "search_courses"
    if "班" in text and "课表" in text:
        return "query_class_schedule"
    if "老师" in text and any(word in text for word in ["课", "课表"]):
        return "query_teacher_schedule"
    return None


def run_heuristic_tests() -> bool:
    passed = 0
    for case in CASES:
        actual = heuristic_route(case.text)
        ok = actual == case.expected
        passed += int(ok)
        status = "PASS" if ok else "FAIL"
        print(f"[{status}] {case.text} -> {actual}, expected={case.expected}")
    print(f"heuristic accuracy: {passed}/{len(CASES)} = {passed / len(CASES):.0%}")
    return passed == len(CASES)


def run_agent_smoke() -> bool:
    if os.getenv("RUN_AGENT_SMOKE") != "1":
        print("agent smoke skipped; set RUN_AGENT_SMOKE=1 to enable")
        return True

    from agent_service import get_agent_service

    service = get_agent_service()
    ok = True
    for case in CASES:
        result = service.invoke_with_trace(case.text)
        output = result["output"]
        tools = result["tool_calls"]
        if not output:
            ok = False
        if case.expected and case.expected not in tools:
            ok = False
        print(f"[AGENT] {case.text} -> tools={tools}, output={output[:80]!r}")
    return ok


def run_memory_tests() -> bool:
    from agent_service import direct_course_query_result, prepare_input_for_state
    from schemas import ConversationState

    first_input = "演辛庚老师有什么课"
    first = direct_course_query_result(first_input, ConversationState(), False)
    if not first:
        print("[FAIL] memory first turn did not create pending state")
        return False

    state = ConversationState(**first["state_update"])
    prepared, updated_state, prefilled = prepare_input_for_state("2025-2026-2", state)
    ok = (
        first["state_update"]["pending_intent"] == "query_teacher_schedule"
        and "演辛庚" in first["state_update"]["pending_slots"]
        and prepared == "2025-2026-2 演辛庚老师有什么课"
        and updated_state.semester_code == "2025-2026-2"
        and prefilled
    )
    status = "PASS" if ok else "FAIL"
    print(f"[{status}] memory teacher query completion -> {prepared}")
    return ok


if __name__ == "__main__":
    success = run_heuristic_tests() and run_memory_tests() and run_agent_smoke()
    raise SystemExit(0 if success else 1)
