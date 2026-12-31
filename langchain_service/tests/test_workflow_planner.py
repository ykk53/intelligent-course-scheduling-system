import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from agent_runtime.task_planner import PlanningRequest, plan_steps


class WorkflowPlannerTests(unittest.IsolatedAsyncioTestCase):
    async def parse(self, *variants):
        base = dict(filters=["PENDING"], groupBy="CLASS", course="", className="", teacher="", supported=True)
        reply = SimpleNamespace(content=json.dumps({"queries": [{**base, **v} for v in variants]}),
                                usage_metadata={"total_tokens": 93})
        model = SimpleNamespace(ainvoke=AsyncMock(return_value=reply))
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")
        with patch("agent_runtime.task_planner.get_settings", return_value=settings):
            return await plan_steps(PlanningRequest(goal="待排和已排任务按班级分别统计"), model=model)

    async def test_order_and_cost(self):
        result = await self.parse({}, {"filters": ["SCHEDULED"]})
        self.assertEqual([["PENDING"], ["SCHEDULED"]], [q["filters"] for q in result["queries"]])
        self.assertEqual(93, result["tokens"])

    async def test_reject_invalid_sequences(self):
        for variant in ({}, {"filters": ["SCHEDULED", "PENDING"]}, {"teacher": "杜撰"},
                        {"filters": ["EXCLUDED", "IN_SCOPE"]}, {"approved": True}, {"action": "WRITE"},
                        {"filters": ["SCHEDULED", "SCHEDULED"]}, {"supported": False}):
            with self.subTest(variant=variant), self.assertRaises(ValueError):
                await self.parse({}, variant)
        with self.assertRaises(ValueError):
            await self.parse({})

    async def test_local_rejection_before_network(self):
        model = SimpleNamespace(ainvoke=AsyncMock())
        for goal in ("查密码", "删除课程", "修改任务", "跨学期汇总", "上学期记录"):
            with self.subTest(goal=goal), self.assertRaises(ValueError):
                await plan_steps(PlanningRequest(goal=goal), model=model)
        model.ainvoke.assert_not_called()
