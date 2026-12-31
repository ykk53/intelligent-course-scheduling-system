"""Configured chat model factory; provider and dependencies remain unchanged."""
from langchain_core.language_models import BaseChatModel
from langchain_openai import ChatOpenAI



class RuntimeDeepSeekChat(ChatOpenAI):
    """Preserve private per-invocation reasoning required by DeepSeek thinking tool rounds.

    Installed langchain-openai 0.3 drops this vendor field in both directions.
    It is never returned to Java, stored in conversation history, or logged.
    """
    def _create_chat_result(self, response, generation_info=None):
        result = super()._create_chat_result(response, generation_info)
        raw = response if isinstance(response, dict) else response.model_dump()
        for generation, choice in zip(result.generations, raw.get("choices", [])):
            reasoning = choice.get("message", {}).get("reasoning_content")
            if isinstance(reasoning, str):
                generation.message.additional_kwargs["reasoning_content"] = reasoning
        return result

    def _get_request_payload(self, input_, *, stop=None, **kwargs):
        payload = super()._get_request_payload(input_, stop=stop, **kwargs)
        for message, wire in zip(self._convert_input(input_).to_messages(), payload["messages"]):
            reasoning = message.additional_kwargs.get("reasoning_content")
            if message.type == "ai" and isinstance(reasoning, str):
                wire["reasoning_content"] = reasoning
        return payload


def _create_llm(settings, *, runtime_v3: bool = False) -> BaseChatModel:
    provider = settings.llm_provider
    strict = runtime_v3 and getattr(settings, "agent_runtime_strict_tools", "disabled") == "enabled"
    if strict and provider != "deepseek":
        raise ValueError("Runtime strict tools require the DeepSeek adapter")
    if runtime_v3 and getattr(settings, "agent_runtime_thinking", "disabled") == "enabled" and provider != "deepseek":
        raise ValueError("Runtime thinking requires the DeepSeek adapter")
    if provider == "deepseek":
        if not settings.deepseek_api_key:
            raise ValueError("DEEPSEEK_API_KEY is missing in .env")
        model_class = RuntimeDeepSeekChat if runtime_v3 else ChatOpenAI
        return model_class(
            model=settings.deepseek_model,
            temperature=settings.llm_temperature,
            api_key=settings.deepseek_api_key,
            base_url="https://api.deepseek.com/beta" if strict else "https://api.deepseek.com/v1",
            extra_body={"thinking": {"type": getattr(settings, "agent_runtime_thinking", "disabled") if runtime_v3 else "disabled"}},
            reasoning_effort=getattr(settings,"agent_runtime_reasoning_effort","low") if runtime_v3 and getattr(settings,"agent_runtime_thinking","disabled")=="enabled" else None,
            request_timeout=30 if runtime_v3 else 20,
            max_retries=0 if runtime_v3 else 1,
            max_tokens=4096 if runtime_v3 else 800,
        )
    # default: zhipu (also OpenAI-compatible)
    if not settings.zhipuai_api_key:
        raise ValueError("ZHIPUAI_API_KEY is missing in .env")
    return ChatOpenAI(
        model=settings.llm_model,
        temperature=settings.llm_temperature,
        api_key=settings.zhipuai_api_key,
        base_url="https://open.bigmodel.cn/api/paas/v4",
        extra_body={"thinking": {"type": "disabled"}},
        request_timeout=30 if runtime_v3 else 20,
        max_retries=0 if runtime_v3 else 1,
        max_tokens=4096 if runtime_v3 else 800,
    )
