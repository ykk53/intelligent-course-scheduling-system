"""Tools for querying schedules and course information."""

from langchain_core.tools import tool
from tools.result_contract import ToolReply

from backend_client import get_backend_client
from tools._async_bridge import run_async


@tool
def query_teacher_schedule(teacher_name: str, semester_code: str) -> str:
    """查询一名教师某学期的课程表。
        当用户询问某位特定教师的日程安排时使用。
        参数：
        teacher_name：教师姓名，例如 "张三"。
        semester_code：学期代码，例如 "2025-2026-2"。
    """
    client = get_backend_client()
    resolution = None
    try:
        resolution = run_async(client.resolve_entity("teacher", teacher_name, semester_code))
    except Exception:
        resolution = None
    if resolution is not None:
        if resolution.status == "ambiguous":
            return ToolReply(_format_entity_candidates("教师", teacher_name, resolution), status="collecting", missing_slots=["teacher_name"])
        if resolution.canonicalName:
            teacher_name = resolution.canonicalName

    try:
        plan = run_async(client.get_plan_schedule(semester_code))
    except Exception as exc:
        return ToolReply("查询失败，请稍后重试。", status="failed")
    if plan is not None and plan.itemCount:
        matches = [
            item
            for item in plan.placements
            if item.teacherName and teacher_name in item.teacherName
        ]
        if matches:
            return _resolution_note(resolution) + _format_plan_placements(plan, matches)
        return (
            f"最新排课方案 {plan.planName or ''}（v{plan.versionNo or '-'}，共 {plan.itemCount} 条）中"
            f"没有 {teacher_name} 老师的上课记录。"
        )

    try:
        courses = _fetch_semester_courses(client, semester_code, teacher_name)
        placements = run_async(client.get_schedule(semester_code))
    except Exception as exc:
        return ToolReply("查询失败，请稍后重试。", status="failed")

    matched = [
        course
        for course in courses
        if course.teacher and teacher_name in course.teacher
    ]
    course_ids = {course.id for course in matched if course.id is not None}
    matched_placements = [
        placement for placement in placements
        if placement.courseId in course_ids
    ]
    historical_matched = []
    if not matched and not matched_placements:
        try:
            historical = run_async(
                client.search_historical_timetable(semester_code=semester_code, keyword=teacher_name)
            )
        except Exception as exc:
            return ToolReply("查询失败，请稍后重试。", status="failed")
        historical_matched = [
            entry
            for entry in historical
            if entry.teacherName and teacher_name in entry.teacherName
        ]
    if not matched and not matched_placements and not historical_matched:
        return f"未找到 {teacher_name} 在 {semester_code} 学期的课程安排。"
    result = _format_combined_results(
        matched,
        historical_matched,
        semester_code,
        matched_placements,
        _course_map(matched),
    )
    return _resolution_note(resolution) + result


