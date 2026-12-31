import json
import unittest
from types import SimpleNamespace
from pydantic import ValidationError

from agent_runtime.deepseek_schema import strict_tool_definitions
from agent_runtime.llm import _create_llm
from agent_runtime.v3_models import TimetableArguments, StatePatch
from agent_runtime.v3_runtime import tool_definitions


class StrictSchemaTests(unittest.TestCase):
    def test_repeated_explanations_are_retained_once_without_changing_parameter_constraints(self):
        schema = {"type": "object", "properties": {
            "description": {"type": "string", "description": "same rule"},
            "other": {"type": "integer", "minimum": 0, "maximum": 7, "description": "same rule"}}}
        original = [{"type": "function", "function": {"name": "read", "description": "function role", "parameters": schema}}]
        wire = strict_tool_definitions(original)[0]["function"]
        properties = wire["parameters"]["properties"]
        self.assertEqual("same rule", properties["description"]["description"])
        self.assertNotIn("description", properties["other"])
        self.assertEqual((0, 7), (properties["other"]["minimum"], properties["other"]["maximum"]))
        self.assertEqual("function role", wire["description"])
        self.assertEqual("same rule", schema["properties"]["other"]["description"])

    def test_nested_submission_and_comparison_are_explicit_and_closed_on_the_wire(self):
        tools = strict_tool_definitions(tool_definitions())
        final = next(t for t in tools if t["function"]["name"] == "submit_result")["function"]["parameters"]
        state = final["properties"]["state_patch"]
        self.assertEqual("object", state["type"])
        self.assertFalse(state["additionalProperties"])
        self.assertEqual(set(state["properties"]), set(state["required"]))
        compared = next(t for t in tools if t["function"]["name"] == "compare_timetables")["function"]["parameters"]
        self.assertEqual("object", compared["properties"]["left"]["type"])
        self.assertFalse(compared["properties"]["right"]["additionalProperties"])
        self.assertNotIn('"$ref"', json.dumps(tools))
        self.assertNotIn('"$defs"', json.dumps(tools))

    def test_recursive_schema_is_rejected_instead_of_expanded_without_a_bound(self):
        tool = {"type": "function", "function": {"name": "bad", "parameters": {
            "type": "object", "$defs": {"node": {"type": "object", "properties": {"child": {"$ref": "#/$defs/node"}}}},
            "properties": {"root": {"$ref": "#/$defs/node"}}}}}
        with self.assertRaises(ValueError):
            strict_tool_definitions([tool])

    def test_schema_annotations_do_not_delete_parameters_with_reserved_names(self):
        tools = [{"type": "function", "function": {"name": "example", "parameters": {
            "type": "object", "properties": {"title": {"type": "string", "maxLength": 10},
                                             "default": {"type": "integer", "minimum": 1}}}}}]
        schema = strict_tool_definitions(tools)[0]["function"]["parameters"]
        self.assertEqual({"title", "default"}, set(schema["properties"]))
        self.assertNotIn("maxLength", schema["properties"]["title"])
        self.assertEqual(1, schema["properties"]["default"]["minimum"])

    def test_all_nested_objects_are_closed_and_required_without_mutating_local_schema(self):
        original = tool_definitions()
        before = json.dumps(original)
        adapted = strict_tool_definitions(original)
        self.assertEqual(before, json.dumps(original))
        def walk(value):
            if isinstance(value, list):
                for item in value:
                    walk(item)
            elif isinstance(value, dict):
                self.assertFalse(set(value).intersection({"minLength", "maxLength", "minItems", "maxItems", "title", "default"}))
                if value.get("type") == "object":
                    self.assertEqual(set(value.get("properties", {})), set(value["required"]))
                    self.assertIs(False, value["additionalProperties"])
                for item in value.values():
                    walk(item)
        for tool in adapted:
            self.assertIs(True, tool["function"]["strict"])
            walk(tool["function"]["parameters"])

    def test_removed_vendor_hints_do_not_weaken_actual_local_input_validation(self):
        strict_tool_definitions(tool_definitions())
        with self.assertRaises(ValidationError):
            TimetableArguments(semester_code="2038-2039-1", class_name="x" * 101)
        with self.assertRaises(ValidationError):
            StatePatch(preferences=["p"] * 11)
        with self.assertRaises(ValidationError):
            TimetableArguments(semester_code="2038-2039-1", course_id=0)

    def test_beta_endpoint_only_applies_to_explicit_v3_deepseek_configuration(self):
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_api_key="test-key", deepseek_model="test-model",
                                   llm_temperature=0.1, agent_runtime_strict_tools="enabled", agent_runtime_thinking="disabled")
        v3 = _create_llm(settings, runtime_v3=True)
        legacy = _create_llm(settings)
        self.assertEqual("https://api.deepseek.com/beta", v3.openai_api_base)
        self.assertEqual("https://api.deepseek.com/v1", legacy.openai_api_base)
        self.assertEqual(4096, v3.max_tokens)
        self.assertEqual(0, v3.max_retries)
        settings.llm_provider = "zhipu"
        with self.assertRaisesRegex(ValueError, "DeepSeek adapter"):
            _create_llm(settings, runtime_v3=True)


if __name__ == "__main__":
    unittest.main()
