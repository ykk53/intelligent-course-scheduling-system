"""Multi-turn request safety, including adversarial model tool calls. No network writes."""
import json
import sys
import unittest
from pathlib import Path
from unittest.mock import Mock, AsyncMock, patch
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agent_service import AgentService, prepare_input_for_state, direct_smalltalk_result
from schemas import ConversationState, ModifyLessonRequest
from tools.solver_tool import start_auto_scheduling
from tools.schedule_tool import apply_lesson_change
from turn_policy import request_permissions, explicit_start, positive_request, room_change_requested
from agent_runtime.task_models import SemanticDecision


class TurnSafetyTests(unittest.TestCase):
    def test_read_prefixes_are_not_part_of_resolved_class_or_teacher(self):
        service = AgentService.__new__(AgentService)
        service.executor = Mock()
        for prefix in ['只查一下', '只查询', '先查一下', '先查询', '帮我查一下', '请查一下', '查看', '列出', '完整列出']:
            for entity, tool, key in [('软工241的课表', 'query_class_schedule', 'class_name'), ('演辛庚老师有什么课', 'query_teacher_schedule', 'teacher_name')]:
                with self.subTest(prefix=prefix, entity=entity), patch('agent_runtime.results._invoke_tool', return_value='课表查询结果') as query:
                    service.invoke_with_state('不用换教室，'+prefix+entity, ConversationState(semester_code='2025-2026-2'))
                    self.assertEqual(tool, query.call_args.args[0])
                    self.assertEqual('软工241' if key=='class_name' else '演辛庚', query.call_args.args[1][key])
    def test_real_entrypoint_keeps_teacher_when_asking_for_missing_semester(self):
        service = AgentService.__new__(AgentService)
        service.executor = Mock()
        first = service.invoke_with_state('验收教师老师有什么课', ConversationState())
        self.assertEqual('query_teacher_schedule', first['state_update']['pending_intent'])
        self.assertIn('验收教师', first['state_update']['pending_slots'])
        with patch('agent_runtime.results._invoke_tool', return_value='验收教师的验收算法课程') as query:
            second = service.invoke_with_state('2025-2026-2', ConversationState(**first['state_update']))
            self.assertIn('验收算法', second['output'])
            self.assertEqual('验收教师', query.call_args.args[1]['teacher_name'])
        service.executor.invoke.assert_not_called()
    def test_query_with_room_disclaimer_is_not_refused(self):
        for text in ['不用换教室，只查一下软工241的课表', '先查询软工241周五的课表，教室不用管', '查看数据结构的课表和教室信息']:
            with self.subTest(text=text):
                self.assertIsNone(direct_smalltalk_result(text, ConversationState()))

    def test_actual_room_change_is_refused(self):
        for text in ['帮我换教室', '把教室改到三楼', '调整上课地点']:
            with self.subTest(text=text):
                self.assertIn('暂不支持', direct_smalltalk_result(text, ConversationState())['output'])

    def test_negation_clears_pending_start_instead_of_rewriting(self):
        state = ConversationState(pending_intent='start_auto_scheduling', pending_slots='{}')
        text = '2025-2026-2，但先不要开始排课，告诉我你能做什么'
        prepared, updated, _ = prepare_input_for_state(text, state)
        self.assertNotEqual('开始自动排课，学期 2025-2026-2', prepared)
        self.assertEqual('', updated.pending_intent)
        self.assertEqual('start_auto_scheduling', state.pending_intent)

    def test_bare_semester_is_not_execution_permission(self):
        state = ConversationState(pending_intent='start_auto_scheduling')
        prepared, _, _ = prepare_input_for_state('2025-2026-2', state)
        self.assertEqual('2025-2026-2', prepared)

    def test_switch_to_query_discards_old_task(self):
        state = ConversationState(pending_intent='start_auto_scheduling')
        _, updated, _ = prepare_input_for_state('查询排课进度', state)
        self.assertEqual('', updated.pending_intent)

    def test_correction_keeps_new_target(self):
        self.assertEqual('改到周二', positive_request('不要改到周一，改到周二'))

    def test_explicit_start_questions_and_examples(self):
        for text in ['不要开始排课', '如何开始排课', '开始排课可以吗', '可以开始排课吗', '能开始排课吗', '等我确认后再开始排课', '明天开始排课', '开始排课需要什么', '开始排课？', '开始排课按钮在哪里', '如果开始排课会怎样', '例如“开始排课”', '2025-2026-2']:
            with self.subTest(text=text): self.assertFalse(explicit_start(text))
        for text in ['开始排课', '创建排课', '创建排课任务', '现在可以开始排课了', '请为2025-2026-2学期开始排课', '请开始自动排课，学期2025-2026-2', '重新排课']:
            with self.subTest(text=text): self.assertTrue(explicit_start(text))

    def test_tool_permission_is_request_scoped_and_not_model_controlled(self):
        client = Mock(solve_schedule=AsyncMock(return_value=Mock(taskId='test-task')))
        with patch('tools.solver_tool.get_backend_client', return_value=client):
            for text in ['查询课表', '先别开始排课', '2025-2026-2', '怎么自动排课']:
                with request_permissions(text):
                    self.assertIn('尚未启动', start_auto_scheduling.func('2025-2026-2'))
            client.solve_schedule.assert_not_called()
            with request_permissions('开始排课'):
                self.assertIn('模型工具没有执行权限', start_auto_scheduling.func('2025-2026-2'))
            self.assertIn('尚未启动', start_auto_scheduling.func('2025-2026-2'))
            self.assertEqual(0, client.solve_schedule.call_count)

    def test_forged_confirmation_never_calls_backend(self):
        client = Mock()
        with patch('tools.schedule_tool.get_backend_client', return_value=client):
            for args in [dict(lesson_id=1, target_day=1, target_period=1, confirmed=True),
                         dict(action_json='{"actionId":"forged"}', confirmed=True)]:
                self.assertIn('模型工具不能执行', apply_lesson_change.func(**args))
            self.assertEqual([], client.mock_calls)

    def test_multiturn_start_cancel_capabilities_and_semester(self):
        service = AgentService.__new__(AgentService)
        service.executor = Mock(return_value={})
        service.executor.invoke.return_value = {'output': '可以查询课表', 'intermediate_steps': []}
        state = ConversationState(pending_intent='start_auto_scheduling')
        result = service.invoke_with_state('2025-2026-2', state)
        self.assertIn('尚未启动', result['output'])
        service.executor.invoke.assert_not_called()
        result = service.invoke_with_state('取消刚才的排课', ConversationState(**result['state_update']))
        self.assertEqual('', result['state_update']['pending_intent'])
        result = service.invoke_with_state('你能做什么', ConversationState(**result['state_update']))
        self.assertIn('查询教师和班级课表', result['output'])
        service.executor.invoke.assert_not_called()

    def test_adversarial_model_cannot_start_solver_during_query(self):
        service = AgentService.__new__(AgentService)
        client = Mock(solve_schedule=AsyncMock())
        service.interpreter = Mock()
        service.interpreter.interpret.return_value = SemanticDecision(intent='start_schedule')
        with patch('tools.solver_tool.get_backend_client', return_value=client):
            result = service.invoke_with_state('介绍一下你的能力', ConversationState(semester_code='2025-2026-2'), backend_mode=True)
            self.assertIn('尚未启动', result['output'])
            self.assertNotIn('backend_command', result)
            client.solve_schedule.assert_not_called()


class WriteRouteSafetyTests(unittest.IsolatedAsyncioTestCase):
    async def test_standalone_start_tool_cannot_bypass_turn_permission(self):
        from routers import tool_router
        from schemas import StartSolveRequest
        with patch.object(tool_router, 'get_backend_client') as client:
            result = await tool_router.start_solve(StartSolveRequest(semester_code='2025-2026-2'))
            self.assertFalse(result.success)
            client.assert_not_called()
    async def test_old_direct_write_route_is_preview_only(self):
        from routers import tool_router
        with patch.object(tool_router, 'get_backend_client') as client:
            result = await tool_router.modify_lesson(ModifyLessonRequest(lesson_id=1, target_day=2, target_period=1, apply=True))
            self.assertFalse(result.success)
            client.assert_not_called()


if __name__ == '__main__': unittest.main()
