import unittest
from types import SimpleNamespace

from langchain_core.messages import HumanMessage, AIMessage
from agent_runtime.llm import RuntimeDeepSeekChat, _create_llm
from agent_runtime.v3_runtime import estimated_input_tokens


class ReasoningAdapterTests(unittest.TestCase):
    def test_unsupported_provider_cannot_silently_ignore_thinking_setting(self):
        settings = SimpleNamespace(llm_provider="zhipu", agent_runtime_thinking="enabled")
        with self.assertRaisesRegex(ValueError, "DeepSeek adapter"):
            _create_llm(settings, runtime_v3=True)

    def test_private_reasoning_survives_vendor_tool_round_trip_without_becoming_answer(self):
        model = RuntimeDeepSeekChat(api_key="test-key", model="test-model")
        result = model._create_chat_result({"model": "test-model", "choices": [{"finish_reason": "tool_calls", "message": {
            "role": "assistant", "content": "", "reasoning_content": "private-test-reasoning",
            "tool_calls": [{"id": "read1", "type": "function", "function": {"name": "read_timetable", "arguments": "{}"}}],
        }}]})
        reply = result.generations[0].message
        self.assertEqual("", reply.content)
        self.assertEqual("private-test-reasoning", reply.additional_kwargs["reasoning_content"])
        payload = model._get_request_payload([HumanMessage(content="question"), reply])
        self.assertEqual("private-test-reasoning", payload["messages"][1]["reasoning_content"])
        self.assertEqual("read1", payload["messages"][1]["tool_calls"][0]["id"])

    def test_reasoning_actually_sent_to_provider_is_included_in_context_budget(self):
        plain = AIMessage(content="")
        private = AIMessage(content="", additional_kwargs={"reasoning_content": "x" * 2000})
        self.assertGreater(estimated_input_tokens([private], []), estimated_input_tokens([plain], []) + 900)

    def test_thinking_switch_applies_only_to_v3_and_preserves_same_output_and_timeout_ceiling(self):
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_api_key="test-key", deepseek_model="test-model",
                                   llm_temperature=0.1, agent_runtime_thinking="enabled")
        v3 = _create_llm(settings, runtime_v3=True)
        legacy = _create_llm(settings)
        self.assertEqual("enabled", v3.extra_body["thinking"]["type"])
        self.assertEqual("disabled", legacy.extra_body["thinking"]["type"])
        self.assertEqual(4096, v3.max_tokens)
        self.assertEqual(30, v3.request_timeout)
        self.assertEqual(0, v3.max_retries)
        self.assertEqual("low", v3.reasoning_effort)
        self.assertIsNone(legacy.reasoning_effort)


if __name__ == "__main__":
    unittest.main()
