from .course_query_tool import (
    describe_course_query_tools,
    query_class_schedule,
    query_teacher_schedule,
    search_courses,
)
from .schedule_tool import (
    apply_lesson_change,
    day_period_to_timeslot_id,
    describe_schedule_tool,
    find_alternative_slots,
    validate_lesson_swap,
)
from .solver_tool import (
    check_scheduling_progress,
    describe_solver_tool,
    start_auto_scheduling,
)

AGENT_TOOLS = [
    query_teacher_schedule,
    query_class_schedule,
    search_courses,
    validate_lesson_swap,
    find_alternative_slots,
    apply_lesson_change,
    start_auto_scheduling,
    check_scheduling_progress,
]

__all__ = [
    "AGENT_TOOLS",
    "query_teacher_schedule",
    "query_class_schedule",
    "search_courses",
    "describe_course_query_tools",
    "validate_lesson_swap",
    "find_alternative_slots",
    "apply_lesson_change",
    "day_period_to_timeslot_id",
    "describe_schedule_tool",
    "start_auto_scheduling",
    "check_scheduling_progress",
    "describe_solver_tool",
]
