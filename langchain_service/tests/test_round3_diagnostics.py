from secrets import token_hex
import json,time,unittest
from concurrent.futures import ThreadPoolExecutor
from types import SimpleNamespace as N
from unittest.mock import Mock,AsyncMock,patch
from agent_service import AgentService
from schemas import ConversationState
from agent_runtime.tracing import request_trace,span,backend_fact
from tools._async_bridge import run_async
from backend_client import BackendClient

class DiagnosticsTests(unittest.TestCase):
    def test_concurrent_requests_have_independent_trace_ids_and_no_prompt_content(self):
        def run(_):return AgentService().invoke_with_state('你好',ConversationState())['trace']
        with ThreadPoolExecutor(2) as pool:traces=list(pool.map(run,range(2)))
        self.assertNotEqual(traces[0]['trace_id'],traces[1]['trace_id'])
        self.assertTrue(all(item['stages'][0]['stage']=='agent_turn' for item in traces))
        self.assertNotIn('你好',json.dumps(traces,ensure_ascii=False))
    def test_error_stage_records_type_without_exception_or_payload(self):
        with request_trace() as trace:
            with self.assertRaises(RuntimeError):
                with span('example'):raise RuntimeError('private-password-value')
            result=trace.snapshot({})
        self.assertEqual('failed',result['stages'][0]['status'])
        self.assertNotIn('private-password-value',json.dumps(result))
    def test_fact_observation_has_count_and_hash_without_raw_records(self):
        record={};backend_fact(record,{'records':[{'name':'private-course'}]})
        self.assertEqual(1,record['fact_count']);self.assertEqual(64,len(record['fact_hash']))
        self.assertNotIn('private-course',json.dumps(record))
    def test_async_backend_call_inherits_request_trace(self):
        client=BackendClient();client._token='unit-test-token';client._token_acquired_at=time.time()
        response=Mock();response.status_code=200;response.json.return_value={'code':0,'data':{'records':[{'name':'sensitive'}]}}
        http=Mock();http.request=AsyncMock(return_value=response)
        with patch.object(client,'_get_client',AsyncMock(return_value=http)),request_trace() as trace:
            run_async(client._request('GET','/courses'))
            observed=trace.snapshot({})
        self.assertEqual('backend_read',observed['stages'][0]['stage'])
        self.assertEqual(1,observed['stages'][0]['fact_count'])
        self.assertNotIn('unit-test-token',json.dumps(observed));self.assertNotIn('sensitive',json.dumps(observed))
    def test_concurrent_async_reads_keep_independent_request_spans(self):
        import asyncio
        client=BackendClient();client._token='unit-token';client._token_acquired_at=time.time()
        async def reply(*args,**kwargs):
            await asyncio.sleep(0.01)
            response=Mock();response.status_code=200;response.json.return_value={'code':0,'data':{'records':[{'name':'private'}]}}
            return response
        http=Mock();http.request=AsyncMock(side_effect=reply)
        def run(_):
            with request_trace() as trace:
                run_async(client._request('GET','/courses'));return trace.snapshot({})
        with patch.object(client,'_get_client',AsyncMock(return_value=http)),ThreadPoolExecutor(2) as pool:observed=list(pool.map(run,range(2)))
        self.assertNotEqual(observed[0]['trace_id'],observed[1]['trace_id'])
        self.assertTrue(all(len(trace['stages'])==1 and trace['stages'][0]['fact_count']==1 for trace in observed))
    def test_trace_masks_credential_like_values_in_entity_parameters(self):
        api_key = "sk-" + token_hex(24)
        password = token_hex(16)
        with request_trace() as trace:
            result = trace.snapshot({
                "state_update": {"task": {"slots": {
                    "teacher_name": api_key,
                    "class_name": "password=" + password,
                }}},
            })
        payload = json.dumps(result)
        self.assertNotIn(api_key, payload)
        self.assertNotIn(password, payload)
    def test_trace_masks_jwt_shaped_values_in_entity_and_route(self):
        token=".".join(("eyJ" + token_hex(12), token_hex(16), token_hex(16)))
        with request_trace() as trace:
            with span('backend_read',route='/schedule/tasks/'+token):pass
            result=trace.snapshot({'state_update':{'task':{'slots':{'course_name':token}}}})
        self.assertNotIn(token,json.dumps(result));self.assertIn('[redacted]',json.dumps(result))
    def test_draft_analysis_uses_module_resolver_and_formatter(self):
        client=Mock();client.get_schedule_analysis=AsyncMock(return_value=N(itemCount=1,planName='验收方案'))
        with patch('agent_runtime.drafts.get_backend_client',return_value=client),patch('agent_runtime.analysis._resolve_scope',return_value=('','',None,False)),patch('agent_runtime.analysis._format_schedule_analysis',return_value='已核实方案分析') as formatter,patch('agent_runtime.exclusions._fetch_exclusion_summary',return_value=None):
            result=AgentService().invoke_with_state('分析方案1',ConversationState(semester_code='2038-2039-1'))
        self.assertEqual('completed',result['routing']['phase']);self.assertIn('已核实',result['output']);formatter.assert_called_once()

if __name__=='__main__':unittest.main()
