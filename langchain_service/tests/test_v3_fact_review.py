import json
import unittest
from unittest.mock import patch

from config import get_settings
from langchain_core.messages import AIMessage
from agent_runtime.v3_runtime import invoke
from test_runtime_v3 import Backend, Model, request, call, submit


class FactReviewTests(unittest.IsolatedAsyncioTestCase):
    async def test_prepared_draft_stays_internal_and_final_uses_original_budget_and_evidence(self):
        backend = Backend()
        drafts = []
        model = Model(AIMessage(content="", tool_calls=[call("analyze_timetable", {"semester_code": "2038-2039-1"})]),
                      submit(answer="first-draft", evidence_refs=["ev:real"]),
                      submit(answer="final-answer", evidence_refs=["ev:real"]))
        with patch.object(get_settings(), "agent_runtime_fact_review", "enabled"):
            result = await invoke(request(), model=model, backend=backend, draft_observer=drafts.append)
        self.assertEqual("final-answer", result["answer"])
        self.assertNotIn("first-draft", json.dumps(result))
        self.assertEqual("first-draft", drafts[0]["answer"])
        self.assertEqual(3, result["usage"]["model_calls"])
        self.assertEqual(1, result["usage"]["tool_calls"])
        self.assertEqual(1, len(backend.calls))
        review = json.loads(model.inputs[2][-1].content)
        self.assertEqual("prepared", review["status"])
        self.assertEqual("fact_review", review["phase"])

    async def test_no_seventh_or_unbudgeted_call_when_draft_uses_last_call(self):
        model = Model(AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})]),
                      submit(answer="unreviewed-draft", evidence_refs=["ev:real"]))
        with patch.object(get_settings(), "agent_runtime_fact_review", "enabled"):
            result = await invoke(request(budget={"model_calls": 2, "tool_calls": 8}), model=model, backend=Backend())
        self.assertEqual("failed", result["status"])
        self.assertIn("fact_review_budget", result["warnings"])
        self.assertEqual(2, result["usage"]["model_calls"])
        self.assertNotIn("unreviewed-draft", json.dumps(result))

    async def test_review_cannot_add_facts_through_new_reads_and_calls_are_paired(self):
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        backend = Backend()
        model = Model(read, submit(evidence_refs=["ev:real"]), read, submit(evidence_refs=["ev:real"]))
        with patch.object(get_settings(), "agent_runtime_fact_review", "enabled"):
            result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, len(backend.calls))
        self.assertEqual(2, result["usage"]["tool_calls"])
        rejected = model.inputs[3][-1]
        self.assertEqual("tool", rejected.type)
        self.assertEqual("fact_review_no_new_reads", json.loads(rejected.content)["error"]["code"])
        self.assertEqual(model.inputs[3][-2].tool_calls[0]["id"], rejected.tool_call_id)

    async def test_capability_answer_without_business_read_needs_no_review(self):
        model = Model(submit())
        with patch.object(get_settings(), "agent_runtime_fact_review", "enabled"):
            result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, result["usage"]["model_calls"])


if __name__ == "__main__":
    unittest.main()