@tool
def query_class_schedule(class_name: str, semester_code: str) -> str:
    """查询某个班级在一个学期内的课程安排。
        当用户询问具体班级的课表时使用此功能。
        参数：
        class_name：班级名称，例如"软件工程1班"。
        semester_code：学期代码，例如"2025-2026-2"。
    """
    client = get_backend_client()
    resolution = None
    try:
        resolution = run_async(client.resolve_entity("class", class_name, semester_code))
    except Exception:
        resolution = None
    if resolution is not None:
        if resolution.status == "ambiguous":
            return ToolReply(_format_entity_candidates("班级", class_name, resolution), status="collecting", missing_slots=["class_name"])
        if resolution.canonicalName:
            class_name = resolution.canonicalName

    try:
        plan = run_async(client.get_plan_schedule(semester_code))
    except Exception as exc:
        return ToolReply("查询失败，请稍后重试。", status="failed")
    if plan is not None and plan.itemCount:
        matches = [
            item
            for item in plan.placements
            if item.className and class_name in item.className
        ]
        if matches:
            return _resolution_note(resolution) + _format_plan_placements(plan, matches)
        return (
            f"最新排课方案 {plan.planName or ''}（v{plan.versionNo or '-'}，共 {plan.itemCount} 条）中"
            f"没有 {class_name} 的上课记录。"
        )

    try:
        courses = _fetch_semester_courses(client, semester_code, class_name)
        placements = run_async(client.get_schedule(semester_code))
    except Exception as exc:
        return ToolReply("查询失败，请稍后重试。", status="failed")

    matched = []
    for course in courses:
        if course.classGroup and class_name in course.classGroup:
            matched.append(course)
        elif any(class_name in cg for cg in course.classGroups):
            matched.append(course)

    seen: set[int] = set()
    unique = []
    for course in matched:
        cid = course.id
        if cid is not None and cid not in seen:
            seen.add(cid)
            unique.append(course)
    course_ids = {course.id for course in unique if course.id is not None}
    matched_placements = [
        placement for placement in placements
        if (placement.className and class_name in placement.className)
        or placement.courseId in course_ids
    ]

    historical_matched = []
    if not unique and not matched_placements:
        try:
            historical = run_async(
                client.search_historical_timetable(semester_code=semester_code, keyword=class_name)
            )
        except Exception as exc:
            return ToolReply("查询失败，请稍后重试。", status="failed")
        historical_matched = [
            entry
            for entry in historical
            if (entry.classGroup and class_name in entry.classGroup)
        ]

    if not unique and not matched_placements and not historical_matched:
        return f"未找到班级 {class_name} 在 {semester_code} 学期的课程安排。"
    result = _format_combined_results(
        unique,
        historical_matched,
        semester_code,
        matched_placements,
        _course_map(unique),
    )
    return _resolution_note(resolution) + result


@tool
def search_courses(semester_code: str, keyword: str = "") -> str:
    """Search courses by keyword for a semester.

    Use this when the user wants to find courses by name, teacher, or keyword.
    Args:
        semester_code: Semester code, such as "2025-2026-2".
        keyword: Optional keyword. Use an empty string to list courses.
    """
    client = get_backend_client()
    try:
        result = run_async(
            client.list_courses(semester=semester_code, keyword=keyword, page_size=200)
        )
    except Exception as exc:
        return ToolReply("查询失败，请稍后重试。", status="failed")

    historical = []
    if not result.records:
        try:
            historical = run_async(
                client.search_historical_timetable(semester_code=semester_code, keyword=keyword)
            )
        except Exception as exc:
            return ToolReply("查询失败，请稍后重试。", status="failed")

    if not result.records and not historical:
        return f"在 {semester_code} 学期未找到匹配的课程。"

    excluded_map = {}
    try:
        settings = run_async(client.get_schedule_exclusions(semester_code))
        excluded_map = {
            item.courseId: bool(item.automatic)
            for item in settings.courses
            if item.excluded and item.courseId is not None
        }
    except Exception:
        excluded_map = {}

    return _format_combined_results(
        result.records, historical, semester_code, excluded_map=excluded_map)


def describe_course_query_tools() -> str:
    return (
        "Use query_teacher_schedule, query_class_schedule, and search_courses "
        "for schedule or course data queries."
    )


def _resolution_note(resolution) -> str:
    if resolution is not None and resolution.note:
        return resolution.note + "\n"
    return ""


def _format_entity_candidates(label: str, query: str, resolution) -> str:
    candidates = []
    for item in resolution.candidates:
        extra = f"（{item.gradeYear}级）" if item.gradeYear else ""
        candidates.append(f"{item.name}{extra}")
    if not candidates:
        return f"未找到{label}：{query}"
    lines = [f"我找到多个可能的{label}：{query}。请确认具体是哪一个："]
    lines.extend(f"- {name}" for name in candidates)
    if label == "班级":
        lines.append("可以回复完整名称，例如“2024级软件工程1班”。")
    else:
        lines.append("请回复更完整的姓名。")
    return "\n".join(lines)


