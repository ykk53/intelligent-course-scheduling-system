"""Collect small, scoped native pages without spending an LLM round per page.

Every page is still a real authorized backend read. References never cross native
source versions. Larger scopes remain explicitly paginated within the same budget.
"""
from copy import deepcopy


async def collect_timetable_pages(first, arguments, fetch_next, *, max_pages=3):
    scope = first.get('scope', {})
    if (first.get('status') != 'ok' or not first.get('source_ref') or not first.get('source_version')
            or not any(scope.get(key) for key in ('class_name', 'teacher_name', 'course_name', 'course_id'))):
        return first
    output = deepcopy(first)
    facts = output.get('facts', {})
    rows = facts.get('placements')
    if not isinstance(rows, list):
        return first
    start = facts.get('cursor')
    total = facts.get('total_matching')
    if not isinstance(start, int) or not isinstance(total, int):
        return first
    pages = 1
    while output.get('truncated') and pages < max_pages:
        cursor = output.get('next_cursor')
        if not isinstance(cursor, int) or cursor != start + len(rows) or cursor <= start:
            break
        page = await fetch_next({**arguments, 'source_ref': first['source_ref'], 'cursor': cursor})
        if page is None:  # Shared time/tool budget exhausted; do not pretend completion.
            break
        if page.get('status') not in {'ok', 'empty'}:
            return page
        next_facts = page.get('facts', {})
        next_rows = next_facts.get('placements')
        if (page.get('source_ref') != first['source_ref'] or page.get('source_version') != first['source_version']
                or page.get('scope') != first.get('scope') or next_facts.get('cursor') != cursor
                or next_facts.get('total_matching') != total or not isinstance(next_rows, list)
                or not next_rows or cursor + len(next_rows) > total
                or len({row.get('row_ref') for row in rows + next_rows if row.get('row_ref')})
                != sum(bool(row.get('row_ref')) for row in rows + next_rows)):
            return {'status': 'stale', 'facts': {}, 'evidence_refs': [],
                    'error': {'code': 'pagination_source_changed'}}
        rows.extend(next_rows)
        output['evidence_refs'] = list(dict.fromkeys(output.get('evidence_refs', []) + page.get('evidence_refs', [])))
        # Keep native clauses once per meaning; retain their real proof bindings.
        clauses = {(item.get('kind'), item.get('text')): item
                   for item in facts.get('reply_facts', []) + next_facts.get('reply_facts', [])}
        facts['reply_facts'] = list(clauses.values())
        output['truncated'] = page.get('truncated', False)
        output['next_cursor'] = page.get('next_cursor')
        pages += 1
    facts['read_coverage'] = {**facts.get('read_coverage', {}), 'pages_read': pages,
                              'returned_rows': len(rows), 'row_start': start,
                              'rows_complete': start == 0 and len(rows) == total and not output.get('truncated')}
    return output
