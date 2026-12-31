import hmac

from fastapi import APIRouter, Depends, Header, HTTPException, Request

from agent_runtime.v3_models import RuntimeRequest
from config import get_settings

router = APIRouter()


def authorize(x_agent_service_key: str = Header(default="")):
    configured = get_settings().agent_runtime_service_key
    if len(configured) < 32 or not hmac.compare_digest(configured.encode("utf-8"), x_agent_service_key.encode("utf-8")):
        raise HTTPException(status_code=401, detail="Internal service authentication required")


async def _bounded_body(request: Request, limit: int):
    # Read incrementally so a bogus Content-Length cannot bypass the cap.
    body = bytearray()
    async for chunk in request.stream():
        body.extend(chunk)
        if len(body) > limit:
            raise HTTPException(status_code=413, detail="Request too large")
    return body


@router.post("/internal/agent/v3/tasks/steps", dependencies=[Depends(authorize)])
async def plan_task_steps(request: Request):
    from agent_runtime.task_planner import PlanningRequest, plan_steps
    body = await _bounded_body(request, 8000)
    try:
        return await plan_steps(PlanningRequest.model_validate_json(body))
    except ValueError:
        raise HTTPException(status_code=422, detail="Invalid compound query") from None
    except Exception:
        raise HTTPException(status_code=503, detail="Step planning unavailable") from None


@router.post("/internal/agent/v3/tasks/plan", dependencies=[Depends(authorize)])
async def plan_task(request: Request):
    from agent_runtime.task_planner import PlanningRequest, plan_report
    body = await _bounded_body(request, 8000)
    try:
        payload = PlanningRequest.model_validate_json(body)
    except ValueError:
        raise HTTPException(status_code=422, detail="Invalid task request") from None
    try:
        return await plan_report(payload)
    except Exception:
        raise HTTPException(status_code=503, detail="Task planning unavailable") from None


@router.post("/internal/agent/v3/dialog/plan", dependencies=[Depends(authorize)])
async def plan_dialog(request: Request):
    from agent_runtime.dialog_planner import IntentRequest, interpret
    body = await _bounded_body(request, 10000)
    try:
        return await interpret(IntentRequest.model_validate_json(body))
    except ValueError:
        raise HTTPException(status_code=422, detail="Unverified plan") from None
    except Exception:
        raise HTTPException(status_code=503, detail="Planner unavailable") from None


@router.post("/internal/agent/v3/operations/plan", dependencies=[Depends(authorize)])
async def plan_operation(request: Request):
    from agent_runtime.task_planner import PlanningRequest
    from agent_runtime.operation_planner import propose
    body = await _bounded_body(request, 8000)
    try:
        payload = PlanningRequest.model_validate_json(body)
    except ValueError:
        raise HTTPException(status_code=422, detail="Invalid task request") from None
    try:
        return await propose(payload)
    except Exception:
        raise HTTPException(status_code=503, detail="Task planning unavailable") from None


@router.post("/internal/agent/v3/invoke", dependencies=[Depends(authorize)])
async def invoke_runtime(request: Request):
    body = await _bounded_body(request, 128000)
    try:
        payload = RuntimeRequest.model_validate_json(body)
    except ValueError:
        # Validation errors may echo secret-bearing inputs; never return them verbatim.
        raise HTTPException(status_code=422, detail="Invalid runtime request") from None
    from agent_runtime.v3_runtime import invoke
    return await invoke(payload)
