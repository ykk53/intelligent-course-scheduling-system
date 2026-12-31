"""Typed interpretation, independent state transitions and single-dispatch acceptance."""
import unittest
from unittest.mock import Mock, patch
from pydantic import ValidationError
from agent_service import AgentService
from agent_runtime.task_models import SemanticDecision, TaskSlots, TaskFrame
from agent_runtime.state_machine import transition, project_state, validate_evidence
from agent_runtime.understanding import SemanticInterpreter, quick_decision
from schemas import ConversationState, DifyRequest
from tools.result_contract import ToolReply

SEMESTER='2038-2039-1'

class SemanticRuntimeTests(unittest.TestCase):
    def service(self,decision=None):
        service=AgentService()
        service.interpreter=Mock()
        service.interpreter.interpret.return_value=decision or SemanticDecision(intent='help')
        return service

    def test_unseen_teacher_phrase_uses_structured_interpretation(self):
        decision=SemanticDecision(intent='teacher_schedule',slots=TaskSlots(teacher_name='验收教师'))
        service=self.service(decision)
        with patch('agent_runtime.results._invoke_tool',return_value='真实课表') as tool:
            result=service.invoke_with_state('麻烦瞧瞧验收教师这位老师一周的授课安排',ConversationState(semester_code=SEMESTER))
        self.assertEqual('semantic_model',result['routing']['source'])
        self.assertEqual(('query_teacher_schedule',{'teacher_name':'验收教师','semester_code':SEMESTER}),tool.call_args.args)
        self.assertEqual(1,tool.call_count)

    def test_structured_model_is_called_once_and_never_bound_to_business_tools(self):
        structured=Mock();structured.invoke.return_value={'intent':'help'}
        model=Mock();model.with_structured_output.return_value=structured
        parser=SemanticInterpreter(lambda:model)
        self.assertEqual('help',parser.interpret('能协助什么',ConversationState(),'').intent)
        model.with_structured_output.assert_called_once_with(SemanticDecision,method='function_calling')
        structured.invoke.assert_called_once();model.bind_tools.assert_not_called()

    def test_missing_semester_and_bare_completion_keep_teacher(self):
        service=self.service()
        first=service.invoke_with_state('验收教师老师有什么课',ConversationState())
        self.assertEqual(['semester_code'],first['state_update']['task']['missing_slots'])
        with patch('agent_runtime.results._invoke_tool',return_value='课表') as tool:
            second=service.invoke_with_state(SEMESTER,ConversationState(**first['state_update']))
        self.assertEqual('验收教师',tool.call_args.args[1]['teacher_name'])
        self.assertEqual('completed',second['state_update']['task']['phase'])

    def test_followup_inherits_scope_but_new_query_does_not(self):
        old=ConversationState(semester_code=SEMESTER,task=TaskFrame(intent='teacher_schedule',phase='completed',slots=TaskSlots(teacher_name='张三',day=1)))
        follow=transition(old,SemanticDecision(intent='teacher_schedule',continuation=True,slots=TaskSlots(day=4)),'那周四呢','semantic_model')
        self.assertEqual(('张三',4),(follow.slots.teacher_name,follow.slots.day))
        fresh=transition(old,SemanticDecision(intent='class_schedule',slots=TaskSlots(class_name='软工241')),'查软工241课表','rules')
        self.assertEqual('',fresh.slots.teacher_name);self.assertIsNone(fresh.slots.day)

    def test_negative_boolean_survives_partial_followup(self):
        state=ConversationState(task=TaskFrame(intent='free_busy',slots=TaskSlots(wants_free=False,teacher_name='张三',entity_kind='teacher',day=1,semester_code=SEMESTER)))
        frame=transition(state,SemanticDecision(intent='free_busy',continuation=True,slots=TaskSlots(day=3)),'周三呢','semantic_model')
        self.assertFalse(frame.slots.wants_free)

    def test_free_busy_entity_switch_removes_other_entity(self):
        old=ConversationState(semester_code=SEMESTER,task=TaskFrame(intent='free_busy',slots=TaskSlots(teacher_name='张三',entity_kind='teacher',day=4)))
        frame=transition(old,SemanticDecision(intent='free_busy',continuation=True,slots=TaskSlots(class_name='软工241',entity_kind='class')),'换成软工241呢','semantic_model')
        self.assertEqual('',frame.slots.teacher_name);self.assertEqual('软工241',frame.slots.class_name);self.assertEqual(4,frame.slots.day)

    def test_complete_week_request_can_clear_a_previous_day_filter(self):
        old=ConversationState(semester_code=SEMESTER,task=TaskFrame(intent='class_schedule',slots=TaskSlots(class_name='软件工程1班',day=4,period=2,part='上午')))
        frame=transition(old,SemanticDecision(intent='class_schedule',continuation=True,reset_time_filter=True),'完整列出一周课表','semantic_model')
        self.assertIsNone(frame.slots.day);self.assertIsNone(frame.slots.period);self.assertEqual('',frame.slots.part)
        self.assertIsNone(quick_decision('麻烦瞧瞧软件工程1班一周的授课安排',old))

    def test_scope_only_followup_canonicalizes_equivalent_model_intents(self):
        old=ConversationState(semester_code=SEMESTER,task=TaskFrame(intent='free_busy',slots=TaskSlots(teacher_name='张三',entity_kind='teacher',day=4,wants_free=False)))
        for intent in ['free_busy','class_schedule']:
            frame=transition(old,SemanticDecision(intent=intent,slots=TaskSlots(class_name='验收241',day=1,wants_free=True)),'改看验收241的呢','semantic_model')
            self.assertEqual('free_busy',frame.intent);self.assertEqual(4,frame.slots.day)
            self.assertEqual('',frame.slots.teacher_name);self.assertEqual('class',frame.slots.entity_kind)
            self.assertFalse(frame.slots.wants_free)

    def test_trailing_explicit_target_corrects_model_source_role(self):
        decision=SemanticDecision(intent='move_lesson',slots=TaskSlots(class_name='验收241',course_name='验收算法',source_day=1,source_period=3))
        frame=transition(ConversationState(semester_code=SEMESTER),decision,'替我将验收241的验收算法挪个时间，星期一第3节','semantic_model')
        self.assertEqual((1,3),(frame.slots.day,frame.slots.period));self.assertIsNone(frame.slots.source_day)
        self.assertEqual([],frame.missing_slots);self.assertEqual('ready',frame.phase)
        self.assertIsNone(decision.slots.day, 'pure transition must not mutate the model decision')

    def test_source_only_time_is_not_guessed_as_a_target(self):
        decision=SemanticDecision(intent='move_lesson',slots=TaskSlots(class_name='验收241',source_day=1,source_period=3))
        frame=transition(ConversationState(semester_code=SEMESTER),decision,'把验收241星期一第3节的课挪个时间','semantic_model')
        self.assertIsNone(frame.slots.day);self.assertIn('day',frame.missing_slots)

    def test_two_explicit_times_keep_distinct_source_and_target(self):
        decision=SemanticDecision(intent='move_lesson',slots=TaskSlots(class_name='验收241',source_day=1,source_period=3,day=2,period=5))
        frame=transition(ConversationState(semester_code=SEMESTER),decision,'把验收241星期一第3节的课重新安排，星期二第5节','semantic_model')
        self.assertEqual((1,3,2,5),(frame.slots.source_day,frame.slots.source_period,frame.slots.day,frame.slots.period))

    def test_day_filter_uses_published_facts_and_overlap(self):
        from types import SimpleNamespace as N
        from unittest.mock import AsyncMock
        from agent_runtime.reads import filtered_schedule
        client=Mock()
        client.resolve_entity=AsyncMock(return_value=N(status='matched',canonicalName='软工241'))
        def item(day,start,name):return N(className='软工241',teacherName='张三',courseName=name,dayOfWeek=day,day='',startUnit=start,span=2,weeksText='1-16周')
        client.get_plan_schedule=AsyncMock(return_value=N(itemCount=3,placements=[item(4,1,'算法'),item(4,5,'网络'),item(5,1,'数据库')],planName='已发布',versionNo=1))
        with patch('agent_runtime.reads.get_backend_client',return_value=client):
            answer=filtered_schedule(TaskSlots(semester_code=SEMESTER,class_name='软工241',day=4,period=2),'class')
        self.assertIn('算法',answer);self.assertNotIn('网络',answer);self.assertNotIn('数据库',answer)

    def test_move_canonicalization_preserves_relative_period_and_part(self):
        from agent_runtime.dispatch import move_request
        frame=TaskFrame(intent='move_lesson',decision_source='semantic_model',slots=TaskSlots(class_name='验收241',course_name='算法',source_day=1,source_part='上午',source_period=1,day=2,part='下午',period=2))
        self.assertIn('周一上午第1节',move_request(frame,''));self.assertIn('周二下午第2节',move_request(frame,''))

    def test_relative_afternoon_period_query_uses_actual_rule_offsets(self):
        from types import SimpleNamespace as N
        from unittest.mock import AsyncMock
        from agent_runtime.reads import filtered_schedule
        client=Mock();client.resolve_entity=AsyncMock(return_value=N(status='matched',canonicalName='验收241'))
        client.get_schedule_rules=AsyncMock(return_value=N(periodCounts=N(morning=4,afternoon=4,evening=2)))
        def item(start,name):return N(className='验收241',teacherName='验收教师',courseName=name,dayOfWeek=2,day='',startUnit=start,span=1,weeksText='1-16周')
        client.get_plan_schedule=AsyncMock(return_value=N(itemCount=3,placements=[item(2,'上午课程'),item(5,'下午第一节'),item(6,'下午第二节')],planName='已发布',versionNo=1))
        with patch('agent_runtime.reads.get_backend_client',return_value=client):answer=filtered_schedule(TaskSlots(semester_code=SEMESTER,class_name='验收241',day=2,part='下午',period=2),'class')
        self.assertIn('下午第二节',answer);self.assertNotIn('上午课程',answer);self.assertNotIn('下午第一节',answer)

    def test_free_busy_dispatch_does_not_drop_period_when_a_part_is_present(self):
        from agent_runtime.dispatch import execute_read
        frame=TaskFrame(intent='free_busy',slots=TaskSlots(semester_code=SEMESTER,teacher_name='验收教师',entity_kind='teacher',day=2,part='下午',period=2))
        with patch('agent_runtime.availability.direct_free_busy_result',return_value={'output':'事实'}) as read:
            execute_read(frame,ConversationState(semester_code=SEMESTER),'','')
        self.assertIn('周二下午第2-2节',read.call_args.args[0])

    def test_missing_plan_and_ambiguity_have_explicit_outcomes(self):
        from types import SimpleNamespace as N
        from unittest.mock import AsyncMock
        from agent_runtime.reads import filtered_schedule
        client=Mock();client.resolve_entity=AsyncMock(return_value=N(status='matched',canonicalName='软工241'))
        client.get_plan_schedule=AsyncMock(return_value=N(itemCount=0))
        slots=TaskSlots(semester_code=SEMESTER,class_name='软工241',day=4)
        with patch('agent_runtime.reads.get_backend_client',return_value=client):
            self.assertEqual('failed',filtered_schedule(slots,'class').status)
        client.resolve_entity=AsyncMock(return_value=N(status='ambiguous',candidates=[N(name='软工241A',gradeYear=2024),N(name='软工241B',gradeYear=2024)]))
        with patch('agent_runtime.reads.get_backend_client',return_value=client):
            outcome=filtered_schedule(slots,'class')
        self.assertEqual('collecting',outcome.status);self.assertEqual(['class_name'],outcome.missing_slots)

    def test_real_tool_adapter_preserves_ambiguity_status(self):
        from types import SimpleNamespace as N
        from unittest.mock import AsyncMock
        client=Mock();client.resolve_entity=AsyncMock(return_value=N(status='ambiguous',candidates=[N(name='验收教师甲',gradeYear=None),N(name='验收教师乙',gradeYear=None)]))
        with patch('tools.course_query_tool.get_backend_client',return_value=client):
            result=self.service().invoke_with_state('验收教师老师有什么课',ConversationState(semester_code=SEMESTER))
        self.assertEqual('collecting',result['routing']['phase'])
        self.assertEqual(['teacher_name'],result['state_update']['task']['missing_slots'])

    def test_state_does_not_depend_on_answer_wording(self):
        service=self.service()
        states=[]
        for answer in ['请补充学期（这是课程名称）','普通课表结果','查询失败（课程名）']:
            with patch('agent_runtime.results._invoke_tool',return_value=ToolReply(answer)):
                result=service.invoke_with_state('验收教师老师有什么课',ConversationState(semester_code=SEMESTER))
                states.append(result['state_update'])
        self.assertEqual(states[0],states[1]);self.assertEqual(states[1],states[2])

    def test_explicit_failure_and_ambiguity_outcomes_control_state(self):
        service=self.service()
        for outcome,phase in [(ToolReply('任意文案',status='failed'),'failed'),(ToolReply('任意文案',status='collecting',missing_slots=['teacher_name']),'collecting')]:
            with patch('agent_runtime.results._invoke_tool',return_value=outcome):
                result=service.invoke_with_state('验收教师老师有什么课',ConversationState(semester_code=SEMESTER))
            self.assertEqual(phase,result['state_update']['task']['phase'])

    def test_unknown_outer_fields_and_legacy_fields_roundtrip(self):
        state=ConversationState(semester_code=SEMESTER,soft_constraint_state='{"x":1}',future_field={'v':3})
        updated=project_state(state,TaskFrame(intent='help',phase='completed'))
        self.assertEqual({'v':3},updated['future_field']);self.assertEqual('{"x":1}',updated['soft_constraint_state'])
        request=DifyRequest(state_json=updated)
        self.assertEqual('help',request.state.task.intent)

    def test_invalid_schema_and_out_of_range_values_are_rejected(self):
        for value in [{'intent':'delete_all'}, {'intent':'help','execute':True}, {'intent':'teacher_schedule','slots':{'lesson_id':9}}, {'intent':'move_lesson','slots':{'day':0}}, {'intent':'move_lesson','slots':{'period':99}}]:
            with self.subTest(value=value),self.assertRaises(ValidationError):SemanticDecision.model_validate(value)

    def test_hallucinated_entities_semesters_and_task_ids_are_rejected(self):
        state=ConversationState(semester_code=SEMESTER)
        for slots in [TaskSlots(teacher_name='凭空教师'),TaskSlots(semester_code='2039-2040-1'),TaskSlots(task_id='invented')]:
            with self.subTest(slots=slots),self.assertRaises(ValueError):
                validate_evidence(SemanticDecision(intent='teacher_schedule',slots=slots),'帮我查课',state,'')

    def test_referent_may_use_trusted_task_entity(self):
        state=ConversationState(task=TaskFrame(intent='teacher_schedule',slots=TaskSlots(teacher_name='张三')))
        validate_evidence(SemanticDecision(intent='teacher_schedule',continuation=True,slots=TaskSlots(teacher_name='张三',day=3)),'他周三呢',state,'')

    def test_model_failure_invokes_no_business_tools(self):
        service=self.service();service.interpreter.interpret.side_effect=ValueError('malformed')
        with patch('agent_runtime.results._invoke_tool') as tool:
            result=service.invoke_with_state('含糊的请求',ConversationState())
        tool.assert_not_called();self.assertEqual('failed',result['routing']['phase'])

    def test_multiple_tasks_require_clarification_before_dispatch(self):
        service=self.service(SemanticDecision(intent='analysis',multiple_intents=['analysis','move_lesson']))
        with patch('agent_service.execute_read') as read:
            result=service.invoke_with_state('评估现状同时帮我重新安排一下',ConversationState(semester_code=SEMESTER),backend_mode=True)
        self.assertTrue(result['need_user_reply']);self.assertNotIn('backend_command',result);read.assert_not_called()

    def test_model_proposal_has_no_write_authority(self):
        service=self.service(SemanticDecision(intent='move_lesson',slots=TaskSlots(class_name='软工241',course_name='算法',day=2,period=1)))
        text='给软工241的算法另找个时间，星期二第一节'
        standalone=service.invoke_with_state(text,ConversationState(semester_code=SEMESTER))
        backend=service.invoke_with_state(text,ConversationState(semester_code=SEMESTER),backend_mode=True)
        self.assertNotIn('backend_command',standalone)
        self.assertEqual('move_lesson',backend['backend_command']['kind'])
        self.assertNotIn('pendingAction',backend)

    def test_semantic_write_missing_target_asks_before_backend(self):
        service=self.service(SemanticDecision(intent='move_lesson',slots=TaskSlots(class_name='软工241')))
        result=service.invoke_with_state('替软工241重新安排一下',ConversationState(semester_code=SEMESTER),backend_mode=True)
        self.assertIn('day',result['state_update']['task']['missing_slots']);self.assertNotIn('backend_command',result)

    def test_bare_correction_uses_server_projected_facts(self):
        state=ConversationState(semester_code=SEMESTER,task=TaskFrame(intent='move_lesson',phase='awaiting_confirmation',slots=TaskSlots(class_name='验收241',course_name='验收算法',source_day=1,source_period=1,day=3,period=1)))
        result=self.service().invoke_with_state('刚才说错了，不改周一，改周二',state,backend_mode=True)
        self.assertIn('验收241周一第1节的验收算法课改到周二第1节',result['backend_command']['preview_request'])
        self.assertEqual('ready',result['routing']['phase'])

    def test_cancellation_clears_old_task_and_cannot_resume_action(self):
        state=ConversationState(semester_code=SEMESTER,task=TaskFrame(intent='move_lesson',phase='awaiting_confirmation',pending_action_id='old'))
        result=self.service().invoke_with_state('取消刚才的调课',state,backend_mode=True)
        self.assertEqual('cancelled',result['routing']['phase']);self.assertNotIn('backend_command',result)

    def test_day_filtered_query_passes_typed_scope_not_text_prefix(self):
        with patch('agent_runtime.dispatch.filtered_schedule',return_value=ToolReply('星期五事实')) as read:
            result=self.service().invoke_with_state('验收241周五的课表',ConversationState(semester_code=SEMESTER))
        self.assertEqual('class',read.call_args.args[1]);self.assertEqual(5,read.call_args.args[0].day)
        self.assertEqual('验收241',read.call_args.args[0].class_name);self.assertEqual('completed',result['routing']['phase'])

    def test_read_exception_is_failed_without_exposing_connection(self):
        with patch('agent_runtime.results._invoke_tool',side_effect=RuntimeError('secret/internal')):
            result=self.service().invoke_with_state('验收教师老师有什么课',ConversationState(semester_code=SEMESTER))
        self.assertEqual('failed',result['routing']['phase']);self.assertNotIn('secret',result['output'])

if __name__=='__main__':unittest.main()