def _format_plan_placements(plan, placements) -> str:
    lines = [
        f"最新排课方案：{plan.planName or '-'}（v{plan.versionNo or '-'}，共 {plan.itemCount} 条）"
    ]
    for item in sorted(
        placements,
        key=lambda value: (value.dayOfWeek or 99, value.startUnit or 99, value.className or ""),
    ):
        day = item.day or _day_name(item.dayOfWeek)
        span = item.span or 1
        if item.startUnit:
            end = item.startUnit + span - 1
            period = (
                f"第{item.startUnit}节"
                if end == item.startUnit
                else f"第{item.startUnit}-{end}节"
            )
        else:
            period = "-"
        lines.append(
            f"  {day} {period} | {item.courseName or '-'} | 教师: {item.teacherName or '-'} | "
            f"班级: {item.className or '-'} | {item.weeksText or '-'}"
        )
    return "\n".join(lines)


def _day_name(day_of_week) -> str:
    names = {1: "周一", 2: "周二", 3: "周三", 4: "周四", 5: "周五", 6: "周六", 7: "周日"}
    return names.get(day_of_week, "-")


def teacher_weekday_answer(teacher_name: str, semester_code: str, weekday_text: str) -> str | None:
    client = get_backend_client()
    try:
        resolution = run_async(client.resolve_entity("teacher", teacher_name, semester_code))
        canonical = (resolution.canonicalName or teacher_name) if resolution is not None else teacher_name
        plan = run_async(client.get_plan_schedule(semester_code))
    except Exception:
        return None
    if plan is None or not plan.itemCount:
        return None
    matches = [
        item for item in plan.placements
        if item.teacherName and canonical in item.teacherName
    ]
    if not matches:
        return None
    day_number = {
        "周一": 1, "周二": 2, "周三": 3, "周四": 4, "周五": 5, "周六": 6, "周日": 7,
    }.get(weekday_text)
    if day_number is None:
        return None
    day_matches = [item for item in matches if item.dayOfWeek == day_number]
    prefix = f"{canonical}老师"
    if resolution is not None and resolution.note:
        prefix += f"（{resolution.note}）"
    if day_matches:
        return prefix + f"{weekday_text}有课：\n" + _format_plan_placements(plan, day_matches).split("\n", 1)[-1]
    return (
        prefix + f"{weekday_text}没有课。当前方案中的安排：\n"
        + _format_plan_placements(plan, matches).split("\n", 1)[-1]
    )


def _format_course_results(courses, excluded_map=None) -> str:
    """Format CourseVO list for display."""
    lines = [f"共 {len(courses)} 门课程："]
    for course in courses:
        name = course.name or "-"
        teacher = course.teacher or "-"
        class_groups = ", ".join(course.classGroups) if course.classGroups else (course.classGroup or "-")
        semester = course.semesterCode or "-"
        duration = f"{course.duration}学时" if course.duration else "-"
        weeks = course.weeks or "-"
        cid = f"courseId={course.id}" if course.id is not None else "courseId=-"
        status = ""
        if excluded_map is not None and course.id in excluded_map:
            status = " | 已排除（系统自动）" if excluded_map[course.id] else " | 已排除（手动）"
        lines.append(
            f"  【{name}】学期: {semester} | 教师: {teacher} | 班级: {class_groups} | "
            f"学时: {duration} | 周数: {weeks} | {cid}{status}"
        )
    return "\n".join(lines)


def _fetch_semester_courses(client, semester_code: str, keyword: str = ""):
    keyword_result = run_async(
        client.list_courses(semester=semester_code, keyword=keyword, page_size=200)
    )
    if keyword_result.records:
        return list(keyword_result.records)
    all_result = run_async(
        client.list_courses(semester=semester_code, keyword="", page_size=1000)
    )
    return list(all_result.records)


def _course_map(courses):
    return {course.id: course for course in courses if course.id is not None}


