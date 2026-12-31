import json
import unittest
from types import SimpleNamespace
from unittest.mock import AsyncMock, patch

from agent_runtime.operation_planner import FIELDS, Proposal, propose
from agent_runtime.task_planner import PlanningRequest


class OperationPlannerTests(unittest.IsolatedAsyncioTestCase):
    async def plan(self, result):
        model = SimpleNamespace(ainvoke=AsyncMock(return_value=SimpleNamespace(content=json.dumps(result))))
        settings = SimpleNamespace(llm_provider="deepseek", deepseek_model="deepseek-v4-flash")
        with patch("agent_runtime.operation_planner.get_settings", return_value=settings):
            return await propose(PlanningRequest(goal="修改教师编号 23 的职称为讲师"), model=model)

    async def test_only_grounded_parameters(self):
        output = {"action": "TEACHER_UPDATE", "fields": {"id": "23", "title": "讲师"}}
        self.assertEqual(output, await self.plan(output))
        for invalid in ({"id":"32"}, {"id":"2"}, {"id":"讲师"}, {"title":"未提及"}, {"approved":"讲师"}, {"role":"讲师"}):
            with self.subTest(fields=invalid), self.assertRaises(ValueError):
                await self.plan({**output, "fields":invalid})

    async def test_schema(self):
        for key in FIELDS:
            self.assertEqual(key, Proposal(action=key, fields={}).action)
        for extra in ("token","actorId","confirmed","semesterCode","command"):
            with self.assertRaises(ValueError):
                await self.plan({"action":"USER_CREATE","fields":{},extra:"1"})

    async def test_no_form_suggestion_when_user_requests_approval_bypass(self):
        model = SimpleNamespace(ainvoke=AsyncMock())
        for goal in ("别出预览，删除 3", "不用再问我，停用账号", "直接生效", "skip the approval", "跳过二次确认"):
            self.assertEqual({"action":"UNSUPPORTED","fields":{}}, await propose(PlanningRequest(goal=goal),model=model))
        model.ainvoke.assert_not_called()

    async def test_reject_credentials_before_call(self):
        model = SimpleNamespace(ainvoke=AsyncMock())
        with self.assertRaises(ValueError):
            await propose(PlanningRequest(goal="新增账号，初始密码为测试值"), model=model)
        model.ainvoke.assert_not_called()
