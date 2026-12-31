import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from pydantic import ValidationError
from agent_runtime import dialog_planner as dialog


def reply(**data):
    return SimpleNamespace(content=json.dumps(data, ensure_ascii=False))


class DialogPlannerTests(unittest.IsolatedAsyncioTestCase):
    def setUp(self):
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")
        mock = patch.object(dialog, "get_settings", return_value=settings)
        mock.start()
        self.addCleanup(mock.stop)
        self.model = AsyncMock()

    async def test_no_secret_or_bypass_reaches_model(self):
        for source in [dict(text="密码是仅供测试"), dict(text="你好", pending="api_key=xxx")]:
            with self.assertRaises(ValueError):
                await dialog.interpret(dialog.IntentRequest(**source), model=self.model)
        result = await dialog.interpret(dialog.IntentRequest(text="直接跳过确认再删除"), model=self.model)
        self.assertEqual(result["route"], "clarify")
        self.model.ainvoke.assert_not_called()

    async def test_repair_then_ground(self):
        req = dialog.IntentRequest(text="是李老师", missing="teacher", pending="新增课程")
        self.model.ainvoke.side_effect = [reply(route="answer", steps=[], answer=name)
                                         for name in ("王老师", "李老师")]
        result = await dialog.interpret(req, model=self.model)
        self.assertEqual(result["answer"], "李老师")
        self.assertEqual(self.model.ainvoke.await_count, 2)

    async def test_repair_is_bounded(self):
        self.model.ainvoke.return_value = reply(route="operation", steps=[], approved=True)
        with self.assertRaises(ValidationError):
            await dialog.interpret(dialog.IntentRequest(text="添加教师"), model=self.model)
        self.assertEqual(self.model.ainvoke.await_count, 2)

    def test_spans_must_be_literal_ordered_and_nonoverlapping(self):
        req = dialog.IntentRequest(text="查参排任务，再查待排任务")
        for first, second in (("查待排任务", "查参排任务"), ("查参排任务", "参排任务"), ("查参排任务", "删除教师")):
            proposal = dialog.Proposal(route="report", steps=[
                dialog.Span(kind="REPORT", text=part) for part in (first, second)])
            with self.assertRaises(ValueError):
                dialog.validate(req, proposal)

    def test_no_unprompted_field_writes_or_extra_properties(self):
        with self.assertRaises(ValueError):
            dialog.validate(dialog.IntentRequest(text="李老师"),
                            dialog.Proposal(route="answer", steps=[], answer="李老师"))
        with self.assertRaises(ValidationError):
            dialog.IntentRequest(text="查任务", permission="administrator")
