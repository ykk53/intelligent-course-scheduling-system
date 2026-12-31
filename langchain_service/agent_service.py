"""Public agent facade. Interpretation, state and domain reads have one runtime path."""
import logging
import re
from functools import lru_cache
from config import get_settings
from schemas import ConversationState
from agent_runtime.llm import _create_llm
from agent_runtime.task_models import SemanticDecision, TaskFrame
from agent_runtime.understanding import SemanticInterpreter, quick_decision
from agent_runtime.state_machine import transition, project_state, question, validate_evidence
from agent_runtime.dispatch import execute_read, move_request, WRITE_INTENTS
from agent_runtime.tracing import traced_turn,span
from turn_policy import explicit_start, is_cancellation, positive_request, is_read_request, room_change_requested

from agent_runtime.analysis import (
    _format_schedule_analysis,
    _resolve_scope,
    direct_friday_afternoon_policy_result,
    direct_schedule_analysis_result,
)
from agent_runtime.availability import (
    _entity_matches,
    _format_entity_answer,
    _free_busy_classes,
    _free_busy_entities,
    _free_busy_teachers,
    direct_free_busy_result,
)
from agent_runtime.changes import (
    direct_draft_edit_result,
    direct_lesson_change_result,
    direct_smalltalk_result,
)
from agent_runtime.conversation import (
    _conversation_messages,
    _extract_contextual_payload,
    _last_recoverable_query_message,
    _last_user_message,
    _merge_missing_state,
    _state_to_dict,
    build_state_update,
    infer_pending_state,
    prepare_input_for_state,
    recover_state_from_history,
    state_from_legacy,
    summarize_context,
)
from agent_runtime.drafts import (
    _draft_failure,
    _format_draft_diff,
    _format_draft_list,
    direct_draft_result,
)
from agent_runtime.exclusions import (
    _classes_text,
    _excluded_course_line,
    _exclusion_record_line,
    _exclusion_summary,
    _explain_exclusions,
    _fetch_exclusion_summary,
    _format_excluded_courses,
    _plan_matches_for_course,
    _plan_matches_for_records,
    direct_exclusion_result,
)
from agent_runtime.parsing import (
    BARE_DRAFT_CHOICE_PATTERN,
    DRAFT_SLOT_PATTERN,
    FREE_BUSY_DAYS,
    FREE_BUSY_WORDS,
    LESSON_ID_PATTERN,
    SEMESTER_PATTERN,
    TASK_ID_PATTERN,
    _chinese_number,
    _draft_intent,
    _draft_slots,
    _exclusion_intent,
    _extract_class_name,
    _extract_lesson_id,
    _extract_search_keyword,
    _extract_semester_code,
    _extract_task_id,
    _extract_task_id_from_output,
    _extract_teacher_name,
    _free_busy_kind,
    _free_busy_scope,
    _guess_intent_from_question,
    _guess_intent_from_user_input,
    _json_string,
    _looks_like_lesson_change_request,
    _looks_like_question,
    _meaningful_json_text,
    _parse_json_object,
    _parse_part,
    _parse_period_range,
    _parse_weekday,
    _part_bounds,
    _scope_label,
    _slot_missing,
    _strip_class_query_prefix,
    _wants_free,
)
from agent_runtime.queries import (
    _last_class_from_history,
    _last_teacher_from_history,
    direct_class_followup_result,
    direct_course_query_result,
    direct_search_result,
    direct_teacher_followup_result,
)
from agent_runtime.results import (
    _agent_result,
    _invoke_tool,
)

logger = logging.getLogger(__name__)


