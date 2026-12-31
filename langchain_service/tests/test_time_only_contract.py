"""Time-only cross-service contracts; no live backend or LLM required."""
import sys
import unittest
from pathlib import Path
from unittest.mock import AsyncMock

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from backend_client import BackendClient
from schemas import (
    ConversationState,
    CourseVO,
    HistoricalTimetableEntryVO,
    LessonAssignmentVO,
    ScheduleRunRequest,
    ScheduleTaskVO,
)
from tools import schedule_tool
from tools.solver_tool import format_task_progress
from tools.course_query_tool import _format_combined_results, _format_course_results, _format_schedule


class ClientContractTests(unittest.IsolatedAsyncioTestCase):
    async def test_preview_payload_requires_no_room_and_does_not_update(self):
        client = BackendClient()
        client._request = AsyncMock(return_value={"valid": True})
        self.assertTrue((await client.check_swap(11, 987)).valid)
        client._request.assert_awaited_once_with("POST", "/schedule/check-swap", json={"lessonId": 11, "targetTimeslotId": 987})

    async def test_update_payload_and_result_contain_no_room(self):
        client = BackendClient()
        client._request = AsyncMock(return_value={"lessonId": 11, "timeslotId": 987, "roomId": 4, "roomName": "旧地点"})
        lesson = await client.force_update_lesson(11, 987)
        client._request.assert_awaited_once_with("PUT", "/schedule/lessons/11", json={"timeslotId": 987})
        self.assertNotIn("roomId", lesson.model_dump())
        self.assertNotIn("roomName", lesson.model_dump())

    async def test_run_uses_time_only_request(self):
        client = BackendClient()
        client._request = AsyncMock(return_value={"taskId": "91"})
        await client.run_smart_schedule(ScheduleRunRequest(semester="2025-2026-2"))
        self.assertNotIn("classrooms", client._request.call_args.kwargs["json"])


class ToolContractTests(unittest.TestCase):
    def test_tool_schemas_no_longer_request_room(self):
        self.assertNotIn("target_room_id", schedule_tool.validate_lesson_swap.args)
        self.assertNotIn("target_room_id", schedule_tool.apply_lesson_change.args)
        self.assertIn("confirmed", schedule_tool.apply_lesson_change.args)

    def test_room_only_request_cannot_start_a_lesson_change(self):
        from agent_service import direct_smalltalk_result
        result = direct_smalltalk_result("把这节课换教室", ConversationState())
        self.assertIn("暂不支持", result["output"])
        self.assertEqual([], result["tool_calls"])
        self.assertNotIn("pendingAction", result)

    def test_old_result_remains_readable_and_formats_without_room_column(self):
        lesson = LessonAssignmentVO(lessonId=11, courseName="测试课程", teacherName="测试教师",
            dayOfWeek=3, startUnit=18, spanUnits=1, roomId=4, roomName="旧地点")
        self.assertNotIn("旧地点", _format_schedule([lesson]))
        self.assertNotIn("旧地点", format_task_progress(ScheduleTaskVO(status="completed", placements=[lesson])))
        self.assertIn("lessonId=11", _format_schedule([lesson]))

    def test_course_reply_omits_deleted_location_field(self):
        course = CourseVO(
            id=1, name="测试课程", teacher="测试教师", semesterCode="2025-2026-2",
            classGroups=["测试班"], duration=32, weeks="1-16周", location="unknown",
        )
        self.assertNotIn("地点", _format_course_results([course]))
        self.assertNotIn("unknown", _format_course_results([course]))

        history = HistoricalTimetableEntryVO(
            classGroup="测试班", courseName="历史课程", teacherName="历史教师", weeksText="1-16",
            dayOfWeek=1, startUnit=1, spanUnits=2, location="A101",
        )
        combined = _format_combined_results([], [history], "2024-2025-2")
        self.assertNotIn("地点", combined)
        self.assertNotIn("A101", combined)


if __name__ == "__main__":
    unittest.main()
