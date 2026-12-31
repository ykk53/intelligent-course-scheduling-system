import unittest
import json
from copy import deepcopy
from langchain_core.messages import AIMessage
from pydantic import ValidationError

from agent_runtime.v3_models import CompareArguments
from agent_runtime.v3_runtime import invoke
from test_runtime_v3 import Backend, Model, request, call, submit


PAIR = {"left": {"semester_code": "2038-2039-1"},
        "right": {"semester_code": "2038-2039-1", "source": "draft", "draft_slot": 2}}


class PairBackend(Backend):
    async def runtime_tool(self, name, args, ref, timeout):
        self.calls.append((name, args, ref))
        return {"status": "ok", "source_ref": None, "evidence_refs": ["ev:left", "ev:right"],
                "facts": {"comparison_available": True, "left": {"source_ref": "source:left"},
                          "right": {"source_ref": "source:right"}}}


class ComparisonTests(unittest.IsolatedAsyncioTestCase):
    async def test_side_analysis_cannot_silently_replace_pair_advice_proof(self):
        class NativePair(PairBackend):
            async def runtime_tool(self,*args):
                result=await super().runtime_tool(*args)
                result["evidence_refs"].append("ev:pair")
                result["facts"]["left"]["evidence_refs"]=["ev:left"]
                result["facts"]["right"]["evidence_refs"]=["ev:right"]
                return result
        bad={"kind":"prefer_metric","evidence_ref":"ev:left","metric":"max_daily_class_periods","direction":"minimize"}
        good={**bad,"evidence_ref":"ev:pair"}
        model=Model(AIMessage(content="",tool_calls=[call("compare_timetables",PAIR)]),
                    submit(evidence_refs=["ev:left","ev:right","ev:pair"],advice=[bad]),
                    submit(evidence_refs=["ev:left","ev:right","ev:pair"],advice=[good]))
        result=await invoke(request(),model=model,backend=NativePair())
        self.assertEqual("ev:pair",result["advice"][0]["evidence_ref"])
        self.assertEqual(3,result["usage"]["model_calls"])
        self.assertIn("左侧",model.inputs[2][-1].content)
    async def test_nested_invalid_fields_have_safe_precise_paths_and_repair_without_execution(self):
        invalid = deepcopy(PAIR)
        invalid["left"].update(day=None, teacher_name=None)
        invalid["right"]["private-arbitrary-key"] = "must-not-be-logged"
        backend = PairBackend()
        model = Model(AIMessage(content="", tool_calls=[call("compare_timetables", invalid)]),
                      AIMessage(content="", tool_calls=[call("compare_timetables", PAIR)]),
                      submit(evidence_refs=["ev:left", "ev:right"]))
        with self.assertLogs("agent_runtime.v3_runtime", level="WARNING") as logs:
            result = await invoke(request(), model=model, backend=backend)
        details = json.loads(model.inputs[1][-1].content)["error"]
        self.assertEqual(["left.teacher_name", "left.day", "right._extra"], details["fields"])
        self.assertIn("null", details["hint"])
        self.assertNotIn("private-arbitrary-key", str(logs.output))
        self.assertNotIn("must-not-be-logged", str(logs.output))
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, len(backend.calls))
        self.assertEqual(2, result["usage"]["tool_calls"])

    async def test_comparison_keeps_both_sources_and_repairs_one_sided_citation_once(self):
        backend = PairBackend()
        model = Model(AIMessage(content="", tool_calls=[call("compare_timetables", PAIR)]),
                      submit(evidence_refs=["ev:left"]),
                      submit(evidence_refs=["ev:left", "ev:right"], state_patch={"focus_refs": ["source:left", "source:right"]}))
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(["source:left", "source:right"], result["state_patch"]["focus_refs"])
        self.assertEqual(3, result["usage"]["model_calls"])
        self.assertEqual(1, result["usage"]["tool_calls"])
        self.assertEqual(1, len(backend.calls))
        self.assertIn("两边", model.inputs[2][-1].content)

    async def test_stale_read_clears_old_comparison_requirements_before_fresh_result(self):
        class ChangingBackend(PairBackend):
            async def runtime_tool(self, name, args, ref, timeout):
                if name == "compare_timetables":
                    return await super().runtime_tool(name, args, ref, timeout)
                self.calls.append((name, args, ref))
                if len(self.calls) == 2:
                    return {"status": "stale", "evidence_refs": [], "facts": {}}
                return {"status": "ok", "source_ref": "source:fresh", "evidence_refs": ["ev:fresh"], "facts": {}}
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        model = Model(AIMessage(content="", tool_calls=[call("compare_timetables", PAIR)]), read, read,
                      submit(evidence_refs=["ev:fresh"]))
        result = await invoke(request(), model=model, backend=ChangingBackend())
        self.assertEqual("answer", result["status"])
        self.assertEqual(["ev:fresh"], result["evidence_refs"])

    async def test_server_advertised_tools_bound_both_schema_and_actual_backend_calls(self):
        backend = Backend()
        model = Model(AIMessage(content="", tool_calls=[call("compare_timetables", PAIR)]), submit())
        result = await invoke(request(runtime_context={"evidence_refs": ["ev:context"],
                              "capabilities": {"tools": ["read_timetable"]}}), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertFalse(backend.calls)
        names = {item["function"]["name"] for item in model.definitions}
        # Even a denied business-tool attempt closes the ordinary-dialogue channel.
        self.assertEqual({"read_timetable", "submit_result"}, names)
        self.assertIn("forbidden", model.inputs[1][-1].content)

    def test_both_queries_are_strict_and_keep_explicit_source_selection(self):
        self.assertEqual(2, CompareArguments.model_validate(PAIR).right.draft_slot)
        for field, value in [("draft_slot", 0), ("day", 9), ("actor_id", 99), ("course_id", 1.5)]:
            invalid = deepcopy(PAIR); invalid["right"][field] = value
            with self.assertRaises(ValidationError):
                CompareArguments.model_validate(invalid)


if __name__ == "__main__":
    unittest.main()
