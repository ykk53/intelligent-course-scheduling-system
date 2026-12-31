"""Dispatch a validated task once; existing fact readers and formatters remain shared."""
from agent_runtime import analysis, availability, drafts, exclusions, queries, results
from agent_runtime.task_models import TaskFrame
from tools.course_query_tool import teacher_weekday_answer
from agent_runtime.reads import filtered_schedule

DAY=['','周一','周二','周三','周四','周五','周六','周日']
HELP='我可以查询教师和班级课表、搜索课程、查询空闲时段、分析和比较方案，或生成调课预览。调整需要你在界面确认；开始排课由已登录入口校验权限后执行。教室由教务后续安排。'
WRITE_INTENTS={'move_lesson','batch_move','swap_lessons','alternative_choice','undo','change_history'}


def move_request(frame: TaskFrame, text: str) -> str:
    s=frame.slots
    if frame.intent=='alternative_choice':return f'用第{s.alternative_index}个方案'
    if frame.intent=='undo':return '撤销上一次调课'
    if frame.intent=='change_history':return '查看调课历史'
    if frame.decision_source=='rules':return text
    prefix=f'方案{s.draft_slot}中' if s.draft_slot else ''
    source=(DAY[s.source_day] if s.source_day else '')+s.source_part+(f'第{s.source_period}节' if s.source_period else '')
    target=(DAY[s.day] if s.day else '')+s.part+(f'第{s.period}节' if s.period else '')
    actor=s.class_name+(s.teacher_name+'老师' if s.teacher_name else '')
    if frame.intent=='swap_lessons':
        other=(s.other_class_name or s.class_name)+(DAY[s.other_day] if s.other_day else '')+(f'第{s.other_period}节' if s.other_period else '')+s.other_course_name+'课'
        return f'把{prefix}{actor}{source}的{s.course_name}课和{other}交换时间'
    if frame.intent=='batch_move':return f'把{prefix}{actor}{source}的{s.course_name}课全部改到{target}'
    if frame.original_request and frame.decision_source=='continuation' and not s.class_name:
        return frame.original_request.split('改到')[0]+'改到'+target
    return f'把{prefix}{actor}{source}的{s.course_name}课改到{target}'


def execute_read(frame: TaskFrame, state, text: str, history: str) -> dict:
    s=frame.slots
    intent=frame.intent
    if intent in {'help','greeting'}:
        return {'output':('你好！' if intent=='greeting' else '')+HELP,'tool_calls':[],'action':'show_result'}
    if intent=='teacher_schedule':
        output=filtered_schedule(s,'teacher') if s.day else results._invoke_tool('query_teacher_schedule',{'teacher_name':s.teacher_name,'semester_code':s.semester_code})
        return {'output':output,'tool_calls':['query_teacher_schedule'],'action':'show_result'}
    if intent=='class_schedule':
        output=filtered_schedule(s,'class') if s.day else results._invoke_tool('query_class_schedule',{'class_name':s.class_name,'semester_code':s.semester_code})
        return {'output':output,'tool_calls':['query_class_schedule'],'action':'show_result'}
    if intent=='course_search':
        return {'output':results._invoke_tool('search_courses',{'semester_code':s.semester_code,'keyword':s.keyword or s.course_name}), 'tool_calls':['search_courses'],'action':'show_result'}
    if intent=='progress':
        return {'output':results._invoke_tool('check_scheduling_progress',{'task_id':s.task_id}),'tool_calls':['check_scheduling_progress'],'action':'show_result'}
    # These slots have already been interpreted and checked against input evidence.
    # Reconstructing prose and regex-parsing it again can corrupt the entity name.
    if intent=='analysis':
        return analysis.direct_schedule_analysis_result(text,state,slots=s)
    if intent=='draft_analysis':
        return drafts.direct_draft_result(text,state,slots=s)
    scope=(s.teacher_name+'老师' if s.teacher_name else s.class_name)
    render={
        'draft_list':lambda:'列出所有方案',
        'draft_diff':lambda:f'对比方案{s.draft_slot}和方案{s.compare_draft_slot}',
        'exclusions':lambda:text if frame.decision_source=='rules' else '列出不参与排课的课程'+scope+' '+s.keyword,
        'exclusion_reason':lambda:text if frame.decision_source=='rules' else '为什么'+(s.course_name or s.keyword)+scope+'不参与排课',
        'policy':lambda:'为什么周五下午不能排课',
        'free_busy':lambda:('哪些老师' if s.entity_kind=='teachers' else '哪些班级' if s.entity_kind=='classes' else scope)+DAY[s.day]+s.part+(f'第{s.period}-{s.end_period or s.period}节' if s.period else '')+('没课' if s.wants_free else '有课'),
    }
    handlers={'draft_list':drafts.direct_draft_result,
              'draft_diff':drafts.direct_draft_result,
              'exclusions':exclusions.direct_exclusion_result,'exclusion_reason':exclusions.direct_exclusion_result,
              'policy':analysis.direct_friday_afternoon_policy_result,'free_busy':availability.direct_free_busy_result}
    handler=handlers.get(intent)
    if handler is None:raise ValueError('unsupported read task')
    result=handler(render[intent](),state)
    if result is None:raise ValueError('task could not be dispatched')
    return result