class AgentService:
    def __init__(self):
        self.interpreter = SemanticInterpreter(lambda: _create_llm(get_settings()))

    def invoke(self, user_input, context=None, chat_history_text=''):
        state = context if isinstance(context, ConversationState) else ConversationState(**(context or {}))
        return self.invoke_with_state(user_input, state, chat_history_text)['output']

    def invoke_with_trace(self, user_input, context=None, chat_history_text=''):
        state = context if isinstance(context, ConversationState) else ConversationState(**(context or {}))
        return self.invoke_with_state(user_input, state, chat_history_text)

    @traced_turn
    def invoke_with_state(self, user_input, state, chat_history_text='', backend_mode=False):
        text, embedded_history, embedded_state = _extract_contextual_payload(user_input)
        history = chat_history_text or embedded_history
        if embedded_state:
            state = _merge_missing_state(state, embedded_state)
        state = state.model_copy(deep=True)
        if is_cancellation(text):
            effective = positive_request(text)
            correction = bool(state.task and re.search(r'(?:改|调|换)(?:到|成)?(?:周|星期)', effective))
            if not correction: state.task = None
            state.pending_intent = ''
            state.pending_slots = '{}'
            state.last_agent_question = ''
            history = ''
            text = effective
            if not text or not (correction or is_read_request(text) or _looks_like_lesson_change_request(text) or explicit_start(text)):
                frame = TaskFrame(intent='cancel', phase='cancelled')
                return self._result(state, frame, {'output':'已取消待处理操作，没有启动排课或修改课表。','tool_calls':[]})
        if room_change_requested(text):
            return self._result(state, TaskFrame(intent='unknown',phase='completed'), {'output':'当前仅安排和调整上课时间，教室由教务后续分配，暂不支持调整教室。','tool_calls':[]})
        fast = quick_decision(text, state)
        try:
            if fast:
                decision, source = fast
            else:
                decision = self.interpreter.interpret(text, state, history)
                source = 'semantic_model'
                with span('evidence_validation'):
                    validate_evidence(decision, text, state, history)
        except Exception:
            logger.warning('Semantic interpretation failed; no business tools were invoked')
            frame = TaskFrame(intent='unknown',phase='failed',decision_source='unavailable')
            return self._result(state,frame,{'output':'暂时无法准确理解这条请求，请明确教师、班级或要办理的事项后重试。','tool_calls':[],'success':False})
        frame = transition(state, decision, text, source)
        if frame.missing_slots:
            return self._result(state,frame,{'output':question(frame),'tool_calls':[]})
        if frame.intent=='cancel':
            frame.phase='cancelled'
            return self._result(state,frame,{'output':'已取消待处理操作，本次没有修改课表。','tool_calls':[]})
        if frame.intent=='start_schedule':
            frame.phase='collecting'
            frame.missing_slots=['explicit_start']
            return self._result(state,frame,{'output':'尚未启动排课。请在已登录应用的助手中明确回复“开始排课”，由 Java 校验当前用户权限后执行。','tool_calls':[]})
        if frame.intent in WRITE_INTENTS:
            if not backend_mode:
                return self._result(state,frame,{'output':'请通过已登录应用的排课助手生成预览或办理此操作；当前 Python 请求没有执行权限。','tool_calls':[]})
            plan={'kind':frame.intent,'semester_code':frame.slots.semester_code,'preview_request':move_request(frame,text)}
            return self._result(state,frame,{'output':'请求已解析，正在进行后端业务校验。','tool_calls':[],'backend_command':plan})
        try:
            working = state.model_copy(deep=True)
            working.semester_code=frame.slots.semester_code or state.semester_code
            result = execute_read(frame, working, text, history)
            status=getattr(result.get('output'),'status',None)
            if status=='collecting':
                frame.phase='collecting'
                frame.missing_slots=result['output'].missing_slots
            elif status=='failed':
                frame.phase='failed'
            elif result.get('action')=='ask_user':
                frame.phase='collecting'
                frame.missing_slots=['entity_choice']
            else:
                frame.phase='completed' if result.get('success',True) else 'failed'
            return self._result(state,frame,result)
        except Exception:
            logger.warning('Domain query failed; request remains isolated')
            frame.phase='failed'
            return self._result(state,frame,{'output':'查询失败，请检查所选学期、目标对象或后端连接后重试。','tool_calls':[],'success':False})

    @staticmethod
    def _result(state,frame,result):
        updated=project_state(state,frame)
        waiting=frame.phase=='collecting'
        output={
            'output':result['output'],'tool_calls':result.get('tool_calls',[]),'state_update':updated,
            'metadata':{key:updated.get(key) for key in ('semester_code','task_id','last_lesson_id')},
            'need_user_reply':waiting,'action':'ask_user' if waiting else result.get('action','show_result'),
            'routing':{'engine':'python-domain-v2','intent':frame.intent,'source':frame.decision_source,'phase':frame.phase},
        }
        settings=get_settings()
        output['model']=(settings.deepseek_model if settings.llm_provider=='deepseek' else settings.llm_model) if frame.decision_source=='semantic_model' else 'rules'
        if result.get('backend_command'): output['backend_command']=result['backend_command']
        return output


@lru_cache(maxsize=1)
def get_agent_service():
    return AgentService()
