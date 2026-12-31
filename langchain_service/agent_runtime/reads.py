"""Time filters are applied to backend facts, with explicit ambiguity/failure outcomes."""
from backend_client import get_backend_client
from tools._async_bridge import run_async
from tools.course_query_tool import _format_plan_placements, _format_entity_candidates
from tools.result_contract import ToolReply
from agent_runtime import parsing


def filtered_schedule(slots, kind):
    client=get_backend_client()
    name=slots.teacher_name if kind=='teacher' else slots.class_name
    resolution=run_async(client.resolve_entity(kind,name,slots.semester_code))
    if resolution.status=='ambiguous':
        return ToolReply(_format_entity_candidates('教师' if kind=='teacher' else '班级',name,resolution),
                         status='collecting',missing_slots=['teacher_name' if kind=='teacher' else 'class_name'])
    name=resolution.canonicalName or name
    plan=run_async(client.get_plan_schedule(slots.semester_code))
    if plan is None or not plan.itemCount:
        return ToolReply('当前学期没有已发布方案，无法核实这个时段的课程。',status='failed')
    start,end=1,18
    if slots.part:
        rules=run_async(client.get_schedule_rules(slots.semester_code))
        label=parsing.FREE_BUSY_DAYS[slots.day]+slots.part+(f'第{slots.period}-{slots.end_period or slots.period}节' if slots.period else '')
        _,start,end=parsing._free_busy_scope(label,rules.periodCounts)
    elif slots.period:start,end=slots.period,slots.end_period or slots.period
    field='teacherName' if kind=='teacher' else 'className'
    matches=[item for item in plan.placements if name in (getattr(item,field) or '')
             and item.dayOfWeek==slots.day and (item.startUnit or 0)<=end
             and (item.startUnit or 0)+(item.span or 1)-1>=start]
    label=parsing.FREE_BUSY_DAYS[slots.day]+slots.part+(f'第{slots.period}节' if slots.period else '')
    return ToolReply(f'{name}{label}有课：\n'+_format_plan_placements(plan,matches) if matches else f'{name}{label}没有课（依据当前已发布方案）。')
