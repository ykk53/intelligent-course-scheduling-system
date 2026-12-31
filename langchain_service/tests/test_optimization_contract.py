import unittest
from unittest.mock import patch
from langchain_core.messages import AIMessage
from pydantic import ValidationError
from agent_runtime.v3_models import TOOL_ARGUMENTS, READ_TOOLS, PREPARATION_TOOLS, NATIVE_TOOLS
from agent_runtime.v3_runtime import tool_definitions, DESCRIPTIONS, invoke
from test_runtime_v3 import Backend, Model, call, request, submit


class OptimizationContractTests(unittest.TestCase):
    def test_scope_read_requires_explicit_mode(self):
        scope = TOOL_ARGUMENTS['read_optimization_scope']
        target = {'semester_code': '2027-2028-1', 'class_name': '甲班'}
        with self.assertRaises(ValidationError):
            scope.model_validate(target)
        self.assertEqual(scope.model_validate({**target, 'mode': 'BALANCE'}).mode, 'BALANCE')

    def test_metadata_tools_are_not_declared_read_only_or_confirmation_tools(self):
        self.assertTrue(PREPARATION_TOOLS.isdisjoint(READ_TOOLS))
        self.assertEqual(NATIVE_TOOLS, READ_TOOLS | PREPARATION_TOOLS)
        self.assertNotIn('confirm_schedule_optimization', NATIVE_TOOLS)
        for name in PREPARATION_TOOLS:
            self.assertIn(name, DESCRIPTIONS)

    def test_model_cannot_send_positions_or_confirmation_or_weights(self):
        body = {'semester_code': '2027-2028-1', 'class_name': '甲班', 'mode': 'INSERT', 'requested_course_ids': [1]}
        model = TOOL_ARGUMENTS['prepare_schedule_optimization']
        self.assertEqual(model.model_validate(body).mode, 'INSERT')
        for key, value in [('confirmed', True), ('placements', []), ('weights', {}), ('workbench', {}), ('actor_id', 1)]:
            with self.subTest(key=key), self.assertRaises(ValidationError):
                model.model_validate({**body, key: value})

    def test_strict_revision_candidate_and_limits(self):
        model = TOOL_ARGUMENTS['select_schedule_optimization']
        body = {'semester_code': '2027-2028-1', 'preparation_id': 'a' * 36, 'revision': 2, 'candidate_id': 'b' * 16, 'candidate_hash': 'c' * 64}
        self.assertEqual(model.model_validate(body).revision, 2)
        for key, value in [('revision', '2'), ('candidate_hash', 'bad'), ('confirmed', True)]:
            with self.subTest(key=key), self.assertRaises(ValidationError):
                model.model_validate({**body, key: value})
        with self.assertRaises(ValidationError):
            TOOL_ARGUMENTS['prepare_schedule_optimization'].model_validate({'semester_code': '2027-2028-1', 'class_name': '甲班', 'mode': 'BALANCE', 'max_moves': 25})

    def test_capability_whitelist_keeps_disabled_tools_out_of_model(self):
        definitions = tool_definitions({'read_timetable'}, narrative=True)
        names = {item['function']['name'] for item in definitions}
        self.assertFalse(PREPARATION_TOOLS & names)
        enabled = tool_definitions({'prepare_schedule_optimization'}, narrative=True)
        self.assertIn('prepare_schedule_optimization', {item['function']['name'] for item in enabled})


