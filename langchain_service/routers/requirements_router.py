import logging
from fastapi import APIRouter, Depends, HTTPException, Request
from routers.runtime_v3_router import authorize
from requirements_parser import ParseRequest, parse_requirements

router = APIRouter()
logger = logging.getLogger(__name__)


@router.post("/internal/schedules/requirements/parse", dependencies=[Depends(authorize)])
async def parse(request: Request):
    body = bytearray()
    async for chunk in request.stream():
        body.extend(chunk)
        if len(body) > 128000:
            raise HTTPException(status_code=413, detail="Request too large")
    try:
        payload = ParseRequest.model_validate_json(body)
    except ValueError:
        raise HTTPException(status_code=422, detail="Invalid requirements request") from None
    try:
        return await parse_requirements(payload)
    except Exception as error:
        logger.warning("Requirements parsing failed; category=%s; no operation executed", type(error).__name__)
        raise HTTPException(status_code=503, detail="Requirements parsing unavailable; input retained") from None
