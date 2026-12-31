import json
import unittest
from datetime import datetime, timedelta, timezone
from unittest.mock import patch
from uuid import uuid4

import httpx
from fastapi import FastAPI
from langchain_core.messages import AIMessage

from agent_runtime.v3_models import RuntimeRequest
from agent_runtime.v3_runtime import invoke, estimated_input_tokens
from routers.runtime_v3_router import router


def request(**changes):
    body = dict(protocol_version="agent-runtime-v3", request_id=str(uuid4()), trace_id=str(uuid4()),
                session_ref="test", input="课表怎么样", runtime_context={"evidence_refs": ["ev:context"]},
                deadline_at=(datetime.now(timezone.utc) + timedelta(seconds=90)).isoformat(),
                tool_context_ref="transport-secret-" + "a" * 32, runtime_build="agent-v3-facts-20261031")
    body.update(changes)
    return RuntimeRequest.model_validate(body)


def call(name, args, number=1):
    return {"name": name, "args": args, "id": f"call-{number}", "type": "tool_call"}


def submit(**changes):
    args = dict(status="answer", answer="已完成分析", evidence_refs=["ev:context"], state_patch={}, action_proposal=None, warnings=[])
    args.update(changes)
    return AIMessage(content="", tool_calls=[call("submit_result", args)])


class Model:
    def __init__(self, *replies):
        self.replies = list(replies)
        self.inputs = []

    def bind_tools(self, definitions, **options):
        self.definitions = definitions
        self.options = options
        return self

    async def ainvoke(self, messages):
        self.inputs.append(list(messages))
        return self.replies.pop(0)


class Backend:
    def __init__(self):
        self.calls = []

    async def runtime_tool(self, name, args, ref, timeout):
        self.calls.append((name, args, ref))
        return dict(status="ok", source_ref="source:real", evidence_refs=["ev:real"], facts={"total_matching": 3})


