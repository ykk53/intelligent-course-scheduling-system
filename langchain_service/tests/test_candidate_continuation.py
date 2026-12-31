import json
import unittest
from unittest.mock import patch
from uuid import uuid4
from langchain_core.messages import AIMessage
from pydantic import ValidationError
from agent_runtime.v3_models import AvailableSlotsArguments
from agent_runtime.v3_runtime import invoke
from agent_runtime.tool_payload import ModelToolPayloads
from test_runtime_v3 import request, call, submit, Model, Backend


SCOPE={'semester_code':'2038-2039-1','source':'saved','class_name':'验收241','course_name':'课程'}


class JointBackend(Backend):
    async def runtime_tool(self,name,args,ref,timeout):
        self.calls.append((name,args))
        if name=='read_timetable':
            return {'status':'ok','source_ref':'source:real','source_version':'v1','scope':SCOPE,'evidence_refs':['ev:read'],
                    'facts':{'placements':[{'row_ref':'row:theory','course_id':1,'task_type':'theory'}, {'row_ref':'row:lab','course_id':2,'task_type':'experimental_practical'}],
                             'reply_facts':[{'fact_ref':'fact:11111111-1111-4111-8111-111111111111','kind':'course_block','text':'课程的现状','evidence_refs':['ev:read']}]}}
        return {'status':'ok','source_ref':'source:real','source_version':'v1','scope':SCOPE,'evidence_refs':['ev:slots'],
                'facts':{'joint':True,'options':[{'moves':[{'row_ref':'row:theory','target_day':2,'target_start':1},{'row_ref':'row:lab','target_day':2,'target_start':2}]}],
                         'reply_facts':[{'fact_ref':'fact:22222222-2222-4222-8222-222222222222','kind':'available_slot','text':'备选1：理论和实验联合通过核验','evidence_refs':['ev:slots']}]}}


class CandidateContinuationTests(unittest.IsolatedAsyncioTestCase):
    def context(self,narrative=False):
        value={'evidence_refs':['ev:context'],'query_task':SCOPE,'task_selection':{'scope':SCOPE,'task_type':'both'},
               'task_memory':{'version':1,'active_task':{'scope':SCOPE,'task_type':'both','goal':'两部分一起移到白天','phase':'search_slots'}}}
        if narrative:value['response_policy']='grounded_narrative_v1'
        return value

    def test_group_schema_supports_daytime_but_has_no_execution_fields(self):
        body={'source_ref':'source:real','row_ref':'row:theory','row_refs':['row:theory','row:lab'],'required_part':'daytime'}
        self.assertEqual('daytime',AvailableSlotsArguments.model_validate(body).required_part)
        for key,value in [('confirmed',True),('row_refs',['a','b','c']),('required_part','day'),('row_refs',[1,2])]:
            with self.subTest(key=key), self.assertRaises(ValidationError):AvailableSlotsArguments.model_validate({**body,key:value})

    async def test_joint_observed_rows_are_forwarded_together_and_no_execution_tool_runs(self):
        backend=JointBackend()
        model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1','course_name':'课程','class_name':'验收241'})]),
                    AIMessage(content='',tool_calls=[call('find_available_slots',{'source_ref':'source:real','row_ref':'row:theory','row_refs':['row:theory','row:lab'],'required_part':'daytime'},2)]),
                    submit(evidence_refs=['ev:slots']))
        result=await invoke(request(input='可以',runtime_context=self.context()),model=model,backend=backend)
        self.assertEqual('answer',result['status'])
        self.assertEqual(['read_timetable','find_available_slots'],[name for name,_ in backend.calls])
        self.assertEqual(['row:theory','row:lab'],backend.calls[-1][1]['row_refs'])
        self.assertEqual('daytime',backend.calls[-1][1]['required_part'])

    async def test_forged_secondary_row_never_reaches_native_search(self):
        backend=JointBackend()
        model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1'})]),
                    AIMessage(content='',tool_calls=[call('find_available_slots',{'source_ref':'source:real','row_ref':'row:theory','row_refs':['row:theory','row:forged'],'required_part':'daytime'},2)]),
                    submit(status='partial',evidence_refs=['ev:read']))
        await invoke(request(input='可以',runtime_context=self.context()),model=model,backend=backend)
        self.assertEqual(['read_timetable'],[name for name,_ in backend.calls])

    async def test_capacity_reduces_unused_tool_schemas_before_closing_the_needed_search(self):
        def estimate(messages,definitions):
            names={item['function']['name'] for item in definitions}
            return 17000 if any(message.type=='tool' for message in messages) and 'compare_timetables' in names else 9000
        for context in [self.context(),{'evidence_refs':['ev:context']}]:
            backend=JointBackend()
            model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1'})]),
                        AIMessage(content='',tool_calls=[call('find_available_slots',{'source_ref':'source:real','row_ref':'row:theory','row_refs':['row:theory','row:lab'],'required_part':'daytime'},2)]),
                        submit(evidence_refs=['ev:slots']))
            with patch('agent_runtime.v3_runtime.estimated_input_tokens',side_effect=estimate):
                result=await invoke(request(input='你倒是给我备选',runtime_context=context),model=model,backend=backend)
            self.assertEqual('answer',result['status'])
            self.assertEqual(2,len(backend.calls))
            self.assertFalse(any('本轮取证已关闭' in str(message.content) for messages in model.inputs for message in messages))

    async def test_one_early_promise_is_returned_to_actual_search_instead_of_ending_turn(self):
        backend=JointBackend();read_fact='fact:11111111-1111-4111-8111-111111111111';slot_fact='fact:22222222-2222-4222-8222-222222222222'
        model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1'})]),
                    submit(status='partial',reply={'text':'{{'+read_fact+'}}。下一步我来查备选。','next_step':'none'}),
                    AIMessage(content='',tool_calls=[call('find_available_slots',{'source_ref':'source:real','row_ref':'row:theory','row_refs':['row:theory','row:lab'],'required_part':'daytime'},3)]),
                    submit(status='answer',reply={'text':'{{'+slot_fact+'}}','next_step':'choose_slot'}))
        result=await invoke(request(input='可以',runtime_context=self.context(True)),model=model,backend=backend)
        self.assertEqual('answer',result['status'])
        self.assertEqual('choose_slot',result['reply']['next_step'])
        self.assertEqual(2,len(backend.calls))

    def test_narrow_course_projection_keeps_both_types_but_does_not_duplicate_daily_statistics(self):
        native={'source_ref':'source:a','scope':SCOPE,'facts':{'analysis':{'dailyLoads':[{'day':1,'classPeriodCount':3}]},'read_coverage':{'rows_complete':True},
                    'placements':[{'row_ref':'row:theory','course_id':1,'task_type':'theory'}, {'row_ref':'row:lab','course_id':2,'task_type':'experimental_practical'}],
                    'reply_facts':[{'kind':'course_block','text':'现状','row_ref':'row:theory'},{'kind':'daily_totals','text':'每天课时'},{'kind':'task_choice','text':'选择类型'}]}}
        projected=ModelToolPayloads().project(native,tool='read_timetable')['facts']
        self.assertNotIn('analysis',projected)
        self.assertNotIn('每天课时',json.dumps(projected,ensure_ascii=False))
        self.assertIn('row:lab',json.dumps(projected))
        self.assertIn('选择类型',json.dumps(projected,ensure_ascii=False))
        self.assertIn('analysis',native['facts'])
