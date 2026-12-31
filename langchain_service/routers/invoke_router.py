from uuid import uuid4

from fastapi import APIRouter, HTTPException

from agent_service import get_agent_service, state_from_legacy
from schemas import ConversationState, DifyRequest, DifyResponse
from agent_runtime.tracing import request_trace

router = APIRouter()


@router.post("/invoke", response_model=DifyResponse)
def invoke_agent(payload: DifyRequest) -> DifyResponse:
    try:
        service = get_agent_service()
        state = payload.state or state_from_legacy(payload.metadata)
        if payload.metadata and state == type(state)():
            state = state_from_legacy(payload.metadata)
        with request_trace(payload.trace_id or None):
            result = service.invoke_with_state(payload.input, state, payload.chat_history_text, backend_mode=payload.runtime_mode == 'backend')
        conversation_id = payload.conversation_id or payload.session_id
        state_update = result["state_update"]
        return DifyResponse(
            success=True,
            data={
                "output": result["output"],
                "answer": result["output"],
                "need_user_reply": result["need_user_reply"],
                "action": result["action"],
                "conversation_id": conversation_id,
                "session_id": payload.session_id,
                "metadata": result["metadata"],
                "state_update": state_update,
                "tool_calls": result["tool_calls"],
                "routing": result.get("routing"),
                "trace": result.get("trace"),
                "model": result.get("model"),
                "backend_command": result.get("backend_command"),
                "pendingAction": result.get("pendingAction"),
                "pending_action": result.get("pending_action"),
                "semester_code": state_update.get("semester_code", ""),
                "task_id": state_update.get("task_id", ""),
                "last_lesson_id": state_update.get("last_lesson_id", 0),
                "pending_intent": state_update.get("pending_intent", ""),
                "pending_slots": state_update.get("pending_slots", "{}"),
                "last_agent_question": state_update.get("last_agent_question", ""),
                "context_summary": state_update.get("context_summary", ""),
                "soft_constraint_state": state_update.get("soft_constraint_state", "{}"),
            },
        )
    except Exception as exc:
        raise HTTPException(status_code=500, detail="助手请求处理失败，请稍后重试。") from exc


@router.post("/reset", response_model=DifyResponse)
def reset_agent_state() -> DifyResponse:
    state = ConversationState().model_dump()
    conversation_id = f"lc-{uuid4()}"
    return DifyResponse(
        success=True,
        data={
            "conversation_id": conversation_id,
            "session_id": conversation_id,
            "state_update": state,
            **state,
        },
    )