class RuntimeTests(unittest.IsolatedAsyncioTestCase):
    async def test_dialogue_submission_has_no_business_or_preview_fields_in_its_model_contract(self):
        model=Model(AIMessage(content="",tool_calls=[call("submit_dialogue",{"dialogue":"你可以叫我排课助手。","discussion":{"preferences":["回答简短"]}})]))
        result=await invoke(request(input="你是谁"),model=model,backend=Backend())
        self.assertEqual("conversation",result["response_kind"]);self.assertEqual("keep",result["state_patch"]["preview_intent"])
        properties=next(t for t in model.definitions if t["function"]["name"]=="submit_dialogue")["function"]["parameters"]["properties"]
        self.assertEqual({"dialogue","discussion","query_control"},set(properties))
    async def test_assistant_identity_is_injected_from_server_not_old_conversation(self):
        model=Model(submit(response_kind="conversation",dialogue="我是智能排课助手。"))
        await invoke(request(runtime_context={"evidence_refs":["ev:context"],"assistant_profile":{"name":"ChatGPT"}}),model=model,backend=Backend())
        content=model.inputs[0][1].content
        profile=json.loads(content.split('\n',1)[1])["context"]["assistant_profile"]
        self.assertEqual("智能排课助手",profile["name"]);self.assertIn("model",profile)
    async def test_natural_conversation_has_no_business_read_and_preserves_preview_intent(self):
        backend=Backend();model=Model(submit(response_kind="conversation",dialogue="我是这个平台里的排课助手。",advice=[],state_patch={"preview_intent":"keep"}))
        result=await invoke(request(input="嗨，在吗？"),model=model,backend=backend)
        self.assertEqual("我是这个平台里的排课助手。",result["dialogue"])
        self.assertEqual("keep",result["state_patch"]["preview_intent"])
        self.assertFalse(backend.calls)
        self.assertEqual(1,result["usage"]["model_calls"])
    async def test_native_fact_policy_advertises_typed_advice_and_no_free_answer(self):
        model = Model(submit(answer="ignored ev:invented", advice=[{"kind": "external_assumption", "topic": "actual_commute"}]))
        result = await invoke(request(runtime_context={"evidence_refs": ["ev:context"], "response_policy": "native_facts_conditional_advice"}), model=model, backend=Backend())
        self.assertEqual("answer", result["status"])
        self.assertEqual("actual_commute", result["advice"][0]["topic"])
        definition = next(item for item in model.definitions if item["function"]["name"] == "submit_result")
        self.assertNotIn("answer", definition["function"]["parameters"]["properties"])
        self.assertIn("advice", definition["function"]["parameters"]["properties"])

    async def test_unresolved_identity_revokes_earlier_read_refs_but_keeps_clarification(self):
        class GuardBackend(Backend):
            async def runtime_tool(self, name, args, ref, timeout):
                if name == "resolve_entities":
                    return {"status": "ambiguous", "evidence_refs": ["ev:clarify"], "facts": {"authority_reset": True}}
                return await super().runtime_tool(name, args, ref, timeout)
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        resolve = AIMessage(content="", tool_calls=[call("resolve_entities", {"semester_code": "2038-2039-1", "entity_type": "class", "name": "unknown"}, 2)])
        model = Model(read, resolve, submit(status="clarify", evidence_refs=["ev:real"]), submit(status="clarify", evidence_refs=["ev:clarify"]))
        result = await invoke(request(), model=model, backend=GuardBackend())
        self.assertEqual({"ev:context", "ev:clarify"}, set(result["evidence_refs"]))
        self.assertNotIn("ev:real", result["evidence_refs"])
        self.assertEqual(2, result["usage"]["model_calls"])
        self.assertEqual("clarify", result["status"])

    async def test_missing_draft_finishes_from_native_result_without_repeated_model_guessing(self):
        class MissingDraft(Backend):
            async def runtime_tool(self, *args):
                return {"status": "empty", "error": {"code": "draft_not_found"}}
        model = Model(AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1", "source": "draft", "draft_slot": 3})]))
        result = await invoke(request(), model=model, backend=MissingDraft())
        self.assertEqual("partial", result["status"])
        self.assertEqual(1, result["usage"]["model_calls"])
        self.assertEqual(["ev:context"], result["evidence_refs"])

    async def test_fact_display_focus_uses_only_actual_observed_rows(self):
        class RowsBackend(Backend):
            async def runtime_tool(self, *args):
                return {"status": "ok", "source_ref": "source:real", "evidence_refs": ["ev:real"], "facts": {"placements": [{"row_ref": "row:real"}]}}
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        model = Model(read, submit(evidence_refs=["ev:real"], fact_row_refs=["row:forged"]), submit(evidence_refs=["ev:real"], fact_row_refs=["row:real"]))
        result = await invoke(request(), model=model, backend=RowsBackend())
        self.assertEqual(["row:real"], result["fact_row_refs"])
        self.assertEqual(3, result["usage"]["model_calls"])

    async def test_saved_identity_guard_does_not_prevent_ordinary_conversation_or_authorize_reads(self):
        backend = Backend()
        result = await invoke(request(runtime_context={"evidence_refs": ["ev:context"], "identity_guards": [{"entity_type": "class"}]}), model=Model(submit(response_kind="conversation",dialogue="我可以先解释概念，不读取课表。")), backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, result["usage"]["model_calls"])
        self.assertEqual([], backend.calls)
    async def test_failed_tool_attempt_cannot_turn_into_free_conversation(self):
        class Failed(Backend):
            async def runtime_tool(self,*args):return {"status":"unavailable","facts":{},"evidence_refs":[]}
        model=Model(AIMessage(content="",tool_calls=[call("read_timetable",{"semester_code":"2038-2039-1"})]),AIMessage(content="",tool_calls=[call("submit_dialogue",{"dialogue":"查询已经完成。"})]),submit(status="partial"))
        result=await invoke(request(),model=model,backend=Failed())
        self.assertEqual("business",result["response_kind"]);self.assertEqual("partial",result["status"])
        self.assertEqual(3,result["usage"]["model_calls"])

    def test_advice_rejects_arbitrary_factual_prose_and_unknown_metrics(self):
        from agent_runtime.v3_models import Submission
        from pydantic import ValidationError
        for item in ({"kind": "external_assumption", "topic": "actual_commute", "text": "99 trips"},
                     {"kind": "prefer_metric", "metric": "invented", "direction": "minimize"}):
            with self.assertRaises(ValidationError):
                Submission.model_validate({"status": "answer", "advice": [item]})

    async def test_capacity_pressure_discards_old_exchanges_but_keeps_current_facts_and_tool_pair(self):
        history = [{"role": "user", "content": "old-question"}, {"role": "assistant", "content": "old-answer"}]
        model = Model(AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})]),
                      submit(evidence_refs=["ev:real"]))
        def pressure(messages, definitions):
            # Initially fits; current tool facts make old history expendable.
            has_old = any("old-question" in str(message.content) for message in messages)
            return 16001 if has_old and any(message.type == "tool" for message in messages) else 9000
        with patch("agent_runtime.v3_runtime.estimated_input_tokens", side_effect=pressure):
            result = await invoke(request(recent_messages=history), model=model, backend=Backend())
        self.assertEqual("answer", result["status"])
        final_input = model.inputs[1]
        self.assertFalse(any("old-question" in str(message.content) for message in final_input))
        self.assertTrue(any(message.content == "课表怎么样" for message in final_input))
        tool = next(message for message in final_input if message.type == "tool")
        assistant = next(message for message in final_input if message.type == "ai")
        self.assertIn("ev:real", tool.content)
        self.assertEqual(assistant.tool_calls[0]["id"], tool.tool_call_id)

    async def test_current_facts_exceeding_capacity_fail_without_discarding_evidence_or_raising_cap(self):
        model = Model(AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})]))
        def pressure(messages, definitions):
            return 16001 if any(message.type == "tool" for message in messages) else 9000
        with patch("agent_runtime.v3_runtime.estimated_input_tokens", side_effect=pressure):
            result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("failed", result["status"])
        self.assertIn("context_limit", result["warnings"])
        self.assertEqual(1, len(model.inputs))

    async def test_schema_pressure_closes_reads_but_keeps_facts_for_final_submission(self):
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        model = Model(read, submit(evidence_refs=["ev:real"]))
        def pressure(messages, definitions):
            return 16001 if any(message.type == "tool" for message in messages) and len(definitions) > 1 else 9000
        backend = Backend()
        with patch("agent_runtime.v3_runtime.estimated_input_tokens", side_effect=pressure):
            result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(["submit_result"], [tool["function"]["name"] for tool in model.definitions])
        self.assertEqual(1, len(backend.calls))
        self.assertTrue(any(message.type == "tool" and "ev:real" in message.content for message in model.inputs[1]))

    async def test_closed_collection_rejects_an_unadvertised_read_without_backend_call(self):
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        model = Model(read, read, submit(evidence_refs=["ev:real"]))
        def pressure(messages, definitions):
            return 16001 if any(message.type == "tool" for message in messages) and len(definitions) > 1 else 9000
        backend = Backend()
        with patch("agent_runtime.v3_runtime.estimated_input_tokens", side_effect=pressure):
            result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, len(backend.calls))
        self.assertEqual(1, result["usage"]["tool_calls"])
        self.assertTrue(any(message.type == "tool" and "collection_closed" in message.content for message in model.inputs[2]))

    async def test_thinking_tool_chain_stays_private_and_does_not_enter_returned_state(self):
        from config import get_settings
        settings = get_settings()
        reply = AIMessage(content="", additional_kwargs={"reasoning_content": "PRIVATE-REASONING-TEST"},
                          tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        model = Model(reply, submit(evidence_refs=["ev:real"]))
        with patch.object(settings, "agent_runtime_thinking", "enabled"):
            result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("auto", model.options["tool_choice"])
        self.assertEqual("answer", result["status"])
        self.assertNotIn("PRIVATE-REASONING-TEST", json.dumps(result))
        assistant = next(message for message in model.inputs[1] if message.type == "ai")
        self.assertEqual("PRIVATE-REASONING-TEST", assistant.additional_kwargs["reasoning_content"])

    async def test_draft_slot_is_explicit_and_cannot_be_silently_treated_as_saved(self):
        from agent_runtime.v3_models import TimetableArguments
        from pydantic import ValidationError
        for arguments in [dict(semester_code="2038-2039-1", source="draft"),
                          dict(semester_code="2038-2039-1", draft_slot=1),
                          dict(semester_code="2038-2039-1", source="draft", draft_slot=4)]:
            with self.assertRaises(ValidationError):
                TimetableArguments.model_validate(arguments)
        backend = Backend()
        model = Model(AIMessage(content="", tool_calls=[call("analyze_timetable", dict(semester_code="2038-2039-1", source="draft", draft_slot=2))]),
                      submit(evidence_refs=["ev:real"]))
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual("draft", backend.calls[0][1]["source"])
        self.assertEqual(2, backend.calls[0][1]["draft_slot"])

    async def test_malformed_tool_json_is_acknowledged_before_format_repair_without_executing_it(self):
        invalid = AIMessage(content="", invalid_tool_calls=[{"name": "submit_result", "args": "{broken", "id": "bad-call", "error": "JSON error", "type": "invalid_tool_call"}])
        model = Model(invalid, submit())
        backend = Backend()
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertFalse(backend.calls)
        from langchain_core.messages import convert_to_openai_messages
        wire = convert_to_openai_messages(model.inputs[1])
        assistant = next(message for message in wire if message["role"] == "assistant")
        tool = next(message for message in wire if message["role"] == "tool")
        self.assertEqual(assistant["tool_calls"][0]["id"], tool["tool_call_id"])
        self.assertEqual("bad-call", tool["tool_call_id"])
        self.assertNotIn("broken", str(wire))

    async def test_mixed_valid_read_and_malformed_submit_close_every_transport_call(self):
        invalid = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})],
                            invalid_tool_calls=[{"name": "submit_result", "args": "{", "id": "bad-call", "error": "JSON error", "type": "invalid_tool_call"}])
        model = Model(invalid, submit(evidence_refs=["ev:real"]))
        backend = Backend()
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, len(backend.calls))
        from langchain_core.messages import convert_to_openai_messages
        wire = convert_to_openai_messages(model.inputs[1])
        called = {tool["id"] for message in wire if message["role"] == "assistant" for tool in message.get("tool_calls", [])}
        replied = {message["tool_call_id"] for message in wire if message["role"] == "tool"}
        self.assertEqual(called, replied)

    async def test_repeated_malformed_tool_json_uses_only_one_format_repair(self):
        invalid = AIMessage(content="", invalid_tool_calls=[{"name": "submit_result", "args": "{", "id": None, "error": "JSON error", "type": "invalid_tool_call"}])
        backend = Backend()
        result = await invoke(request(), model=Model(invalid, invalid), backend=backend)
        self.assertEqual("failed", result["status"])
        self.assertIn("invalid_tool_json", result["warnings"])
        self.assertEqual(2, result["usage"]["model_calls"])
        self.assertFalse(backend.calls)

    async def test_context_budget_counts_wire_content_and_tool_schema_not_response_metadata(self):
        first = AIMessage(content="结果", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        decorated = first.model_copy(update={"response_metadata": {"diagnostic": "x" * 100000}, "usage_metadata": {"input_tokens": 10000, "output_tokens": 1000, "total_tokens": 11000}})
        self.assertEqual(estimated_input_tokens([first], []), estimated_input_tokens([decorated], []))
        large = AIMessage(content="事实" * 10000)
        self.assertGreater(estimated_input_tokens([large], []), estimated_input_tokens([first], []))
        self.assertGreater(estimated_input_tokens([first], [{"schema": "x" * 10000}]), estimated_input_tokens([first], []))

    async def test_rules_are_read_through_java_not_guessed_from_policy_or_history(self):
        backend = Backend()
        model = Model(AIMessage(content="", tool_calls=[call("read_rules_and_exclusions", dict(semester_code="2038-2039-1", limit=5))]),
                      submit(evidence_refs=["ev:real"]))
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual("read_rules_and_exclusions", backend.calls[0][0])
        self.assertEqual(5, backend.calls[0][1]["limit"])

    async def test_source_catalog_uses_the_same_authenticated_tool_gateway(self):
        backend = Backend()
        model = Model(AIMessage(content="", tool_calls=[call("list_timetable_sources", dict(semester_code="2038-2039-1"))]),
                      submit(evidence_refs=["ev:real"]))
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual("list_timetable_sources", backend.calls[0][0])
        self.assertNotIn("transport-secret", str(model.inputs))

    async def test_read_result_returns_to_model_and_transport_authority_is_absent(self):
        model = Model(AIMessage(content="", tool_calls=[call("analyze_timetable", {"semester_code": "2038-2039-1"})]),
                      submit(evidence_refs=["ev:real"], state_patch={"focus_refs": ["source:real"]}))
        backend = Backend()
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(1, len(backend.calls))
        self.assertEqual("required", model.options["tool_choice"])
        self.assertEqual(3, json.loads(model.inputs[1][-1].content)["facts"]["total_matching"])
        self.assertNotIn("transport-secret", str(model.inputs))
        self.assertEqual(2, result["usage"]["model_calls"])
        self.assertEqual(1, result["usage"]["tool_calls"])
        self.assertIsNone(result["usage"]["input_tokens"])

    async def test_read_and_submit_in_same_batch_cannot_finish_before_read(self):
        first = AIMessage(content="", tool_calls=[call("submit_result", {"answer": "提前结论"}),
                      call("read_timetable", {"semester_code": "2038-2039-1"}, 2)])
        model = Model(first, submit(answer="取证后结论", evidence_refs=["ev:real"]))
        backend = Backend()
        result = await invoke(request(), model=model, backend=backend)
        self.assertEqual("取证后结论", result["answer"])
        self.assertEqual(1, len(backend.calls))

    async def test_unknown_tool_and_forged_identity_arguments_never_reach_backend(self):
        for name, args in [("force_update", {}), ("read_timetable", {"semester_code": "2038-2039-1", "actor_id": 1})]:
            backend = Backend()
            model = Model(AIMessage(content="", tool_calls=[call(name, args)]), submit(status="failed"))
            result = await invoke(request(), model=model, backend=backend)
            self.assertEqual("failed", result["status"])
            self.assertFalse(backend.calls)

    async def test_forged_evidence_rejected_after_one_repair(self):
        model = Model(submit(evidence_refs=["ev:forged"]), submit(evidence_refs=["ev:forged"]))
        result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("failed", result["status"])
        self.assertIn("invalid_result", result["warnings"])
        self.assertIn("unknown_evidence", result["warnings"])
        self.assertEqual(2, result["usage"]["model_calls"])

    async def test_inline_refs_and_unknown_state_fields_cannot_bypass_validation(self):
        for bad in [submit(answer="结论[ev:forged]"), submit(state_patch={"actor_id": 1}), submit(action_proposal={"confirmed": True})]:
            result = await invoke(request(), model=Model(bad, bad), backend=Backend())
            self.assertEqual("failed", result["status"])

    async def test_duplicate_reads_are_cached_but_still_counted_toward_budget(self):
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        backend = Backend()
        result = await invoke(request(), model=Model(read, read, submit(evidence_refs=["ev:real"])), backend=backend)
        self.assertEqual(1, len(backend.calls))
        self.assertEqual(2, result["usage"]["tool_calls"])

    async def test_build_mismatch_and_expiry_do_not_call_model(self):
        for changes in [dict(runtime_build="wrong"), dict(deadline_at=(datetime.now(timezone.utc)-timedelta(seconds=1)).isoformat())]:
            model = Model()
            result = await invoke(request(**changes), model=model, backend=Backend())
            self.assertEqual("failed", result["status"])
            self.assertFalse(model.inputs)

    async def test_format_repair_consumes_model_budget(self):
        model = Model(AIMessage(content="plain"), submit())
        result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("answer", result["status"])
        self.assertEqual(2, result["usage"]["model_calls"])

    async def test_reference_repair_explains_the_field_and_blank_goal_becomes_null(self):
        model = Model(submit(state_patch={"focus_refs": ["semester:forged"]}), submit(state_patch={"goal": "  "}))
        result = await invoke(request(), model=model, backend=Backend())
        self.assertEqual("answer", result["status"])
        self.assertIsNone(result["state_patch"]["goal"])
        self.assertIn("state_patch.focus_refs", str(model.inputs[-1]))

    async def test_transient_model_failure_retries_once_within_the_same_global_budget(self):
        from openai import RateLimitError
        class Transient(Model):
            def __init__(self, error):
                super().__init__()
                self.error = error
            async def ainvoke(self, messages):
                self.inputs.append(list(messages))
                if len(self.inputs) == 1:
                    raise self.error
                return submit()
        for error in (TimeoutError(), RateLimitError("safe test error", response=httpx.Response(429, request=httpx.Request("POST", "http://test")), body=None)):
            result = await invoke(request(), model=Transient(error), backend=Backend())
            self.assertEqual("answer", result["status"])
            self.assertEqual(2, result["usage"]["model_calls"])

    async def test_large_tool_batch_is_bounded(self):
        first = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1", "cursor": i}, i) for i in range(12)])
        backend = Backend()
        result = await invoke(request(), model=Model(first, submit(evidence_refs=["ev:real"])), backend=backend)
        self.assertEqual(8, len(backend.calls))
        self.assertEqual(8, result["usage"]["tool_calls"])

    async def test_backend_failure_is_not_empty(self):
        class Broken:
            async def runtime_tool(self, *args):
                raise TimeoutError()
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        model = Model(read, submit(status="failed", answer="读取失败"))
        await invoke(request(), model=model, backend=Broken())
        self.assertEqual("unavailable", json.loads(model.inputs[-1][-1].content)["status"])

    async def test_failed_read_can_retry_only_once(self):
        class Broken:
            def __init__(self): self.calls = 0
            async def runtime_tool(self, *args):
                self.calls += 1
                raise TimeoutError()
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        backend = Broken()
        result = await invoke(request(), model=Model(read, read, read, submit(status="failed")), backend=backend)
        self.assertEqual(2, backend.calls)
        self.assertEqual("failed", result["status"])

    async def test_stale_source_invalidates_cached_reads_and_old_evidence(self):
        class Changing:
            def __init__(self): self.calls = 0
            async def runtime_tool(self, *args):
                self.calls += 1
                if self.calls == 2: return {"status": "stale", "facts": {}}
                suffix = "old" if self.calls == 1 else "fresh"
                return {"status": "ok", "source_ref": "source:" + suffix, "evidence_refs": ["ev:" + suffix], "facts": {}}
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        analyze = AIMessage(content="", tool_calls=[call("analyze_timetable", {"semester_code": "2038-2039-1", "source_ref": "source:old"})])
        backend = Changing()
        result = await invoke(request(), model=Model(read, analyze, read, submit(evidence_refs=["ev:fresh"])), backend=backend)
        self.assertEqual("answer", result["status"])
        self.assertEqual(3, backend.calls)

    async def test_backend_stale_exception_cannot_reuse_a_cached_read(self):
        from backend_client import BackendError
        class Changing:
            calls = 0
            async def runtime_tool(self, *args):
                self.calls += 1
                if self.calls == 2:
                    raise BackendError(4091, "changed")
                suffix = "old" if self.calls == 1 else "fresh"
                return {"status": "ok", "source_ref": "source:"+suffix, "evidence_refs": ["ev:"+suffix], "facts": {}}
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        analyze = AIMessage(content="", tool_calls=[call("analyze_timetable", {"semester_code": "2038-2039-1", "source_ref": "source:old"})])
        backend = Changing()
        result = await invoke(request(), model=Model(read, analyze, read, submit(evidence_refs=["ev:fresh"])), backend=backend)
        self.assertEqual(3, backend.calls)
        self.assertEqual("answer", result["status"])
        self.assertEqual(["ev:fresh"], result["evidence_refs"])

    async def test_backend_stale_exception_rejects_old_evidence_before_submission(self):
        from backend_client import BackendError
        class Changing:
            calls = 0
            async def runtime_tool(self, *args):
                self.calls += 1
                if self.calls == 2:
                    raise BackendError(4091, "changed")
                return {"status": "ok", "source_ref": "source:old", "evidence_refs": ["ev:old"], "facts": {}}
        read = AIMessage(content="", tool_calls=[call("read_timetable", {"semester_code": "2038-2039-1"})])
        analyze = AIMessage(content="", tool_calls=[call("analyze_timetable", {"semester_code": "2038-2039-1", "source_ref": "source:old"})])
        model = Model(read, analyze, submit(evidence_refs=["ev:old"]), submit())
        result = await invoke(request(), model=model, backend=Changing())
        self.assertEqual("answer", result["status"])
        self.assertEqual(["ev:context"], result["evidence_refs"])
        self.assertEqual(4, len(model.inputs))


class RouterTests(unittest.IsolatedAsyncioTestCase):
    async def test_missing_key_rejects_even_a_valid_legacy_account_payload(self):
        app = FastAPI(); app.include_router(router)
        async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
            response = await client.post("/internal/agent/v3/invoke", json={"runtime_mode": "backend"})
        self.assertEqual(401, response.status_code)

    async def test_authenticated_invalid_payload_does_not_echo_credentials(self):
        app = FastAPI(); app.include_router(router)
        from config import get_settings
        with patch.object(get_settings(), "agent_runtime_service_key", "t" * 32):
            async with httpx.AsyncClient(transport=httpx.ASGITransport(app=app), base_url="http://test") as client:
                response = await client.post("/internal/agent/v3/invoke", content=json.dumps({"secret": "must-not-echo"}), headers={"X-Agent-Service-Key": "t" * 32})
        self.assertEqual(422, response.status_code)
        self.assertNotIn("must-not-echo", response.text)


if __name__ == "__main__":
    unittest.main()
