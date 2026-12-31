"""Analysis must use evidence-checked slots without parsing generated prose again."""
import unittest
from types import SimpleNamespace as N
from unittest.mock import AsyncMock, Mock, patch

from agent_service import AgentService
from agent_runtime.dispatch import execute_read
from agent_runtime.task_models import SemanticDecision, TaskFrame, TaskSlots
from schemas import ConversationState, ScheduleAnalysisVO, ClassLoadVO

SEMESTER = '2038-2039-1'


class AnalysisScopeTests(unittest.TestCase):
    def client(self, name):
        client = Mock()
        client.resolve_entity = AsyncMock(side_effect=lambda kind, value, semester: N(
            status='resolved' if value == name else 'not_found',
            canonicalName=name if value == name else '', candidates=[]))
        client.get_schedule_analysis = AsyncMock(return_value=ScheduleAnalysisVO(
            itemCount=2, planName='验收方案', topClasses=[ClassLoadVO(
                className=name, weeklyPeriods=4, maxDailyPeriods=2)]))
        return client

    def run_with_client(self, service, prompt, client, state=None):
        with patch('agent_runtime.analysis.get_backend_client', return_value=client), \
                patch('agent_runtime.drafts.get_backend_client', return_value=client), \
                patch('agent_runtime.exclusions._fetch_exclusion_summary', return_value=None):
            return service.invoke_with_state(prompt, state or ConversationState(semester_code=SEMESTER))

    def service(self, name='地信221', intent='analysis', **extra):
        service = AgentService()
        service.interpreter = Mock()
        service.interpreter.interpret.return_value = SemanticDecision(
            intent=intent, slots=TaskSlots(class_name=name, **extra))
        return service

    def test_screenshot_and_colloquial_scopes_use_semantics(self):
        for prompt in ['你觉得当前地信221的课表合理吗', '分析一下当前地信221的课表',
                       '你认为地信221的课表有没有问题', '帮我评估一下地信221的课表质量',
                       '地信221的课表合理吗', '评估地信221的课表', '检查一下地信221的课表']:
            with self.subTest(prompt=prompt):
                client = self.client('地信221')
                service = self.service()
                result = self.run_with_client(service, prompt, client)
                service.interpreter.interpret.assert_called_once()
                self.assertEqual('analysis', result['routing']['intent'])
                self.assertEqual('semantic_model', result['routing']['source'])
                self.assertEqual('completed', result['routing']['phase'])
                self.assertEqual('地信221', result['state_update']['task']['slots']['class_name'])
                client.resolve_entity.assert_awaited_once_with('class', '地信221', SEMESTER)
                client.get_schedule_analysis.assert_awaited_once_with(SEMESTER, '', '地信221')
                self.assertIn('班级负载：4 节/周', result['output'])

    def test_typed_long_or_prefix_like_class_names_are_preserved(self):
        for name in ['地理信息科学本科221班', '分析技术221班', '查看工程221班']:
            with self.subTest(name=name):
                client = self.client(name)
                slots = TaskSlots(semester_code=SEMESTER, class_name=name)
                with patch('agent_runtime.analysis.get_backend_client', return_value=client), \
                        patch('agent_runtime.exclusions._fetch_exclusion_summary', return_value=None):
                    result = execute_read(TaskFrame(intent='analysis', slots=slots),
                                          ConversationState(semester_code=SEMESTER), '请评价这个班', '')
                client.resolve_entity.assert_awaited_once_with('class', name, SEMESTER)
                client.get_schedule_analysis.assert_awaited_once_with(SEMESTER, '', name)
                self.assertIn(name, result['output'])

    def test_draft_analysis_preserves_typed_scope_and_slot(self):
        name = '地理信息科学本科221班'
        service = self.service(name, intent='draft_analysis', draft_slot=2)
        client = self.client(name)
        result = self.run_with_client(service, '你觉得方案2中地理信息科学本科221班的课表合理吗', client)
        service.interpreter.interpret.assert_called_once()
        self.assertEqual('completed', result['routing']['phase'])
        client.get_schedule_analysis.assert_awaited_once_with(SEMESTER, '', name, draft_slot=2)

    def test_missing_semester_completion_keeps_exact_class(self):
        client = self.client('地信221')
        service = self.service()
        first = self.run_with_client(service, '你觉得当前地信221的课表合理吗', client, ConversationState())
        self.assertEqual(['semester_code'], first['state_update']['task']['missing_slots'])
        client.resolve_entity.assert_not_awaited()
        second = self.run_with_client(service, SEMESTER, client, ConversationState(**first['state_update']))
        self.assertEqual('completed', second['routing']['phase'])
        client.get_schedule_analysis.assert_awaited_once_with(SEMESTER, '', '地信221')

    def test_unknown_class_is_failed_without_global_analysis(self):
        client = self.client('另一个班221')
        result = self.run_with_client(self.service(), '地信221的课表合理吗', client)
        self.assertEqual('failed', result['routing']['phase'])
        self.assertEqual('未找到班级：地信221', result['output'])
        client.get_schedule_analysis.assert_not_awaited()

    def test_ambiguous_class_asks_before_reading_analysis(self):
        client = self.client('地信221')
        client.resolve_entity.return_value = None
        client.resolve_entity.side_effect = lambda *args: N(status='ambiguous', canonicalName='',
            candidates=[N(name='地信221甲班', gradeYear=None), N(name='地信221乙班', gradeYear=None)])
        result = self.run_with_client(self.service(), '地信221的课表合理吗', client)
        self.assertEqual('collecting', result['routing']['phase'])
        self.assertTrue(result['need_user_reply'])
        client.get_schedule_analysis.assert_not_awaited()

    def test_parser_failure_does_not_query_garbled_class(self):
        client = self.client('地信221')
        service = self.service()
        service.interpreter.interpret.side_effect = ValueError('unavailable')
        result = self.run_with_client(service, '你觉得当前地信221的课表合理吗', client)
        self.assertEqual('failed', result['routing']['phase'])
        client.resolve_entity.assert_not_awaited()
        client.get_schedule_analysis.assert_not_awaited()

    def test_explicit_new_analysis_replaces_old_polluted_scope(self):
        state = ConversationState(semester_code=SEMESTER, task=TaskFrame(
            intent='analysis', phase='completed', slots=TaskSlots(class_name='你觉得当前地信221')))
        client = self.client('地信221')
        result = self.run_with_client(self.service(), '你觉得当前地信221的课表合理吗', client, state)
        self.assertEqual('地信221', result['state_update']['task']['slots']['class_name'])
        self.assertEqual('completed', result['routing']['phase'])
        client.resolve_entity.assert_awaited_once_with('class', '地信221', SEMESTER)


if __name__ == '__main__':
    unittest.main()
