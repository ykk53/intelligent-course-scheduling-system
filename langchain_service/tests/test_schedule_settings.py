"""Deterministic time-slot contract tests; no backend or LLM calls."""
import asyncio
import sys
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock, Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from backend_client import BackendClient, BackendError
from tools import schedule_tool


class ScheduleSettingsTests(unittest.TestCase):
    def setUp(self):
        self.client = Mock()
        self.client.resolve_timeslot = AsyncMock(return_value=987)
        self.client.check_swap = AsyncMock(return_value=SimpleNamespace(valid=True))
        self.client.force_update_lesson = AsyncMock(return_value=SimpleNamespace(
            dayOfWeek=3, startUnit=18, lessonId=11, courseName="测试课程", teacherName="测试教师"))
        self.patch = patch.object(schedule_tool, "get_backend_client", return_value=self.client)
        self.patch.start()
        self.addCleanup(self.patch.stop)

    def test_lookup_uses_actual_id_instead_of_twelve_period_formula(self):
        self.assertEqual(987, schedule_tool.day_period_to_timeslot_id(3, 18, 11))
        self.client.resolve_timeslot.assert_awaited_once_with(11, 3, 18)

    def test_lookup_rejects_invalid_input_without_backend_call(self):
        for day, period, lesson in [(0, 1, 11), (6, 1, 11), (1, 19, 11), (1, 1, 0)]:
            with self.subTest(day=day, period=period, lesson=lesson), self.assertRaises(ValueError):
                schedule_tool.day_period_to_timeslot_id(day, period, lesson)
        self.client.resolve_timeslot.assert_not_called()

    def test_validation_sends_resolved_id_to_backend(self):
        answer = schedule_tool.validate_lesson_swap.func(11, 3, 18)
        self.assertIn('"valid": true', answer)
        self.client.check_swap.assert_awaited_once_with(11, 987)
        self.client.force_update_lesson.assert_not_called()

    def test_validation_requires_only_lesson_and_time(self):
        answer = schedule_tool.validate_lesson_swap.func(11, 3, 18)
        self.assertIn('"valid": true', answer)
        self.client.check_swap.assert_awaited_once_with(11, 987)
        self.client.force_update_lesson.assert_not_called()

    def test_failed_lookup_never_checks_or_writes_wrong_slot(self):
        self.client.resolve_timeslot.side_effect = BackendError(4002, "invalid slot")
        answer = schedule_tool.validate_lesson_swap.func(11, 3, 18)
        self.assertIn("验证失败", answer)
        self.client.check_swap.assert_not_called()
        self.client.force_update_lesson.assert_not_called()

    def test_transport_error_does_not_expose_internal_url(self):
        self.client.resolve_timeslot.side_effect = RuntimeError("internal-sensitive-url")
        answer = schedule_tool.validate_lesson_swap.func(11, 3, 18)
        self.assertNotIn("internal-sensitive-url", answer)

    def test_apply_requires_explicit_confirmation(self):
        answer = schedule_tool.apply_lesson_change.func(lesson_id=11, target_day=3, target_period=18)
        self.assertIn("确认", answer)
        self.client.resolve_timeslot.assert_not_called()
        self.client.force_update_lesson.assert_not_called()

    def test_model_confirmation_cannot_bypass_server_owned_preview(self):
        answer = schedule_tool.apply_lesson_change.func(lesson_id=11, target_day=3, target_period=18, confirmed=True)
        self.assertIn('动作编号', answer)
        self.client.force_update_lesson.assert_not_called()
        self.client.resolve_timeslot.assert_not_called()


class BackendTimeslotContractTests(unittest.IsolatedAsyncioTestCase):
    async def test_lookup_uses_existing_authenticated_request_wrapper(self):
        client = BackendClient()
        client._request = AsyncMock(return_value={"id": 987, "dayOfWeek": 3, "periodNumber": 18})
        self.assertEqual(987, await client.resolve_timeslot(11, 3, 18))
        client._request.assert_awaited_once_with("GET", "/schedule/timeslot", params={"lessonId": 11, "dayOfWeek": 3, "periodNumber": 18})

    async def test_missing_id_is_not_treated_as_success(self):
        client = BackendClient()
        client._request = AsyncMock(return_value={})
        with self.assertRaises(BackendError):
            await client.resolve_timeslot(11, 3, 18)


class ModifyLessonHttpRouteTests(unittest.IsolatedAsyncioTestCase):
    async def test_day_period_request_resolves_with_lesson_id_and_does_not_apply(self):
        from routers import tool_router
        from schemas import ModifyLessonRequest
        client = Mock()
        client.resolve_timeslot = AsyncMock(return_value=987)
        client.check_swap = AsyncMock(return_value=SimpleNamespace(valid=True))
        client.force_update_lesson = AsyncMock()
        with patch.object(tool_router, "get_backend_client", return_value=client):
            result = await tool_router.modify_lesson(ModifyLessonRequest(
                lesson_id=11, target_day=3, target_period=18, apply=False))
        self.assertTrue(result.success)
        client.resolve_timeslot.assert_awaited_once_with(11, 3, 18)
        client.check_swap.assert_awaited_once_with(11, 987)
        client.force_update_lesson.assert_not_called()

    async def test_disallowed_period_returns_failure_before_writing(self):
        from routers import tool_router
        from schemas import ModifyLessonRequest
        client = Mock()
        client.resolve_timeslot = AsyncMock(side_effect=BackendError(4002, "invalid slot"))
        client.check_swap = AsyncMock()
        client.force_update_lesson = AsyncMock()
        with patch.object(tool_router, "get_backend_client", return_value=client):
            result = await tool_router.modify_lesson(ModifyLessonRequest(
                lesson_id=11, target_day=3, target_period=18))
        self.assertFalse(result.success)
        client.check_swap.assert_not_called()
        client.force_update_lesson.assert_not_called()

    def test_modify_request_needs_no_room(self):
        from schemas import ModifyLessonRequest
        request = ModifyLessonRequest(lesson_id=11, target_day=3, target_period=18)
        self.assertNotIn("target_room_id", request.model_dump())
        self.assertFalse(request.apply)


if __name__ == "__main__":
    unittest.main()
