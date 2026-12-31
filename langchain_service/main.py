import asyncio
import logging

from fastapi import FastAPI
from fastapi.middleware.cors import CORSMiddleware

from agent_service import get_agent_service
from backend_client import get_backend_client
from config import get_settings
from routers.invoke_router import router as invoke_router
from routers.tool_router import router as tool_router
from routers.runtime_v3_router import router as runtime_v3_router
from routers.requirements_router import router as requirements_router

settings = get_settings()
logging.basicConfig(
    level=getattr(logging, settings.log_level.upper(), logging.INFO),
    format="%(asctime)s %(levelname)s %(name)s - %(message)s",
)
logger = logging.getLogger(__name__)

app = FastAPI(
    title="LangChain Service",
    version="0.2.0",
    servers=[{"url": "http://host.docker.internal:8000", "description": "Dify Docker → Host"}],
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=["*"],
    allow_credentials=True,
    allow_methods=["*"],
    allow_headers=["*"],
)

if settings.agent_runtime_protocol not in {"v2", "v3"}:
    raise ValueError("Unknown agent runtime protocol")
if settings.agent_runtime_protocol == "v2":
    app.include_router(invoke_router)
    app.include_router(tool_router)
app.include_router(runtime_v3_router)
app.include_router(requirements_router)


@app.on_event("startup")
async def startup_check() -> None:
    if settings.agent_runtime_protocol == "v3":
        if len(settings.agent_runtime_service_key) < 32:
            raise RuntimeError("v3 requires a dedicated internal service key")
        logger.info("Read-only v3 runtime initialized; request-bound tools use service authentication")
        return
    try:
        await asyncio.wait_for(get_backend_client().ensure_authenticated(), timeout=3.0)
        logger.info("Java backend authentication check passed")
    except asyncio.TimeoutError:
        logger.warning("Java backend authentication check timed out; service will still start")
    except Exception as exc:
        logger.warning("Java backend authentication check failed: %s", exc)
    try:
        get_agent_service()
        logger.info("Agent service initialized")
    except Exception as exc:
        logger.warning("Agent service initialization failed: %s", exc)


@app.on_event("shutdown")
async def shutdown() -> None:
    await get_backend_client().close()


@app.get("/health")
def health() -> dict:
    return {"status": "ok"}


if __name__ == "__main__":
    import uvicorn

    uvicorn.run("main:app", host="0.0.0.0", port=8000, reload=True)