class OptimizationContinuationTests(unittest.IsolatedAsyncioTestCase):
    scope = {'semester_code': '2027-2028-1', 'class_name': '计算机（师范）241'}
    fact_ref = 'fact:11111111-1111-4111-8111-111111111111'
    context = {
        'response_policy': 'grounded_narrative_v1',
        'evidence_refs': ['ev:context'],
        'capabilities': {'tools': ['read_optimization_scope', 'prepare_schedule_optimization']},
    }

    def scope_backend(self, next_insertion, *, next_balance=None):
        class ScopeBackend(Backend):
            async def runtime_tool(backend, name, args, ref, timeout):
                backend.calls.append((name, args, ref))
                is_scope = name == 'read_optimization_scope'
                kind = 'optimization_status'
                if is_scope:
                    kind = 'optimization_task_choice' if next_insertion in {'choose_tasks', 'over_limit'} else 'optimization_scope'
                fact = {'fact_ref': self.fact_ref, 'kind': kind, 'text': '待排范围已核对', 'evidence_refs': ['ev:scope']}
                facts = {'reply_facts': [fact]}
                if is_scope:
                    facts['insertion_next'] = next_insertion
                    facts['mode'] = args['mode']
                    facts['optimization_next'] = next_balance
                return {'status': 'ok', 'evidence_refs': ['ev:scope'], 'facts': facts}
        return ScopeBackend()

    def scope_call(self, mode='INSERT'):
        return AIMessage(content='', tool_calls=[call('read_optimization_scope', {**self.scope, 'mode': mode})])

    def prepare_call(self, count, number=2):
        return AIMessage(content='', tool_calls=[call('prepare_schedule_optimization', {
            **self.scope, 'mode': 'INSERT', 'requested_course_ids': list(range(1, count + 1)),
        }, number)])

    def scope_submission(self):
        return submit(reply={'text': '{{' + self.fact_ref + '}}', 'next_step': 'none'})

    async def test_native_limit_and_quantity_only_choice_stop_after_one_scope_read(self):
        for next_insertion, status, query in (
            ('over_limit', 'clarify', '把计算机（师范）241 的待排课程补进课表'),
            ('choose_tasks', 'clarify', '只把计算机（师范）241 中 3 门待排课程补进课表，最多补 3 门'),
            ('empty', 'answer', '把计算机（师范）241 的待排课程补进课表'),
        ):
            with self.subTest(next_insertion=next_insertion):
                backend = self.scope_backend(next_insertion)
                result = await invoke(request(input=query, runtime_context=self.context),
                                      model=Model(self.scope_call()), backend=backend)
                self.assertEqual(status, result['status'])
                self.assertEqual('choose_optimization_tasks' if status == 'clarify' else 'none', result['reply']['next_step'])
                self.assertEqual([self.fact_ref], result['reply']['fact_refs'])
                self.assertEqual(['read_optimization_scope'], [name for name, *_ in backend.calls])
                self.assertEqual(1, result['usage']['model_calls'])

    async def test_out_of_contract_ids_are_reported_once_without_backend_preparation(self):
        backend = self.scope_backend(None)
        model = Model(self.scope_call(), self.prepare_call(21))
        result = await invoke(request(runtime_context=self.context), model=model, backend=backend)
        self.assertEqual('partial', result['status'])
        self.assertIn('超出单次补入上限', result['reply']['text'])
        self.assertEqual(['read_optimization_scope'], [name for name, *_ in backend.calls])
        self.assertEqual(2, result['usage']['model_calls'])

    async def test_scope_only_answer_is_reprompted_and_cannot_claim_preparation(self):
        for prepares in (True, False):
            with self.subTest(prepares=prepares):
                backend = self.scope_backend('prepare')
                continuation = [self.prepare_call(20, 3)] if prepares else []
                model = Model(self.scope_call(), self.scope_submission(), *continuation, self.scope_submission())
                result = await invoke(request(runtime_context=self.context), model=model, backend=backend)
                expected_calls = ['read_optimization_scope', 'prepare_schedule_optimization'] if prepares else ['read_optimization_scope']
                self.assertEqual(expected_calls, [name for name, *_ in backend.calls])
                self.assertEqual('answer' if prepares else 'partial', result['status'])

    async def test_invalid_task_selection_during_balance_retries_in_same_mode(self):
        mistaken_reply = submit(status='clarify', reply={
            'text': '{{' + self.fact_ref + '}}', 'next_step': 'choose_optimization_tasks',
        })
        prepare_balance = AIMessage(content='', tool_calls=[call('prepare_schedule_optimization', {
            **self.scope, 'mode': 'BALANCE', 'requested_course_ids': [],
        }, 3)])
        for prepares in (True, False):
            with self.subTest(prepares=prepares):
                backend = self.scope_backend(None, next_balance='prepare')
                continuation = [prepare_balance, self.scope_submission()] if prepares else [mistaken_reply]
                result = await invoke(request(input='把已有课程分匀', runtime_context=self.context),
                                      model=Model(self.scope_call('BALANCE'), mistaken_reply, *continuation),
                                      backend=backend)
                self.assertEqual('none', result['reply']['next_step'])
                self.assertEqual('answer' if prepares else 'partial', result['status'])
                self.assertEqual(['BALANCE'] * (2 if prepares else 1),
                                 [args['mode'] for _, args, _ in backend.calls])
                if not prepares:
                    self.assertIn('未取得均衡计算的提交结果', result['reply']['text'])

    async def test_explicit_mode_change_can_start_new_task_when_user_says_regenerate(self):
        context = {**self.context, 'optimization_task': {'preparation_id': 'a' * 36, 'mode': 'BALANCE'},
                   'capabilities': {'can_prepare_optimization': True, 'tools': [
                       'read_optimization_scope', 'prepare_schedule_optimization', 'revise_schedule_optimization',
                   ]}}
        backend = self.scope_backend('named')
        result = await invoke(request(input='改成先给操作系统腾位，重新生成方案', runtime_context=context),
                              model=Model(self.scope_call(), self.prepare_call(1), self.scope_submission()),
                              backend=backend)
        self.assertEqual('answer', result['status'])
        self.assertEqual([('read_optimization_scope', 'INSERT'), ('prepare_schedule_optimization', 'INSERT')],
                         [(name, args['mode']) for name, args, _ in backend.calls])

    async def test_scope_read_keeps_revision_available_when_full_tool_menu_exceeds_capacity(self):
        scope = {'semester_code': '2027-2028-1', 'class_name': '甲班', 'mode': 'BALANCE'}
        revision = {**scope, 'preparation_id': 'a' * 36, 'revision': 1}
        model = Model(
            AIMessage(content='', tool_calls=[call('read_optimization_scope', scope)]),
            AIMessage(content='', tool_calls=[call('revise_schedule_optimization', revision, 2)]),
            submit(evidence_refs=['ev:real']),
        )
        backend = Backend()

        def estimate(messages, definitions):
            names = {item['function']['name'] for item in definitions}
            if any(message.type == 'tool' for message in messages) and 'compare_timetables' in names:
                return 17000
            return 9000

        context = {'evidence_refs': ['ev:context'], 'capabilities': {'tools': [
            'read_optimization_scope', 'revise_schedule_optimization', 'compare_timetables',
        ]}}
        with patch('agent_runtime.v3_runtime.estimated_input_tokens', side_effect=estimate):
            result = await invoke(request(input='把刚才的方案改一下，不要排到晚上', runtime_context=context),
                                  model=model, backend=backend)
        self.assertEqual('answer', result['status'])
        self.assertEqual(['read_optimization_scope', 'revise_schedule_optimization'],
                         [name for name, *_ in backend.calls])

    async def test_revision_of_bound_preparation_reserves_fresh_scope_and_revision_tools(self):
        context = {'evidence_refs': ['ev:context'], 'optimization_task': {'preparation_id': 'a' * 36},
                   'capabilities': {'can_prepare_optimization': True, 'tools': [
                       'read_optimization_scope', 'revise_schedule_optimization', 'compare_timetables',
                   ]}}
        model = Model(self.scope_call('BALANCE'), submit(evidence_refs=['ev:real']))
        await invoke(request(input='请沿用刚才的任务，改动更少，不要安排晚上。先重新计算方案，不要执行。',
                             runtime_context=context), model=model, backend=Backend())
        names = {definition['function']['name'] for definition in model.definitions}
        self.assertIn('read_optimization_scope', names)
        self.assertIn('revise_schedule_optimization', names)
        self.assertNotIn('compare_timetables', names)


if __name__ == '__main__':
    unittest.main()
