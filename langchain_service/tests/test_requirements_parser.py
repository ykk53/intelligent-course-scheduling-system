import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch
from langchain_core.messages import AIMessage
from pydantic import ValidationError
from requirements_parser import ParseRequest, Parsed, parse_requirements


def request(text="避开周五下午"):
    return ParseRequest(sourceText=text, fragments=[text], candidates=[], timeRules={
        "periodCounts": {"morning": 4, "afternoon": 4, "evening": 4},
        "allowCourseOverlap": False, "allowCrossPeriod": False, "version": 0})


def response(text="避开周五下午"):
    return {"rules": [{"kind": "PREFER_TIME", "direction": "AVOID", "scopeType": "ALL", "objectText": "",
        "windows": [{"dayOfWeek": 5, "part": "AFTERNOON", "startPeriod": None, "endPeriod": None}],
        "priorityClass": None, "weightStrength": None, "evidenceText": text, "reason": "未说明相对重要性"}],
        "relaxations": [], "coverage": [{"text": text, "status": "MAPPED", "reason": "全部映射"}]}


class RequirementsParserTest(unittest.IsolatedAsyncioTestCase):
    async def test_one_call_only_and_no_tool_or_conversation_state(self):
        model = SimpleNamespace(ainvoke=AsyncMock(return_value=AIMessage(content=json.dumps(response(), ensure_ascii=False))))
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")
        with patch("requirements_parser.get_settings", return_value=settings):
            parsed = await parse_requirements(request(), model=model)
        self.assertIsNone(parsed["rules"][0]["priorityClass"])
        model.ainvoke.assert_awaited_once()
        self.assertEqual(len(model.ainvoke.call_args.args[0]), 2)

    async def test_unknown_fields_and_weight_vectors_are_rejected(self):
        for key in ["weight", "level", "score", "userId", "taskId"]:
            raw = response(); raw["rules"][0][key] = 999
            with self.subTest(key=key), self.assertRaises(ValidationError):
                Parsed.model_validate(raw)

    async def test_invalid_enum_or_numeric_coercion_is_rejected(self):
        for field, value in [("priorityClass", "MAX"), ("kind", "NEW_RULE"), ("weightStrength", 99)]:
            raw = response(); raw["rules"][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValidationError):
                Parsed.model_validate(raw)
        raw = response(); raw["rules"][0]["windows"][0]["dayOfWeek"] = True
        with self.assertRaises(ValidationError): Parsed.model_validate(raw)

    async def test_missing_or_invented_coverage_and_evidence_are_rejected(self):
        variants = []
        raw = response(); raw["coverage"][0]["text"] = "没有的原文"; variants.append(raw)
        raw = response(); raw["rules"][0]["evidenceText"] = "没有的原文"; variants.append(raw)
        raw = response(); raw["rules"] = []; variants.append(raw)
        for raw in variants:
            model = SimpleNamespace(ainvoke=AsyncMock(return_value=AIMessage(content=json.dumps(raw, ensure_ascii=False))))
            with patch("requirements_parser.get_settings", return_value=SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")):
                with self.assertRaises(ValueError): await parse_requirements(request(), model=model)
            model.ainvoke.assert_awaited_once()

    async def test_failure_never_retries_or_returns_empty_success(self):
        model = SimpleNamespace(ainvoke=AsyncMock(side_effect=TimeoutError()))
        with patch("requirements_parser.get_settings", return_value=SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")):
            with self.assertRaises(TimeoutError): await parse_requirements(request(), model=model)
        model.ainvoke.assert_awaited_once()

    async def test_other_model_is_rejected_before_call(self):
        model = SimpleNamespace(ainvoke=AsyncMock())
        with patch("requirements_parser.get_settings", return_value=SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-pro")):
            with self.assertRaises(RuntimeError): await parse_requirements(request(), model=model)
        model.ainvoke.assert_not_called()

    def test_fragment_input_must_cover_source(self):
        raw = request().model_dump(); raw["fragments"] = ["一部分"]
        with self.assertRaises(ValidationError): ParseRequest.model_validate(raw)


class RequirementsRouteTest(unittest.TestCase):
    def setUp(self):
        from fastapi import FastAPI
        from fastapi.testclient import TestClient
        from routers.requirements_router import router
        self.app = FastAPI(); self.app.include_router(router); self.client = TestClient(self.app)
        self.key = "isolated-requirements-test-service-key-2026"
        self.settings = patch("routers.runtime_v3_router.get_settings", return_value=SimpleNamespace(agent_runtime_service_key=self.key))
        self.settings.start()

    def tearDown(self): self.settings.stop()

    def test_internal_authentication_required(self):
        self.assertEqual(401, self.client.post("/internal/schedules/requirements/parse", json=request().model_dump()).status_code)

    def test_extra_parameters_rejected_without_model_call(self):
        with patch("routers.requirements_router.parse_requirements", new_callable=AsyncMock) as parser:
            raw = request().model_dump(); raw["tools"] = ["execute"]
            result = self.client.post("/internal/schedules/requirements/parse", json=raw, headers={"X-Agent-Service-Key": self.key})
            self.assertEqual(422, result.status_code); parser.assert_not_called()

    def test_service_error_does_not_expose_exception(self):
        with patch("routers.requirements_router.parse_requirements", new_callable=AsyncMock, side_effect=ValueError("private secret")):
            result = self.client.post("/internal/schedules/requirements/parse", json=request().model_dump(), headers={"X-Agent-Service-Key": self.key})
            self.assertEqual(503, result.status_code); self.assertNotIn("private secret", result.text)

    def test_size_limit_precedes_parsing(self):
        result = self.client.post("/internal/schedules/requirements/parse", content=b"x" * 128001, headers={"X-Agent-Service-Key": self.key})
        self.assertEqual(413, result.status_code)


if __name__ == "__main__": unittest.main()
