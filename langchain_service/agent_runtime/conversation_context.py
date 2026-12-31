"""Apply remembered intent only to a matching fresh native read, never as evidence."""
import re


def dialogue_restates_timetable(text):
    return bool(re.search(r'(?:周[一二三四五六日天]|星期[一二三四五六日天])\s*第?\s*[0-9一二三四五六七八九十]+\s*(?:[-–至到]\s*[0-9一二三四五六七八九十]+)?\s*节|连续\s*[0-9一二三四五六七八九十]+\s*节|(?:备选|共|合计|总计)\s*[0-9一二三四五六七八九十]+\s*(?:[:：个项门课节])', text))


def read_matches(scope, result):
    if not isinstance(scope, dict) or not isinstance(result, dict) or result.get('status') not in {'ok', 'empty'}:
        return False
    current = result.get('scope', {})
    if not isinstance(current, dict) or not scope.get('semester_code'):
        return False
    if current.get('semester_code') != scope['semester_code'] or current.get('source', 'saved') != scope.get('source', 'saved'):
        return False
    if current.get('draft_slot', 0) != scope.get('draft_slot', 0):
        return False
    facts = result.get('facts', {})
    rows = [row for key in ('course_overview', 'placements') for row in facts.get(key, []) if isinstance(row, dict)]
    filters = {key: scope[key] for key in ('class_name', 'course_name', 'teacher_name') if scope.get(key)}
    if not filters:
        return False
    return all(current.get(key) == value for key, value in filters.items()) or any(all(row.get(key) == value for key, value in filters.items()) for row in rows)


def remembered_type(context, result):
    memory = context.get('task_memory', {}).get('active_task', {})
    candidates = [context.get('task_selection', {}), memory]
    facts = result.get('facts', {})
    rows = [row for key in ('course_overview', 'placements') for row in facts.get(key, []) if isinstance(row, dict)]
    for selected in candidates:
        if not isinstance(selected, dict) or not read_matches(selected.get('scope'), result):
            continue
        kind = selected.get('task_type')
        types = {row.get('task_type') for row in rows if all(row.get(key) == selected['scope'][key] for key in ('class_name', 'course_name') if selected['scope'].get(key))}
        if kind in {'theory', 'experimental_practical'} and kind in types:
            return kind
        if kind == 'both' and {'theory', 'experimental_practical'}.issubset(types):
            return kind
    return None


def remembered_goal(context, result):
    active = context.get('task_memory', {}).get('active_task', {})
    if isinstance(active, dict) and read_matches(active.get('scope'), result):
        return active.get('goal') or active.get('original_request') or ''
    if read_matches(context.get('query_task'), result):
        return context.get('pending_request', '')
    return ''