def _format_combined_results(
    courses,
    historical_entries,
    semester_code: str,
    placements=None,
    courses_by_id=None,
    excluded_map=None,
) -> str:
    lines = [f"{semester_code} 学期查询结果："]
    if courses:
        lines.append(f"\n当前课程库（{len(courses)} 门）：")
        lines.extend(_format_course_results(courses, excluded_map).splitlines()[1:])
    if placements:
        lines.append(f"\n当前已排课表（{len(placements)} 条上课记录）：")
        lines.extend(_format_saved_placements(placements, courses_by_id or {}).splitlines()[1:])
    if historical_entries:
        grouped = _group_historical_entries(historical_entries)
        lines.append(f"\n历史课表（{len(grouped)} 门课程，{len(historical_entries)} 条上课记录）：")
        for item in grouped.values():
            class_groups = "、".join(item["class_groups"]) or "-"
            times = "；".join(item["times"]) or "-"
            weeks = "、".join(item["weeks"]) or "-"
            lines.append(
                f"  【{item['course_name']}】教师: {item['teacher_name']} | 班级: {class_groups} | "
                f"周数: {weeks} | 时间: {times} | 来源: 历史课表"
            )
    return "\n".join(lines)


def _format_saved_placements(placements, courses_by_id) -> str:
    day_order = {"周一": 1, "周二": 2, "周三": 3, "周四": 4, "周五": 5, "周六": 6, "周日": 7}
    lines = [f"共 {len(placements)} 条上课记录："]
    for placement in sorted(placements, key=lambda item: (day_order.get(item.day or "", 99), item.startUnit or 0)):
        course = courses_by_id.get(placement.courseId)
        course_name = getattr(course, "name", None) or f"courseId={placement.courseId}"
        teacher = getattr(course, "teacher", None) or "-"
        class_name = placement.className or "-"
        start = placement.startUnit
        span = placement.span or 1
        period = f"第{start}-{start + span - 1}节" if start else "-"
        lines.append(
            f"  {placement.day or '-'} {period} | {course_name} | 教师: {teacher} | "
            f"班级: {class_name} | courseId={placement.courseId or '-'}"
        )
    return "\n".join(lines)


def _group_historical_entries(entries):
    grouped = {}
    for entry in entries:
        key = (
            entry.courseName or "-",
            entry.teacherName or "-",
            entry.weeksText or "-",
        )
        if key not in grouped:
            grouped[key] = {
                "course_name": key[0],
                "teacher_name": key[1],
                "weeks": [],
                "class_groups": [],
                "times": [],
            }
        item = grouped[key]
        _append_unique(item["weeks"], entry.weeksText)
        _append_unique(item["class_groups"], entry.classGroup)
        _append_unique(item["times"], _format_historical_time(entry))
    return grouped


def _append_unique(values: list[str], value: str | None) -> None:
    if value and value not in values:
        values.append(value)


def _format_historical_time(entry) -> str | None:
    if not entry.dayOfWeek or not entry.startUnit or not entry.spanUnits:
        return None
    day_names = {1: "周一", 2: "周二", 3: "周三", 4: "周四", 5: "周五", 6: "周六", 7: "周日"}
    end_unit = entry.startUnit + entry.spanUnits - 1
    return f"{day_names.get(entry.dayOfWeek, f'周{entry.dayOfWeek}')} 第{entry.startUnit}-{end_unit}节"


def _format_schedule(lessons) -> str:
    """Format PlacementDTO or LessonAssignmentVO list for display."""
    day_names = {1: "周一", 2: "周二", 3: "周三", 4: "周四", 5: "周五"}
    lines = [f"共 {len(lessons)} 条排课记录："]
    for lesson in sorted(lessons, key=lambda item: (item.dayOfWeek or 0, item.startUnit or 0)):
        day = day_names.get(lesson.dayOfWeek, f"周{lesson.dayOfWeek}")
        period = (
            f"第{lesson.startUnit}-{lesson.startUnit + lesson.spanUnits - 1}节"
            if lesson.startUnit and lesson.spanUnits
            else "-"
        )
        course = getattr(lesson, "courseName", None) or "-"
        teacher = getattr(lesson, "teacherName", None) or "-"
        lesson_id_val = getattr(lesson, "lessonId", None) or getattr(lesson, "id", None)
        lesson_id = f"lessonId={lesson_id_val}" if lesson_id_val is not None else "lessonId=-"
        lines.append(f"  {day} {period} | {course} | {teacher} | {lesson_id}")
    return "\n".join(lines)
