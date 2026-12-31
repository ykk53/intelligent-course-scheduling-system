"""Lossless model projection of repeated daily metric names; backend facts stay intact."""
from copy import deepcopy
import json


def model_tool_payload(result):
    def visit(value):
        if isinstance(value, list):
            records = [visit(item) for item in value]
            if len(records) >= 2 and all(isinstance(row, dict) for row in records):
                columns = list(records[0])
                if columns and all(set(row) == set(columns) for row in records):
                    table = {"columns": columns, "rows": [[row[column] for column in columns] for row in records]}
                    compact = lambda item: json.dumps(item, ensure_ascii=False, separators=(",", ":"))
                    if len(compact(table).encode("utf-8")) < len(compact(records).encode("utf-8")):
                        return table
            return records
        if isinstance(value, dict):
            return {key: visit(item) for key, item in value.items()}
        return value

    # Project only native facts. References, scopes, status and errors keep their wire shape.
    output = deepcopy(result)
    if isinstance(output, dict) and isinstance(output.get("facts"), dict):
        output["facts"] = visit(output["facts"])
    return output


class ModelToolPayloads:
    """Request-local reuse of exact metadata; referenced current-turn messages are retained."""
    def __init__(self):
        self._metadata = {}
        self._clauses = set()
        self._full_reads = set()
        self._ordinal = 0

    def project(self, result, tool=None):
        projected_input=result
        if tool=="read_timetable" and isinstance(result,dict) and "reply_facts" in result.get("facts",{}):
            projected_input=deepcopy(result)
            keys={"row_ref","course_id","course_name","class_name","teacher_name","day","start_period","period_count","task_type","teaching_class","joint_classes"}
            projected_input["facts"]["placements"]=[{key:value for key,value in row.items() if key in keys} for row in projected_input["facts"].get("placements",[])]
            rows = projected_input['facts']['placements']
            if len(rows) > 12:
                # Lift identical per-row values once, then use a rectangular table.
                # This preserves every native value and reference without repeating
                # the same class/joint-class names throughout a complete class read.
                columns = set().union(*(row.keys() for row in rows))
                common = {key: rows[0][key] for key in columns if key in rows[0]
                          and key not in {'row_ref', 'course_id'} and all(key in row and row[key] == rows[0][key] for row in rows)}
                if common:
                    projected_input['facts']['common_placement_fields'] = common
                remaining = sorted(columns - common.keys())
                projected_input['facts']['placements'] = [{key: row.get(key) for key in remaining} for row in rows]
            # Full row values remain available, and Java retains every factual
            # clause. A large class does not need a prose copy of every row.
            if len(projected_input['facts']['placements']) > 12 and not any(result.get('scope', {}).get(key) for key in ('course_name', 'course_id')):
                course_clauses = 0
                selected = []
                for clause in projected_input['facts']['reply_facts']:
                    if clause.get('kind') == 'course_block':
                        course_clauses += 1
                        if course_clauses > 2:
                            continue
                    selected.append(clause)
                projected_input['facts']['reply_facts'] = selected
            if projected_input['facts'].get('read_coverage', {}).get('rows_complete') is True:
                self._full_reads.add(projected_input.get('source_ref'))
        if tool == 'analyze_timetable' and isinstance(result, dict) and 'reply_facts' in result.get('facts', {}):
            projected_input = deepcopy(result)
            for key in ('course_overview', 'overview_truncated'):
                projected_input['facts'].pop(key, None)
            if result.get('source_ref') in self._full_reads and not any(result.get('scope', {}).get(key) for key in ('course_name', 'course_id')):
                projected_input['facts']['reply_facts'] = [clause for clause in projected_input['facts']['reply_facts'] if clause.get('kind') != 'course_block']
        if isinstance(projected_input, dict) and 'reply_facts' in projected_input.get('facts', {}):
            projected_input = deepcopy(projected_input)
            clauses = []
            for clause in projected_input['facts']['reply_facts']:
                identity = (projected_input.get('source_ref'), clause.get('kind'), clause.get('text'), clause.get('row_ref'))
                if identity not in self._clauses:
                    self._clauses.add(identity)
                    clauses.append(clause)
            projected_input['facts']['reply_facts'] = clauses
        output = model_tool_payload(projected_input)
        facts = output.get("facts") if isinstance(output, dict) else None
        if not isinstance(facts, dict):
            return output
        # Java retains the complete frozen facts for rendering/validation. Reading rows
        # needs neither a duplicate overview nor the full analysis metric tree; the
        # explicit analysis tool remains available when the user asks for statistics.
        if tool == "read_timetable":
            narrow_course = any(result.get('scope', {}).get(key) for key in ('course_name', 'course_id'))
            keep_analysis = facts.get('read_coverage', {}).get('rows_complete') is True and not narrow_course
            omitted = ['course_overview', 'overview_truncated']
            if not keep_analysis:
                omitted += ['analysis', 'metric_glossary', 'metric_definitions', 'distribution_definition', 'daily_consecutive_definition']
            for key in omitted:
                facts.pop(key, None)
            if narrow_course and isinstance(facts.get('reply_facts'), dict):
                table=facts['reply_facts']
                if 'kind' in table.get('columns', []):
                    position=table['columns'].index('kind')
                    table['rows']=[row for row in table['rows'] if row[position] not in {'daily_load','daily_totals','distribution','overlaps'}]
            elif narrow_course and isinstance(facts.get('reply_facts'), list):
                facts['reply_facts']=[item for item in facts['reply_facts'] if item.get('kind') not in {'daily_load','daily_totals','distribution','overlaps'}]
            facts["statistics_tool"] = "analyze_timetable"
        self._ordinal += 1
        payload_id = "payload-" + str(self._ordinal)
        output["payload_id"] = payload_id
        for key in ("analysis", "rules", "metric_glossary", "metric_definitions", "period_part_boundaries", "limitations", "distribution_definition", "daily_consecutive_definition"):
            if key not in facts:
                continue
            value = facts[key]
            encoded = json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(",", ":"))
            identity = (key, encoded)
            previous = self._metadata.get(identity)
            if previous is not None:
                reference = {"reuse_tool_result_field": {"payload_id": previous, "path": ["facts", key]}}
                if len(json.dumps(reference, separators=(",", ":")).encode("utf-8")) < len(encoded.encode("utf-8")):
                    facts[key] = reference
            else:
                self._metadata[identity] = payload_id
        return output
