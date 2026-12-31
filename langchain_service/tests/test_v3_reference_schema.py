import unittest
from copy import deepcopy
from unittest.mock import patch
from langchain_core.messages import AIMessage

from agent_runtime.reference_schema import reference_bound_definitions
from agent_runtime.v3_runtime import invoke, tool_definitions
from config import get_settings
from test_runtime_v3 import Backend, Model, request, call, submit


class ReferenceSchemaTests(unittest.IsolatedAsyncioTestCase):
    def test_advice_uses_pair_proof_while_final_citations_keep_both_sides(self):
        bound=reference_bound_definitions(tool_definitions(), {"ev:left","ev:right","ev:pair"}, set(), advice_evidence={"ev:pair"})
        schema=next(t for t in bound if t["function"]["name"]=="submit_result")["function"]["parameters"]
        self.assertEqual(["ev:pair"],schema["$defs"]["ConditionalAdvice"]["properties"]["evidence_ref"]["anyOf"][0]["enum"])
        self.assertEqual({"ev:left","ev:right","ev:pair"},set(schema["properties"]["evidence_refs"]["items"]["enum"]))
    def test_choices_are_current_server_references_and_the_base_schema_stays_unchanged(self):
        original = tool_definitions(); before = deepcopy(original)
        bound = reference_bound_definitions(original, {"ev:actual"}, {"source:actual"})
        self.assertEqual(before, original)
        final = next(tool for tool in bound if tool["function"]["name"] == "submit_result")["function"]["parameters"]
        self.assertEqual(["ev:actual"], final["properties"]["evidence_refs"]["items"]["enum"])
        self.assertEqual(["source:actual"], final["$defs"]["StatePatch"]["properties"]["focus_refs"]["items"]["enum"])

    def test_factual_row_focus_is_hidden_before_reads_and_bound_to_actual_rows(self):
        original = tool_definitions()
        before = reference_bound_definitions(original, {"ev:actual"}, set())
        after = reference_bound_definitions(original, {"ev:actual"}, {"source:actual"}, rows={"row:actual": "source:actual"})
        def final(definitions):
            return next(tool for tool in definitions if tool["function"]["name"] == "submit_result")["function"]["parameters"]["properties"]
        self.assertNotIn("fact_row_refs", final(before))
        self.assertEqual(["row:actual"], final(after)["fact_row_refs"]["items"]["enum"])

    async def test_definitions_refresh_after_real_tool_read_without_changing_authority_or_budget(self):
        class CapturingModel(Model):
            def bind_tools(self, definitions, **options):
                if not hasattr(self, "bindings"):
                    self.bindings = []
                self.bindings.append(deepcopy(definitions))
                return super().bind_tools(definitions, **options)
        model = CapturingModel(AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})]),
                               submit(evidence_refs=["ev:real"], state_patch={"focus_refs": ["source:real"]}))
        with patch.object(get_settings(), "agent_runtime_strict_tools", "enabled"):
            result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("answer", result["status"])
        self.assertEqual(2, result["usage"]["model_calls"])
        def schema(binding, name):
            return next(tool for tool in binding if tool["function"]["name"] == name)["function"]["parameters"]
        self.assertEqual("null", schema(model.bindings[0], "read_timetable")["properties"]["source_ref"]["type"])
        self.assertNotIn("focus_refs", schema(model.bindings[0], "submit_result")["properties"]["state_patch"]["properties"])
        self.assertEqual(["source:real"], schema(model.bindings[1], "read_timetable")["properties"]["source_ref"]["anyOf"][0]["enum"])
        self.assertEqual({"ev:context", "ev:real"}, set(schema(model.bindings[1], "submit_result")["properties"]["evidence_refs"]["items"]["enum"]))


if __name__ == "__main__":
    unittest.main()
