import copy
import unittest

from agent_runtime.tool_payload import ModelToolPayloads, model_tool_payload


class ToolPayloadTest(unittest.TestCase):
    def test_read_projection_preserves_rows_authority_and_java_facts_without_duplicate_analysis(self):
        native={"facts":{"analysis":{"itemCount":26},"course_overview":[{"course_id":7}],"overview_truncated":True,"placements":[{"course_id":7,"row_ref":"row:actual"}]},"source_ref":"source:actual","evidence_refs":["ev:actual"]}
        before=copy.deepcopy(native)
        projected=ModelToolPayloads().project(native,tool="read_timetable")
        self.assertEqual(native,before)
        self.assertEqual(projected["source_ref"],native["source_ref"])
        self.assertEqual(projected["evidence_refs"],native["evidence_refs"])
        self.assertEqual(projected["facts"]["placements"],native["facts"]["placements"])
        self.assertNotIn("analysis",projected["facts"])
        self.assertNotIn("course_overview",projected["facts"])
        self.assertEqual(projected["facts"]["statistics_tool"],"analyze_timetable")
        self.assertIn("analysis",ModelToolPayloads().project(native,tool="analyze_timetable")["facts"])
    def test_course_rows_keep_actual_row_references_and_every_value(self):
        records = [{"row_ref": "row:"+str(index), "placement_id": index+100, "course_id": index+200,
                    "class_name": "验收241", "course_name": "课程"+str(index), "teacher_name": None,
                    "start_period": index+1, "period_count": 2} for index in range(3)]
        native = {"facts": {"placements": records}, "source_ref": "source:actual"}
        table = model_tool_payload(native)["facts"]["placements"]
        self.assertEqual([dict(zip(table["columns"], row)) for row in table["rows"]], records)
        self.assertEqual(native["facts"]["placements"], records)

    def metric(self, value):
        return {"facts": {"analysis": {"dailyLoads": [
            {"day": day, "classBlockCount": value if day == 1 else 0, "classPeriodCount": day,
             "occupiedPeriods": [day], "longestConsecutivePeriodCount": 1, "partLoads": [],
             "unmappedPeriodCount": 0, "dayName": str(day)} for day in range(1, 8)]}},
            "scope": {"day": 0}, "source_ref": "source:a", "evidence_refs": ["ev:a"], "truncated": False}

    def test_all_daily_values_and_order_survive_without_mutating_native_result(self):
        native = self.metric(None)
        before = copy.deepcopy(native)
        projected = model_tool_payload(native)
        table = projected["facts"]["analysis"]["dailyLoads"]
        restored = [dict(zip(table["columns"], row)) for row in table["rows"]]
        self.assertEqual(restored, before["facts"]["analysis"]["dailyLoads"])
        self.assertEqual(native, before)
        for key in ("scope", "source_ref", "evidence_refs", "truncated"):
            self.assertEqual(projected[key], before[key])

    def test_comparison_sides_keep_distinct_values(self):
        native = {"facts": {"left": self.metric(1), "right": self.metric(3)}}
        result = model_tool_payload(native)
        left = result["facts"]["left"]["facts"]["analysis"]["dailyLoads"]
        right = result["facts"]["right"]["facts"]["analysis"]["dailyLoads"]
        self.assertEqual(left["columns"], right["columns"])
        column = left["columns"].index("classBlockCount")
        self.assertEqual((left["rows"][0][column], right["rows"][0][column]), (1, 3))

    def test_heterogeneous_and_single_day_records_keep_shape(self):
        for days in ([], [{"day": 1}], [{"day": 1}, {"day": 2, "extra": None}]):
            native = {"facts": {"analysis": {"dailyLoads": days}}}
            self.assertEqual(model_tool_payload(native), native)

    def test_exact_comparison_direction_and_nulls_survive_columnar_representation(self):
        records = [{"metric": str(index), "left": index, "right": 2, "right_minus_left": 2-index,
                    "relation": "equal" if index == 2 else "left_higher" if index > 2 else "right_higher",
                    "label": None, "unit": "节"} for index in range(7)]
        native = {"facts": {"metric_comparisons": records}}
        table = model_tool_payload(native)["facts"]["metric_comparisons"]
        self.assertEqual([dict(zip(table["columns"], row)) for row in table["rows"]], records)

    def test_only_exact_same_metadata_is_reused_and_reference_is_to_retained_original(self):
        native = self.metric(1)
        native["facts"]["metric_definitions"] = {"periods": "actual units; " * 30}
        payloads = ModelToolPayloads()
        first = payloads.project(native)
        second = payloads.project(native)
        third = payloads.project(native)
        expected = {"reuse_tool_result_field": {"payload_id": "payload-1", "path": ["facts", "metric_definitions"]}}
        self.assertEqual(second["facts"]["metric_definitions"], expected)
        self.assertEqual(third["facts"]["metric_definitions"], expected)
        self.assertEqual(first["facts"]["metric_definitions"], native["facts"]["metric_definitions"])
        changed = copy.deepcopy(native)
        changed["facts"]["metric_definitions"]["periods"] += "changed"
        self.assertEqual(payloads.project(changed)["facts"]["metric_definitions"], changed["facts"]["metric_definitions"])

    def test_request_instances_do_not_reuse_another_requests_metadata(self):
        native = {"facts": {"limitations": ["only selected scope " * 30]}}
        ModelToolPayloads().project(native)
        self.assertEqual(ModelToolPayloads().project(native)["facts"], native["facts"])

    def test_large_class_keeps_every_native_row_without_repeating_each_prose_clause(self):
        rows = [{'row_ref': f'row:{i}', 'course_id': i, 'day': 1, 'start_period': 1, 'period_count': 1} for i in range(26)]
        clauses = [{'fact_ref': f'fact:{i}', 'kind': 'course_block', 'text': f'课程{i}', 'row_ref': f'row:{i}'} for i in range(26)]
        native = {'source_ref': 'source:a', 'scope': {'class_name': '甲班'}, 'facts': {'placements': rows, 'reply_facts': clauses}}
        projected = ModelToolPayloads().project(native, tool='read_timetable')['facts']
        self.assertEqual(26, len(projected['placements']['rows']))
        self.assertEqual(2, len(projected['reply_facts']['rows']))
        self.assertEqual(26, len(native['facts']['reply_facts']))

    def test_clause_reuse_is_bound_to_the_same_current_source(self):
        first = {'source_ref': 'source:a', 'facts': {'reply_facts': [{'fact_ref': 'fact:1', 'kind': 'daily_load', 'text': '周一合计5课时'}]}}
        second = copy.deepcopy(first); second['facts']['reply_facts'][0]['fact_ref'] = 'fact:2'
        other = copy.deepcopy(second); other['source_ref'] = 'source:b'
        payloads = ModelToolPayloads()
        self.assertEqual(1, len(payloads.project(first)['facts']['reply_facts']))
        self.assertEqual([], payloads.project(second)['facts']['reply_facts'])
        self.assertEqual(1, len(payloads.project(other)['facts']['reply_facts']))

    def test_full_scoped_read_and_analysis_reuse_exact_metrics_without_losing_values(self):
        native = self.metric(26)
        native['facts'].update({'read_coverage': {'rows_complete': True}, 'placements': [], 'reply_facts': []})
        payloads = ModelToolPayloads()
        first = payloads.project(native, tool='read_timetable')
        second = payloads.project(native, tool='analyze_timetable')
        self.assertIn('dailyLoads', first['facts']['analysis'])
        self.assertEqual({'reuse_tool_result_field': {'payload_id': 'payload-1', 'path': ['facts', 'analysis']}}, second['facts']['analysis'])
        changed = copy.deepcopy(native)
        changed['facts']['analysis']['dailyLoads'][0]['classPeriodCount'] = 99
        self.assertIn('dailyLoads', payloads.project(changed, tool='analyze_timetable')['facts']['analysis'])

    def test_repeated_class_and_joint_names_are_shared_without_losing_rows_or_refs(self):
        rows = [{'row_ref': f'row:{i}', 'course_id': i, 'class_name': '计算机（师范）241', 'joint_classes': ['计算机（师范）241'], 'day': i % 5 + 1} for i in range(26)]
        native = {'source_ref': 'source:a', 'facts': {'placements': rows, 'reply_facts': []}}
        projected = ModelToolPayloads().project(native, tool='read_timetable')['facts']
        table = projected['placements']
        restored = [{**projected['common_placement_fields'], **dict(zip(table['columns'], row))} for row in table['rows']]
        self.assertEqual(rows, restored)
        self.assertEqual(rows, native['facts']['placements'])


if __name__ == "__main__":
    unittest.main()
