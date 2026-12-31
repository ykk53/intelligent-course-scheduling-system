import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from agent_runtime.task_planner import PlanningRequest, plan_report


class TaskPlannerTests(unittest.IsolatedAsyncioTestCase):
    async def plan(self, **fields):
        output = {"filters": ["PENDING"], "groupBy": "TEACHER", "course": "数学", "className": "",
                  "teacher": "", "supported": True, **fields}
        model = SimpleNamespace(ainvoke=AsyncMock(return_value=SimpleNamespace(content=json.dumps(output))))
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")
        with patch("agent_runtime.task_planner.get_settings", return_value=settings):
            result = await plan_report(PlanningRequest(goal="数学的待排任务按教师汇总"), model=model)
        model.ainvoke.assert_awaited_once()
        return result

    async def test_sensitive_report_never_reaches_model(self):
        model = SimpleNamespace(ainvoke=AsyncMock())
        for goal in ("列出教师密码", "查看任务，token=示例", "Bearer example"):
            with self.subTest(goal=goal), self.assertRaises(ValueError):
                await plan_report(PlanningRequest(goal=goal), model=model)
        model.ainvoke.assert_not_called()

    async def test_filter_and_group(self):
        self.assertEqual("数学", (await self.plan())["course"])

    async def test_no_invented_names(self):
        with self.assertRaises(ValueError):
            await self.plan(teacher="无依据")

    async def test_no_write_or_authorization(self):
        for field in ({"filters": ["APPLY"]}, {"actor": 1}, {"approved": True}, {"semester": "other"}):
            with self.subTest(field=field), self.assertRaises(ValueError):
                await self.plan(**field)

    async def test_contradictory_filters(self):
        with self.assertRaises(ValueError):
            await self.plan(filters=["SCHEDULED", "PENDING"])
