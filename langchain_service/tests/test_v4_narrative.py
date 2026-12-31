import unittest
from uuid import uuid4
from langchain_core.messages import AIMessage
from agent_runtime.v3_runtime import invoke,tool_definitions
from test_runtime_v3 import request,call,submit,Model,Backend
from agent_runtime.grounded_reply import sanitize_reply

class NarrativeRuntimeTest(unittest.IsolatedAsyncioTestCase):
    def fact(self,kind="identity_question"):
        return {"fact_ref":"fact:"+str(uuid4()),"kind":kind,"text":"你说的是《算法》吗？","evidence_refs":["ev:real"]}
    async def test_identity_failure_returns_one_short_native_question_without_raw_guard_dump(self):
        fact=self.fact()
        class Native(Backend):
            async def runtime_tool(self,*args,**kwargs):
                self.calls.append(args)
                return {"status":"ambiguous","evidence_refs":["ev:real"],"facts":{"authority_reset":True,"reply_facts":[fact]}}
        reply={"text":"我先确认一下：{{"+fact['fact_ref']+"}}","fact_refs":[fact['fact_ref']],"next_step":"confirm_identity"}
        model=Model(AIMessage(content="",tool_calls=[call("resolve_entities",{"semester_code":"2038-2039-1","entity_type":"course","name":"算"})]),submit(status="clarify",reply=reply,evidence_refs=["ev:real"]))
        result=await invoke(request(runtime_context={"response_policy":"grounded_narrative_v1","evidence_refs":["ev:context"]}),model=model,backend=Native())
        self.assertEqual("clarify",result['status']);self.assertEqual('confirm_identity',result['reply']['next_step']);self.assertEqual(1,len(model.inputs))
        self.assertEqual('{{'+fact['fact_ref']+'}}',result['reply']['text'])
    async def test_unsupported_connective_is_filtered_without_another_model_or_business_read(self):
        fact=self.fact()
        wrong={"text":"已经调整完成，共99课时。{{"+fact['fact_ref']+"}}","fact_refs":[fact['fact_ref']],"next_step":"confirm_identity"}
        good={**wrong,"text":"我先确认一下：{{"+fact['fact_ref']+"}}"}
        model=Model(submit(status="clarify",reply=wrong,evidence_refs=["ev:real"]),submit(status="clarify",reply=good,evidence_refs=["ev:real"]))
        backend=Backend();result=await invoke(request(runtime_context={"response_policy":"grounded_narrative_v1","identity_guards":[{"entity_type":"course"}],"reply_facts":[fact],"evidence_refs":["ev:real"]}),model=model,backend=backend)
        self.assertEqual('{{'+fact['fact_ref']+'}}',result['reply']['text']);self.assertEqual(1,len(model.inputs));self.assertFalse(backend.calls)
        self.assertIn('native_clause_filter_applied',result['warnings'])
    async def test_yes_after_search_offer_is_in_context_and_native_evening_argument_is_preserved(self):
        fact=self.fact("availability")
        class Native(Backend):
            async def runtime_tool(self,name,args,ref,timeout):
                self.calls.append((name,args))
                if name=='read_timetable':return {"status":"ok","source_ref":"source:real","evidence_refs":["ev:real"],"facts":{"placements":[{"row_ref":"row:real","course_id":7}]}}
                return {"status":"empty","source_ref":"source:real","evidence_refs":["ev:real"],"facts":{"options":[],"reply_facts":[fact]}}
        model=Model(AIMessage(content="",tool_calls=[call("read_timetable",{"semester_code":"2038-2039-1","class_name":"验收241"})]),AIMessage(content="",tool_calls=[call("find_available_slots",{"source_ref":"source:real","row_ref":"row:real","required_part":"evening"},2)]),submit(status="partial",reply={"text":"{{"+fact['fact_ref']+"}}","fact_refs":[fact['fact_ref']],"next_step":"none"},evidence_refs=["ev:real"]))
        backend=Native();result=await invoke(request(input="是的",runtime_context={"response_policy":"grounded_narrative_v1","response_context":{"next_step":"search_slots","last_reply":"要我先找晚间时段吗？"},"pending_request":"把实验课移到晚上","evidence_refs":["ev:context"]}),model=model,backend=backend)
        self.assertEqual('partial',result['status']);self.assertEqual('evening',backend.calls[-1][1]['required_part']);self.assertIn('search_slots',model.inputs[0][1].content)
    def test_narrative_tool_schema_replaces_legacy_output_fields(self):
        schema=next(t for t in tool_definitions(narrative=True) if t['function']['name']=='submit_result')['function']['parameters']['properties']
        self.assertIn('reply',schema)
        for key in ('answer','fact_sections','advice','fact_row_refs','dialogue'):self.assertNotIn(key,schema)
    async def test_agreeing_without_choosing_between_options_asks_a_short_question_without_reads(self):
        model=Model(AIMessage(content='',tool_calls=[call('submit_dialogue',{'dialogue':'你想选哪个晚间备选？告诉我编号即可。'})]));backend=Backend()
        result=await invoke(request(input='是的',runtime_context={'response_policy':'grounded_narrative_v1','selection_required':True,'response_context':{'next_step':'choose_slot','option_count':3},'evidence_refs':['ev:context']}),model=model,backend=backend)
        self.assertEqual('conversation',result['response_kind']);self.assertFalse(backend.calls)
        self.assertEqual({'submit_result','submit_dialogue'},{t['function']['name'] for t in model.definitions})
    async def test_yes_confirms_name_but_does_not_choose_one_of_two_native_teaching_task_types(self):
        fact=self.fact('task_choice');fact['text']='这门课有理论课和实验课，你想调整哪部分？'
        class Native(Backend):
            async def runtime_tool(self,name,args,ref,timeout):
                self.calls.append(name)
                return {'status':'ok','source_ref':'source:real','scope':{'semester_code':'2038-2039-1','class_name':'计算机（师范）241','course_name':'人机交互与虚拟现实'},'evidence_refs':['ev:real'],'facts':{'reply_facts':[fact]}}
        model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1','class_name':'计算机（师范）241','course_name':'人机交互与虚拟现实'})]));backend=Native()
        result=await invoke(request(input='是的',runtime_context={'response_policy':'grounded_narrative_v1','query_task':{'semester_code':'2038-2039-1','class_name':'计算机（师范）241','course_name':'人机交互与虚拟现实'},'pending_request':'帮我把计算机师范241的人机交互移到晚上','evidence_refs':['ev:context']}),model=model,backend=backend)
        self.assertEqual('clarify',result['status']);self.assertEqual('choose_task',result['reply']['next_step']);self.assertEqual(['read_timetable'],backend.calls)
        self.assertEqual(1,len(model.inputs));self.assertIsNone(result['action_proposal'])
    async def test_numbered_option_after_a_saved_theory_choice_does_not_return_to_task_type_question(self):
        question=self.fact('task_choice');done=self.fact('course_block')
        class Native(Backend):
            async def runtime_tool(self,name,args,ref,timeout):
                self.calls.append(name)
                return {'status':'ok','source_ref':'source:real','scope':{'course_name':'人机交互与虚拟现实'},'evidence_refs':['ev:real'],'facts':{'reply_facts':[question,done]}}
        model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1','course_name':'人机交互与虚拟现实'})]),submit(status='clarify',reply={'text':'{{'+done['fact_ref']+'}}','fact_refs':[done['fact_ref']],'next_step':'provide_target'},evidence_refs=['ev:real']))
        result=await invoke(request(input='备选一',runtime_context={'response_policy':'grounded_narrative_v1','resuming_query':True,'task_selection':{'task_type':'theory'},'pending_request':'把人机交互移到晚上','evidence_refs':['ev:context']}),model=model,backend=Native())
        self.assertNotEqual('choose_task',result['reply']['next_step']);self.assertEqual(2,len(model.inputs))
    async def test_an_unbound_old_option_cannot_be_silently_replaced_by_a_new_search(self):
        model=Model(AIMessage(content='',tool_calls=[call('submit_dialogue',{'dialogue':'请重新查询备选，或给出具体星期和节次。'})]));backend=Backend()
        result=await invoke(request(input='备选一',runtime_context={'response_policy':'grounded_narrative_v1','slot_selection_unavailable':True,'evidence_refs':['ev:context']}),model=model,backend=backend)
        self.assertEqual('conversation',result['response_kind']);self.assertFalse(backend.calls);self.assertEqual({'submit_result','submit_dialogue'},{t['function']['name'] for t in model.definitions})
    async def test_a_bound_option_only_exposes_reread_and_native_candidate_check_not_research(self):
        fact=self.fact('course_block')
        class Native(Backend):
            async def runtime_tool(self,name,args,ref,timeout):
                return {'status':'ok','source_ref':'source:real','evidence_refs':['ev:real'],'facts':{'placements':[{'row_ref':'row:real','course_id':7}],'reply_facts':[fact]}}
        model=Model(AIMessage(content='',tool_calls=[call('read_timetable',{'semester_code':'2038-2039-1'})]),submit(status='partial',reply={'text':'{{'+fact['fact_ref']+'}}','next_step':'none'},evidence_refs=['ev:real']))
        await invoke(request(input='备选一',runtime_context={'response_policy':'grounded_narrative_v1','selected_slot':{'target_day':1,'target_start':10},'capabilities':{'can_create_preview':True},'response_context':{'slot_choices':[{'index':1,'scope':{'class_name':'重复描述'}}]},'evidence_refs':['ev:context']}),model=model,backend=Native())
        self.assertEqual({'read_timetable','check_change_candidates','submit_result'},{t['function']['name'] for t in model.definitions})
        self.assertNotIn('slot_choices',model.inputs[0][1].content)
    def test_incomplete_reread_cannot_be_labelled_as_a_real_preview(self):
        fact=self.fact('course_block');reply={'text':'{{'+fact['fact_ref']+'}}','next_step':'review_preview'}
        cleaned,_=sanitize_reply(reply,{fact['fact_ref']:fact},set())
        self.assertEqual('none',cleaned['next_step'])
    async def test_durable_intent_is_present_without_repeating_old_factual_question_in_model_context(self):
        model=Model(AIMessage(content='',tool_calls=[call('submit_dialogue',{'dialogue':'记得刚才的调课目标，先解释一般区别。'})]))
        context={'response_policy':'grounded_narrative_v1','task_memory':{'version':1,'turn_count':40,'active_task':{'goal':'原来的理论课改到下午','task_type':'theory','phase':'choose_slot','pending_question':'重复的旧课表正文'}},'evidence_refs':['ev:context']}
        await invoke(request(input='先解释一下',runtime_context=context),model=model,backend=Backend())
        self.assertIn('原来的理论课改到下午',model.inputs[0][1].content);self.assertNotIn('重复的旧课表正文',model.inputs[0][1].content)
        self.assertEqual('重复的旧课表正文',context['task_memory']['active_task']['pending_question'])

if __name__=='__main__':unittest.main()
