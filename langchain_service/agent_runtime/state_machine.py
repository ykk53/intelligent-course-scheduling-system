"""Pure task transitions. No response wording is used to decide phase or missing slots."""
import json
import re
from agent_runtime.task_models import SemanticDecision, TaskFrame, TaskSlots
from agent_runtime import parsing

LEGACY_INTENTS={'teacher_schedule':'query_teacher_schedule','class_schedule':'query_class_schedule',
                'course_search':'search_courses','analysis':'analyze_schedule','progress':'check_scheduling_progress',
                'start_schedule':'start_auto_scheduling','move_lesson':'modifying_lesson'}
SLOT_LABELS={'semester_code':'学期编号','teacher_name':'教师姓名','class_name':'班级名称','day':'星期',
             'time':'具体节次或上午/下午/晚上','draft_slot':'方案编号','compare_draft_slot':'另一个方案编号',
             'task_id':'任务ID','intent':'要办理的具体事项','entity_choice':'具体教师、班级或课程',
             'alternative_index':'备选时段编号','scope':'教师或班级范围','course_name':'课程名称',
             'explicit_start':'明确的开始排课指令'}


def transition(state, decision: SemanticDecision, text: str, source: str) -> TaskFrame:
    old=state.task
    if decision.intent in {'move_lesson','batch_move'} and source=='semantic_model':
        target=parsing.explicit_target_clause(text)
        if target:
            decision=decision.model_copy(deep=True)
            for field,value in target.items():setattr(decision.slots,field,value)
            decision.slots.source_day=None;decision.slots.source_period=None;decision.slots.source_part=''
    # A scope-only follow-up retains the previous availability question. Models
    # may label its equivalent day timetable as class_schedule/teacher_schedule.
    # Canonicalize the typed task while keeping evidence-validated entity slots.
    entity=decision.slots.class_name or decision.slots.teacher_name
    if (old and old.intent=='free_busy' and entity
            and decision.intent in {'class_schedule','teacher_schedule','free_busy'}
            and re.fullmatch(r'(?:换成|换作|改看|改查|那就看)'+re.escape(entity)+r'(?:的)?(?:呢|吧)?[？?。]?',text.strip())):
        decision=decision.model_copy(deep=True)
        decision.intent='free_busy';decision.continuation=True
        decision.slots.entity_kind='class' if decision.slots.class_name else 'teacher'
        for field in ('day','period','end_period','part','wants_free'):
            setattr(decision.slots,field,getattr(old.slots,field))
    values=old.slots.model_dump() if old and decision.continuation and old.intent==decision.intent else {}
    for key,value in decision.slots.model_dump(exclude_unset=True).items():
        if value not in ('',None): values[key]=value
    values['semester_code']=parsing._extract_semester_code(text) or values.get('semester_code') or state.semester_code
    if decision.intent=='progress' and not values.get('task_id'): values['task_id']=state.task_id
    slots=TaskSlots.model_validate(values)
    if decision.reset_time_filter and decision.intent in {'teacher_schedule','class_schedule','course_search','analysis'}:
        slots.day=None;slots.period=None;slots.end_period=None;slots.part=''
    if decision.intent=='teacher_schedule': slots.class_name=''
    if decision.intent=='class_schedule': slots.teacher_name=''
    if decision.intent=='free_busy':
        if slots.entity_kind in {'class','classes'}:slots.teacher_name=''
        if slots.entity_kind in {'teacher','teachers'}:slots.class_name=''
    frame=TaskFrame(intent=decision.intent,slots=slots,original_request=(old.original_request if old and decision.continuation and old.intent==decision.intent else text),decision_source=source)
    if decision.needs_clarification or decision.multiple_intents or decision.intent=='unknown':
        frame.missing_slots=['intent']
    else:
        required=[]
        if decision.intent not in {'help','greeting','cancel','unknown'}:required.append('semester_code')
        if decision.intent=='progress':required=['task_id']
        if decision.intent=='teacher_schedule':required.append('teacher_name')
        if decision.intent=='class_schedule':required.append('class_name')
        if decision.intent in {'draft_analysis','draft_diff'}:required.append('draft_slot')
        if decision.intent=='draft_diff':required.append('compare_draft_slot')
        if decision.intent=='free_busy':
            required.append('day')
            if not slots.entity_kind:required.append('scope')
            if slots.entity_kind=='teacher':required.append('teacher_name')
            if slots.entity_kind=='class':required.append('class_name')
        if decision.intent=='alternative_choice':required.append('alternative_index')
        if decision.intent in {'move_lesson','batch_move','swap_lessons'} and source=='semantic_model':
            required.append('class_name')
            if decision.intent!='swap_lessons':
                required.append('day')
                if not slots.period and not slots.part:required.append('time')
            elif not slots.other_course_name:required.append('course_name')
        frame.missing_slots=[key for key in dict.fromkeys(required) if not getattr(slots,key,None)]
    frame.phase='collecting' if frame.missing_slots else 'ready'
    return frame


def validate_evidence(decision: SemanticDecision, text: str, state, history: str):
    """Reject invented model entities and out-of-context semesters before invoking tools."""
    slots=decision.slots
    explicit=parsing._extract_semester_code(text)
    if slots.semester_code and slots.semester_code not in {explicit,state.semester_code}:
        raise ValueError('unverified semester')
    context=text
    if decision.continuation:
        context+='\n'+history[-12000:]+'\n'+(state.task.model_dump_json() if state.task else state.pending_slots)
    for field in ('teacher_name','class_name','course_name','keyword','other_class_name','other_course_name'):
        value=getattr(slots,field)
        if value and value not in context:raise ValueError('unverified entity')
    if slots.task_id and slots.task_id not in text and slots.task_id!=state.task_id:raise ValueError('unverified task')


def project_state(state, frame: TaskFrame):
    updated=state.model_copy(deep=True)
    updated.schema_version=2
    updated.task=frame
    if frame.slots.semester_code: updated.semester_code=frame.slots.semester_code
    if frame.slots.task_id: updated.task_id=frame.slots.task_id
    waiting=frame.phase=='collecting'
    updated.pending_intent=LEGACY_INTENTS.get(frame.intent,frame.intent) if waiting else ''
    updated.pending_slots=json.dumps(frame.slots.model_dump(exclude_defaults=True),ensure_ascii=False) if waiting else '{}'
    updated.last_agent_question=question(frame) if waiting else ''
    updated.context_summary='；'.join([f'任务:{frame.intent}',f'阶段:{frame.phase}',f'学期:{updated.semester_code}',
                                     f'教师:{frame.slots.teacher_name}',f'班级:{frame.slots.class_name}'])
    return updated.model_dump()


def question(frame: TaskFrame) -> str:
    key=frame.missing_slots[0] if frame.missing_slots else 'intent'
    if key=='intent':return '请说明要查询、分析还是生成调课预览；涉及多项任务时请先指定一项。'
    return '请补充'+SLOT_LABELS.get(key,key)+'。'
