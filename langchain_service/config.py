import os
from functools import lru_cache

from dotenv import load_dotenv

load_dotenv()


class Settings:
    def __init__(self) -> None:
        # ── LLM provider switch ──
        self.llm_provider: str = os.getenv("LLM_PROVIDER", "zhipu")

        # ── Zhipu ──
        self.zhipuai_api_key: str = os.getenv("ZHIPUAI_API_KEY", "")
        self.llm_model: str = os.getenv("LLM_MODEL", "glm-4.5-flash")
        self.llm_temperature: float = float(os.getenv("LLM_TEMPERATURE", "0.1"))

        # ── DeepSeek ──
        self.deepseek_api_key: str = os.getenv("DEEPSEEK_API_KEY", "")
        self.deepseek_model: str = os.getenv("DEEPSEEK_MODEL", "deepseek-v4-flash")

        # ── Backend ──
        self.backend_base_url: str = os.getenv("BACKEND_BASE_URL", "http://127.0.0.1:8080")
        self.backend_admin_username: str = os.getenv("BACKEND_ADMIN_USERNAME", "")
        self.backend_admin_password: str = os.getenv("BACKEND_ADMIN_PASSWORD", "")
        self.log_level: str = os.getenv("LOG_LEVEL", "INFO")
        # v3 is opt-in; a missing service key always closes the internal entry.
        self.agent_runtime_service_key: str = os.getenv("AGENT_RUNTIME_SERVICE_KEY", "")
        self.agent_runtime_build: str = os.getenv("AGENT_RUNTIME_BUILD", "agent-v3-facts-20261031")
        self.agent_runtime_thinking: str = os.getenv("AGENT_RUNTIME_THINKING", "disabled")
        if self.agent_runtime_thinking not in {"enabled", "disabled"}:
            raise ValueError("Invalid AGENT_RUNTIME_THINKING mode")
        self.agent_runtime_reasoning_effort: str = os.getenv("AGENT_RUNTIME_REASONING_EFFORT", "low")
        if self.agent_runtime_reasoning_effort not in {"low", "high", "max"}:
            raise ValueError("Invalid AGENT_RUNTIME_REASONING_EFFORT mode")
        self.agent_runtime_strict_tools: str = os.getenv("AGENT_RUNTIME_STRICT_TOOLS", "enabled" if self.llm_provider == "deepseek" else "disabled")
        if self.agent_runtime_strict_tools not in {"enabled", "disabled"}:
            raise ValueError("Invalid AGENT_RUNTIME_STRICT_TOOLS mode")
        self.agent_runtime_fact_review: str = os.getenv("AGENT_RUNTIME_FACT_REVIEW", "disabled")
        if self.agent_runtime_fact_review not in {"enabled", "disabled"}:
            raise ValueError("Invalid AGENT_RUNTIME_FACT_REVIEW mode")
        self.agent_runtime_protocol: str = os.getenv("AGENT_RUNTIME_PROTOCOL", "v2")

    @property
    def backend_api_url(self) -> str:
        return f"{self.backend_base_url}/api"


@lru_cache(maxsize=1)
def get_settings() -> Settings:
    return Settings()
