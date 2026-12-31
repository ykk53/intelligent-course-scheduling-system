import time
from agent_runtime.tracing import span, backend_fact
from functools import lru_cache
from typing import Any, Dict, List, Optional

import httpx

from config import Settings, get_settings
from schemas import (
    AlternativeSlotsVO,
    CourseListResult,
    CourseVO,
    EntityResolutionVO,
    HistoricalTimetableEntryVO,
    LessonAssignmentVO,
    LoginResponse,
    PlacementDTO,
    PlanScheduleVO,
    ScheduleAnalysisVO,
    ScheduleDraftDiffVO,
    ScheduleDraftVO,
    ScheduleExclusionSettingsVO,
    ScheduleRulesVO,
    ScheduleRunRequest,
    ScheduleTaskVO,
    SolveResult,
    SwapCheckResult,
)


class BackendError(Exception):
    def __init__(self, code: int, message: str) -> None:
        self.code = code
        self.message = message
        super().__init__(f"[{code}] {message}")


class AuthError(BackendError):
    pass


class BackendClient:
    def __init__(self, settings: Optional[Settings] = None) -> None:
        self._settings = settings or get_settings()
        self._token: Optional[str] = None
        self._token_acquired_at: float = 0
        self._client: Optional[httpx.AsyncClient] = None

    async def _get_client(self) -> httpx.AsyncClient:
        if self._client is None:
            self._client = httpx.AsyncClient(
                base_url=self._settings.backend_api_url,
                timeout=httpx.Timeout(30.0),
                trust_env=False,
            )
        return self._client

    async def close(self) -> None:
        if self._client is not None:
            await self._client.aclose()
            self._client = None

    async def ensure_authenticated(self) -> None:
        await self._ensure_token()

    # ── auth ──────────────────────────────────────────────────────

    async def _ensure_token(self) -> str:
        if self._token is None or (time.time() - self._token_acquired_at) > 600:
            await self._login()
        assert self._token is not None
        return self._token

    async def _login(self) -> None:
        if not self._settings.backend_admin_username or not self._settings.backend_admin_password:
            raise AuthError(4010, "BACKEND_ADMIN_USERNAME and BACKEND_ADMIN_PASSWORD are required")
        client = await self._get_client()
        resp = await client.post(
            "/auth/login",
            json={
                "username": self._settings.backend_admin_username,
                "password": self._settings.backend_admin_password,
            },
        )
        resp.raise_for_status()
        body = resp.json()
        if body.get("code") != 0:
            raise AuthError(body.get("code", -1), body.get("message", "login failed"))
        data = body.get("data", {})
        self._token = data.get("accessToken")
        self._token_acquired_at = time.time()

    async def _auth_headers(self) -> Dict[str, str]:
        token = await self._ensure_token()
        return {"Authorization": f"Bearer {token}"}

    async def _request(
        self,
        method: str,
        path: str,
        *,
        json: Any = None,
        params: Any = None,
    ) -> Any:
        with span("backend_read" if method=="GET" else "backend_call", method=method, route=path) as observation:
            client = await self._get_client()
            headers = await self._auth_headers()
            resp = await client.request(method, path, json=json, params=params, headers=headers)
            if resp.status_code == 401:
                await self._login()
                headers = await self._auth_headers()
                resp = await client.request(method, path, json=json, params=params, headers=headers)
            resp.raise_for_status()
            body = resp.json()
            if body.get("code") != 0:
                raise BackendError(body.get("code", -1), body.get("message", "request failed"))
            backend_fact(observation,body.get("data"))
            return body.get("data")

    # ── schedule queries ──────────────────────────────────────────

    async def runtime_tool(self, tool_name: str, arguments: dict, context_ref: str, timeout: float) -> dict:
        """Internal v3 reads never borrow the configured account or retry login."""
        from agent_runtime.v3_models import NATIVE_TOOLS, ToolResult
        if tool_name not in NATIVE_TOOLS or not self._settings.agent_runtime_service_key:
            raise BackendError(4030, "Runtime tool access unavailable")
        client = await self._get_client()
        response = await client.post(
            f"/agent/runtime/tools/{tool_name}", json={"arguments": arguments},
            headers={"X-Agent-Service-Key": self._settings.agent_runtime_service_key,
                     "X-Agent-Tool-Context": context_ref}, timeout=timeout,
        )
        response.raise_for_status()
        body = response.json()
        if body.get("code") != 0:
            raise BackendError(body.get("code", -1), "Runtime tool rejected")
        return ToolResult.model_validate(body.get("data")).model_dump(mode="json")

    async def get_schedule(self, semester_code: str) -> List[PlacementDTO]:
        data = await self._request("GET", "/schedules", params={"semester": semester_code})
        if isinstance(data, list):
            return [PlacementDTO(**item) for item in data]
        if isinstance(data, dict) and "placements" in data:
            return [PlacementDTO(**item) for item in data["placements"]]
        return []

    async def get_plan_schedule(self, semester_code: str) -> PlanScheduleVO:
        data = await self._request("GET", "/schedules/plan", params={"semester": semester_code})
        if isinstance(data, dict):
            return PlanScheduleVO(**data)
        return PlanScheduleVO()

    async def get_schedule_rules(self, semester_code: str) -> ScheduleRulesVO:
        data = await self._request("GET", "/schedules", params={"semester": semester_code})
        if isinstance(data, dict) and isinstance(data.get("rules"), dict):
            return ScheduleRulesVO(**data["rules"])
        return ScheduleRulesVO()

    async def list_schedule_drafts(self, semester_code: str) -> List[ScheduleDraftVO]:
        data = await self._request("GET", "/schedules/drafts", params={"semester": semester_code})
        if isinstance(data, list):
            return [ScheduleDraftVO(**item) for item in data]
        return []

    async def get_schedule_draft(self, semester_code: str, slot: int) -> ScheduleDraftVO:
        data = await self._request(
            "GET", f"/schedules/drafts/{slot}", params={"semester": semester_code}
        )
        if isinstance(data, dict):
            return ScheduleDraftVO(**data)
        return ScheduleDraftVO(slot=slot)

    async def diff_schedule_drafts(
        self, semester_code: str, from_slot: int, to_slot: int
    ) -> ScheduleDraftDiffVO:
        data = await self._request(
            "GET",
            "/schedules/drafts/diff",
            params={"semester": semester_code, "fromSlot": from_slot, "toSlot": to_slot},
        )
        if isinstance(data, dict):
            return ScheduleDraftDiffVO(**data)
        return ScheduleDraftDiffVO(fromSlot=from_slot, toSlot=to_slot)

    async def get_schedule_analysis(
        self,
        semester_code: str,
        teacher: str = "",
        class_name: str = "",
        draft_slot: Optional[int] = None,
    ) -> ScheduleAnalysisVO:
        params: Dict[str, Any] = {"semester": semester_code}
        if teacher:
            params["teacher"] = teacher
        if class_name:
            params["className"] = class_name
        if draft_slot is not None:
            params["draftSlot"] = draft_slot
        data = await self._request("GET", "/schedules/analysis", params=params)
        if isinstance(data, dict):
            return ScheduleAnalysisVO(**data)
        return ScheduleAnalysisVO()

    async def get_schedule_exclusions(self, semester_code: str) -> ScheduleExclusionSettingsVO:
        data = await self._request(
            "GET", "/schedules/exclusions", params={"semester": semester_code}
        )
        if isinstance(data, dict):
            return ScheduleExclusionSettingsVO(**data)
        return ScheduleExclusionSettingsVO()

    async def resolve_entity(
        self, entity_type: str, name: str, semester_code: str = ""
    ) -> EntityResolutionVO:
        params: Dict[str, Any] = {"type": entity_type, "name": name}
        if semester_code:
            params["semester"] = semester_code
        data = await self._request("GET", "/agent/entities/resolve", params=params)
        if isinstance(data, dict):
            return EntityResolutionVO(**data)
        return EntityResolutionVO()

    async def find_alternatives(
        self,
        lesson_id: int,
        target_day: int = 0,
        target_period: int = 0,
        limit: int = 3,
    ) -> AlternativeSlotsVO:
        payload: Dict[str, Any] = {
            "lessonId": lesson_id,
            "limit": limit,
            "avoidFridayAfternoon": True,
        }
        if target_day:
            payload["targetDay"] = target_day
        if target_period:
            payload["targetPeriod"] = target_period
        data = await self._request("POST", "/schedule/alternatives", json=payload)
        if isinstance(data, dict):
            return AlternativeSlotsVO(**data)
        return AlternativeSlotsVO()

    # ── solver operations ─────────────────────────────────────────

    async def solve_schedule(self, semester_code: str) -> SolveResult:
        data = await self._request("POST", "/schedule/solve", json={"semesterCode": semester_code})
        return SolveResult(**data)

    async def get_task_result(self, task_id: str) -> ScheduleTaskVO:
        data = await self._request("GET", f"/schedule/tasks/{task_id}")
        return ScheduleTaskVO(**data)

    # ── swap / modify ─────────────────────────────────────────────

    async def resolve_timeslot(self, lesson_id: int, day_of_week: int, period_number: int) -> int:
        data = await self._request(
            "GET", "/schedule/timeslot",
            params={"lessonId": lesson_id, "dayOfWeek": day_of_week, "periodNumber": period_number},
        )
        if not isinstance(data, dict) or not isinstance(data.get("id"), int):
            raise BackendError(5000, "时间槽查询未返回有效编号")
        return data["id"]

    async def check_swap(
        self, lesson_id: int, target_timeslot_id: int
    ) -> SwapCheckResult:
        data = await self._request(
            "POST",
            "/schedule/check-swap",
            json={
                "lessonId": lesson_id,
                "targetTimeslotId": target_timeslot_id,
            },
        )
        return SwapCheckResult(**data)

    async def force_update_lesson(
        self, lesson_id: int, timeslot_id: int
    ) -> LessonAssignmentVO:
        data = await self._request(
            "PUT",
            f"/schedule/lessons/{lesson_id}",
            json={"timeslotId": timeslot_id},
        )
        return LessonAssignmentVO(**data)

    async def preview_agent_lesson_change(self, prompt: str, semester_code: str) -> Dict[str, Any]:
        data = await self._request(
            "POST",
            "/agent/actions/preview",
            json={
                "prompt": prompt,
                "inputs": {
                    "text": prompt,
                    "semesterCode": semester_code,
                },
            },
        )
        return data if isinstance(data, dict) else {}

    async def confirm_agent_action(self, action: Dict[str, Any]) -> Dict[str, Any]:
        data = await self._request(
            "POST",
            "/agent/actions/confirm",
            json={"action": action},
        )
        return data if isinstance(data, dict) else {}

    # ── smart schedule ────────────────────────────────────────────

    async def run_smart_schedule(self, request: ScheduleRunRequest) -> Any:
        payload: Dict[str, Any] = {"semester": request.semester}
        if request.constraints:
            payload["constraints"] = request.constraints
        if request.dateRange:
            payload["dateRange"] = request.dateRange
        if request.specialRequirements:
            payload["specialRequirements"] = request.specialRequirements
        return await self._request("POST", "/schedules/run", json=payload)

    # ── courses ───────────────────────────────────────────────────

    async def list_courses(
        self,
        semester: str = "",
        keyword: str = "",
        page: int = 1,
        page_size: int = 50,
    ) -> CourseListResult:
        params: Dict[str, Any] = {}
        if semester:
            params["semester"] = semester
        if keyword:
            params["keyword"] = keyword
        if page > 1:
            params["page"] = page
        if page_size != 20:
            params["pageSize"] = page_size
        data = await self._request("GET", "/courses", params=params)
        return CourseListResult(**data)

    async def get_course_detail(self, course_id: int) -> CourseVO:
        data = await self._request("GET", f"/courses/{course_id}")
        return CourseVO(**data)

    async def search_historical_timetable(
        self,
        semester_code: str,
        keyword: str = "",
    ) -> List[HistoricalTimetableEntryVO]:
        params: Dict[str, Any] = {"semesterCode": semester_code}
        if keyword:
            params["keyword"] = keyword
        data = await self._request("GET", "/reports/history/search", params=params)
        if isinstance(data, list):
            return [HistoricalTimetableEntryVO(**item) for item in data]
        return []


@lru_cache(maxsize=1)
def get_backend_client() -> BackendClient:
    return BackendClient()
