import unittest
from copy import deepcopy
from langchain_core.messages import AIMessage
from agent_runtime.pagination import collect_timetable_pages
from agent_runtime.v3_runtime import invoke
from test_runtime_v3 import Model, Backend, request, call, submit


def page(cursor=0, total=26, version='version:a', source='source:real'):
    end = min(cursor + 12, total)
    return {'status': 'ok', 'source_ref': source, 'source_version': version,
            'scope': {'semester_code': '2038-2039-1', 'class_name': '验收241', 'source': 'latest_plan'},
            'evidence_refs': ['ev:page' + str(cursor)], 'truncated': end < total,
            'next_cursor': end if end < total else None,
            'facts': {'cursor': cursor, 'page_limit': 12, 'total_matching': total,
                      'read_coverage': {'statistics_complete': True},
                      'placements': [{'course_id': i + 1, 'row_ref': 'row:' + str(i)} for i in range(cursor, end)]}}


class PaginationTests(unittest.IsolatedAsyncioTestCase):
    async def test_scoped_26_rows_are_collected_without_restarting_first_page(self):
        calls = []
        async def fetch(args):
            calls.append(args)
            return page(args['cursor'])
        first = page()
        result = await collect_timetable_pages(first, {'cursor': 0}, fetch)
        self.assertEqual([12, 24], [x['cursor'] for x in calls])
        self.assertTrue(all(x['source_ref'] == 'source:real' for x in calls))
        self.assertEqual(26, len(result['facts']['placements']))
        self.assertTrue(result['facts']['read_coverage']['rows_complete'])
        self.assertFalse(result['truncated'])
        self.assertEqual(3, len(result['evidence_refs']))
        self.assertEqual(12, len(first['facts']['placements']))

    async def test_large_scope_stays_bounded_and_honestly_paginated(self):
        async def fetch(args): return page(args['cursor'], total=80)
        result = await collect_timetable_pages(page(total=80), {}, fetch)
        self.assertEqual(36, len(result['facts']['placements']))
        self.assertTrue(result['truncated'])
        self.assertEqual(36, result['next_cursor'])
        self.assertFalse(result['facts']['read_coverage']['rows_complete'])
        self.assertTrue(result['facts']['read_coverage']['statistics_complete'])

    async def test_whole_semester_is_not_automatically_expanded(self):
        first = page(); first['scope']['class_name'] = ''
        async def fetch(args): self.fail('Unscoped reads must remain bounded')
        self.assertIs(first, await collect_timetable_pages(first, {}, fetch))

    async def test_changed_source_or_version_or_cursor_never_mixes_pages(self):
        for field in ('source_version', 'source_ref', 'cursor', 'duplicate_row'):
            with self.subTest(field=field):
                async def fetch(args):
                    value = page(12)
                    if field in {'source_version', 'source_ref'}: value[field] = 'changed'
                    elif field == 'cursor': value['facts']['cursor'] = 0
                    else: value['facts']['placements'][0]['row_ref'] = 'row:0'
                    return value
                result = await collect_timetable_pages(page(), {}, fetch)
                self.assertEqual('stale', result['status'])
                self.assertEqual({}, result['facts'])
                self.assertEqual([], result['evidence_refs'])

    async def test_failed_page_does_not_replay_an_earlier_success(self):
        async def fetch(args): return {'status': 'unavailable', 'error': {'code': 'timeout'}}
        result = await collect_timetable_pages(page(), {}, fetch)
        self.assertEqual('unavailable', result['status'])
        self.assertNotIn('source_ref', result)

    async def test_shared_budget_exhaustion_preserves_explicit_remaining_cursor(self):
        async def fetch(args): return None
        result = await collect_timetable_pages(page(), {}, fetch)
        self.assertTrue(result['truncated'])
        self.assertEqual(12, result['next_cursor'])
        self.assertFalse(result['facts']['read_coverage']['rows_complete'])

    async def test_runtime_accounts_for_each_real_page_without_extra_model_rounds(self):
        class Native(Backend):
            async def runtime_tool(self, name, args, ref, timeout):
                self.calls.append((name, deepcopy(args)))
                return page(args.get('cursor', 0))
        backend = Native()
        model = Model(AIMessage(content='', tool_calls=[call('read_timetable', {'semester_code': '2038-2039-1', 'class_name': '验收241'})]),
                      submit(evidence_refs=['ev:page0', 'ev:page12', 'ev:page24']))
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual('answer', result['status'])
        self.assertEqual(3, result['usage']['tool_calls'])
        self.assertEqual(2, result['usage']['model_calls'])
        self.assertEqual([0, 12, 24], [args['cursor'] for _, args in backend.calls])

    async def test_runtime_stops_at_shared_tool_budget(self):
        class Native(Backend):
            async def runtime_tool(self, name, args, ref, timeout):
                self.calls.append((name, deepcopy(args)))
                return page(args.get('cursor', 0))
        backend = Native()
        model = Model(AIMessage(content='', tool_calls=[call('read_timetable', {'semester_code': '2038-2039-1', 'class_name': '验收241'})]),
                      submit(status='partial', evidence_refs=['ev:page0']))
        result = await invoke(request(budget={'model_calls': 6, 'tool_calls': 1}), model=model, backend=backend)
        self.assertEqual(1, result['usage']['tool_calls'])
        self.assertEqual(1, len(backend.calls))
