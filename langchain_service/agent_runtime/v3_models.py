"""Versioned read-only runtime contract. Transport authority never enters model messages."""
import json
from datetime import datetime
from typing import Literal
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from pydantic_core import PydanticCustomError

PROTOCOL = "agent-runtime-v3"


class StrictModel(BaseModel):
    model_config = ConfigDict(extra="forbid", strict=True)


class Budget(StrictModel):
    model_calls: int = Field(default=6, ge=1, le=6)
    tool_calls: int = Field(default=8, ge=1, le=8)


class RecentMessage(StrictModel):
    role: Literal["user", "assistant"]
    content: str = Field(max_length=6000)


class StatePatch(StrictModel):
    goal: str | None = Field(default=None, max_length=1000)
    focus_refs: list[str] = Field(default_factory=list, max_length=8, description="只能填写本轮读取工具返回的source_ref；没有读取课表时必须为空数组。不得填写学期、班级名或evidence_refs。")
    preferences: list[str] = Field(default_factory=list, max_length=10)
    open_questions: list[str] = Field(default_factory=list, max_length=10)
    preview_intent: Literal["keep", "replace", "cancel"] = "keep"

    @field_validator("goal")
    @classmethod
    def normalize_goal(cls, value):
        return value.strip() or None if isinstance(value, str) else value

    @model_validator(mode="after")
    def bounded_items(self):
        if any(len(item) > 500 for values in (self.focus_refs, self.preferences, self.open_questions) for item in values):
            raise ValueError("State item too long")
        return self


class RuntimeRequest(StrictModel):
    protocol_version: Literal["agent-runtime-v3"]
    request_id: str
    trace_id: str
    session_ref: str = Field(min_length=1, max_length=64)
    input: str = Field(min_length=1, max_length=4000)
    runtime_context: dict
    conversation_state: StatePatch = Field(default_factory=StatePatch)
    recent_messages: list[RecentMessage] = Field(default_factory=list, max_length=40)
    deadline_at: str
    budget: Budget = Field(default_factory=Budget)
    tool_context_ref: str = Field(min_length=32, max_length=100, repr=False, exclude=True)
    runtime_build: str = Field(min_length=1, max_length=100)

    @model_validator(mode="after")
    def valid_envelope(self):
        for value in (self.request_id, self.trace_id):
            UUID(value)
        deadline = datetime.fromisoformat(self.deadline_at.replace("Z", "+00:00"))
        if deadline.tzinfo is None:
            raise ValueError("Deadline requires timezone")
        if len(json.dumps(self.runtime_context, ensure_ascii=False)) > 24000:
            raise ValueError("Context too large")
        if sum(len(message.content) for message in self.recent_messages) > 16000:
            raise ValueError("History too large")
        return self


class ToolResult(StrictModel):
    status: Literal["ok", "empty", "ambiguous", "unavailable", "stale", "forbidden"]
    source_ref: str | None = None
    evidence_refs: list[str] = Field(default_factory=list)
    scope: dict = Field(default_factory=dict)
    source_version: str | None = None
    facts: dict = Field(default_factory=dict)
    missing_fields: list[str] = Field(default_factory=list)
    candidates: list[dict] = Field(default_factory=list)
    truncated: bool = False
    next_cursor: int | None = None
    error: dict | None = None


class CandidateProposal(StrictModel):
    candidate_ref: str = Field(min_length=1, max_length=100)


class ConditionalAdvice(StrictModel):
    kind: Literal["prefer_metric", "verify_constraint", "external_assumption", "review_preview", "clarify_priority"]
    evidence_ref: str | None = Field(default=None, max_length=100)
    metric: Literal["class_blocks", "class_periods", "teaching_days", "longest_free_weekday_run", "longest_free_week_run", "class_overlaps", "teacher_overlaps", "max_daily_class_periods", "max_daily_occupied_periods"] | None = None
    direction: Literal["maximize", "minimize"] | None = None
    topic: Literal["teacher_other_classes", "course_block_integrity", "native_feasibility", "actual_commute", "calendar_and_clock", "other_tasks"] | None = None


class DialogueDiscussion(StrictModel):
    goal: str | None = Field(default=None,max_length=1000)
    preferences: list[str] = Field(default_factory=list,max_length=10)
    open_questions: list[str] = Field(default_factory=list,max_length=10)

class DialogueSubmission(StrictModel):
    dialogue: str = Field(min_length=1,max_length=600,description="自然回答当前问题，默认1–3短段；仅角色能力、一般概念、普通交流或拒绝未经核实断言，不包含具体本地课表数字、政策条款或动作结果。")
    discussion: DialogueDiscussion = Field(default_factory=DialogueDiscussion)
    query_control: Literal["keep","await_semester","cancel_query"] = "keep"

class BusinessReply(StrictModel):
    text: str = Field(min_length=1,max_length=1200,description="简短自然地回应目标和提出下一步。所有具体课程/班级/时间/数量/可行性事实仅用{{fact:实际编号}}占位，原生事实片段由Java填入；其余只写衔接、提问和条件思路，不作新事实断言。")
    fact_refs: list[str] = Field(default_factory=list,max_length=8,description="与text占位符完全对应的本轮reply_facts.fact_ref，不能自己生成。")
    next_step: Literal["none","confirm_identity","choose_task","choose_optimization_tasks","search_slots","choose_slot","provide_target","review_preview"] = "none"

class Submission(StrictModel):
    status: Literal["answer", "clarify", "partial", "failed", "proposal"]
    response_kind: Literal["conversation", "business"] = "business"
    query_control: Literal["keep","await_semester","cancel_query"] = "keep"
    reply: BusinessReply | None = None
    dialogue: str = Field(default="",max_length=600,description="直接回答当前问题，默认简短1–3段；仅普通交流、真实身份能力或一般概念，不得包含具体课表/学校政策/动作结果等本地业务断言。business模式不展示此字段。")
    # Backward-compatible private transport field. It is absent from model tools
    # and must never be used for the new Java factual body.
    answer: str = Field(default="", max_length=12000)
    fact_row_refs: list[str] = Field(default_factory=list, max_length=12, description="仅选择本轮实际read_timetable返回的row_ref作为展示焦点；不填写业务ID或自由事实。单课提问不可选其它课程行。")
    fact_sections: list[Literal["previous_scopes", "conversation_assumptions", "count_definitions", "capabilities", "workdays_only", "context", "change_target"]] = Field(default_factory=list, max_length=4)
    advice: list[ConditionalAdvice] = Field(default_factory=list, max_length=3)
    evidence_refs: list[str] = Field(default_factory=list, max_length=24, description="只逐字复制本轮上下文或工具提供的evidence_refs，不自行生成引用。")
    state_patch: StatePatch = Field(default_factory=StatePatch)
    action_proposal: CandidateProposal | None = None
    warnings: list[str] = Field(default_factory=list, max_length=10)

    @model_validator(mode="after")
    def bounded_result(self):
        if self.response_kind=="conversation" and (not self.dialogue.strip() or self.status!="answer" or self.fact_sections or self.fact_row_refs or self.advice or self.action_proposal or self.reply or self.state_patch.focus_refs or self.state_patch.preview_intent!="keep"):
            raise ValueError("Conversation cannot contain business facts, proposals or preview changes")
        if any(len(item) > 500 for item in self.warnings):
            raise ValueError("Invalid answer or warning length")
        return self


class EntityArguments(StrictModel):
    semester_code: str
    entity_type: Literal["class", "teacher", "course"]
    name: str = Field(min_length=1, max_length=100)


class TimetableArguments(StrictModel):
    semester_code: str
    source: Literal["saved", "draft", "latest_plan"] = "saved"
    draft_slot: int = Field(default=0, ge=0, le=3, description="source=saved时必须0；source=draft时必须1、2或3。")
    class_name: str = Field(default="", max_length=100, description="不筛选时传空字符串，不接受null。")
    teacher_name: str = Field(default="", max_length=100, description="不筛选时传空字符串，不接受null。")
    course_name: str = Field(default="", max_length=100, description="不筛选时传空字符串，不接受null。")
    course_id: int | None = Field(default=None, gt=0, le=9007199254740991)
    day: int = Field(default=0, ge=0, le=7, description="整周为0；周一至周日为1到7，不接受null。")
    source_ref: str | None = None
    cursor: int = Field(default=0, ge=0, le=100000)
    limit: int = Field(default=12, ge=1, le=100, description="原生每页最多12条，超过时按next_cursor继续；完整统计不受分页影响。")

    @model_validator(mode="after")
    def matching_source(self):
        if (self.source == "draft") != (self.draft_slot > 0):
            raise PydanticCustomError("source_selection_mismatch", "draft source requires draft_slot 1..3; saved source requires draft_slot 0")
        return self


class SourceListArguments(StrictModel):
    semester_code: str = Field(min_length=1, max_length=100)


class CompareArguments(StrictModel):
    left: TimetableArguments
    right: TimetableArguments


class RulesArguments(StrictModel):
    semester_code: str = Field(min_length=1, max_length=100)
    source_ref: str | None = None
    cursor: int = Field(default=0, ge=0, le=100000)
    limit: int = Field(default=100, ge=1, le=100)


class CandidateMoveArguments(StrictModel):
    row_ref: str = Field(min_length=1, max_length=100)
    target_day: int = Field(ge=1, le=5)
    target_start: int = Field(ge=1, le=18)


class ChangeCandidateArguments(StrictModel):
    source_ref: str = Field(min_length=1, max_length=100)
    moves: list[CandidateMoveArguments] = Field(min_length=1, max_length=12)


class AvailableSlotsArguments(StrictModel):
    source_ref: str = Field(min_length=1, max_length=100)
    row_ref: str = Field(min_length=1, max_length=100)
    row_refs: list[str] = Field(default_factory=list, max_length=2, description="用户已选理论与实验一起调整时，复制同一source_ref下本轮真实两个row_ref；仅单课时传空列表。不能默认只查其中一部分。")
    preferred_day: int = Field(default=0, ge=0, le=5, description="排序偏好，不是硬筛选；0为不指定。")
    preferred_start: int = Field(default=0, ge=0, le=18, description="仅配合非0 preferred_day作为排序偏好；0为不指定。")
    limit: int = Field(default=3, ge=1, le=5)
    avoid_friday_afternoon: bool = Field(default=True, description="原服务的排序偏好，不保证排除所有周五下午备选。")
    required_part: Literal["any","morning","afternoon","evening","daytime"] = Field(default="any",description="整个课块的硬筛选；白天用daytime（上午或下午，排除晚间），晚上用evening，不需先指定星期。")


class TaskProgressArguments(StrictModel):
    semester_code: str = Field(min_length=1, max_length=100)
    task_id: str = Field(default="", pattern=r"^(?:[1-9][0-9]{0,17})?$", description="明确任务编号；未指定编号时传空字符串，查询本人在该学期最新创建的任务。")


class HistoryArguments(StrictModel):
    semester_code: str = Field(min_length=1, max_length=100)
    limit: int = Field(default=10, ge=1, le=20)


class OptimizationScopeArguments(StrictModel):
    semester_code: str = Field(min_length=1, max_length=20)
    class_name: str = Field(min_length=1, max_length=100)
    mode: Literal["BALANCE", "INSERT"] = Field(description="BALANCE均衡已排课，INSERT给待排课找位置。按用户本轮目标选模式；修订沿用原任务模式。")


MAX_OPTIMIZATION_REQUESTED_TASKS = 20


class OptimizationPrepareArguments(OptimizationScopeArguments):
    requested_course_ids: list[int] = Field(default_factory=list, max_length=MAX_OPTIMIZATION_REQUESTED_TASKS, description="只复制本轮read_optimization_scope返回的真实待排教学任务course_id；单次最多20项，不截断全部补入请求；绑定理论实验整组选择。")
    locked_course_ids: list[int] = Field(default_factory=list, max_length=200)
    allow_cross_class: bool = True
    max_moves: int = Field(default=12, ge=0, le=24, description="用户未明确给出移动数量上限时用12。尽量少改属于偏好，不等于限制为0或1。")
    requirements_text: str = Field(default="", max_length=1000, description="只填写用户追加的时间/软要求原文；均衡或补入目标由mode表示，允许调整和不要执行是流程边界，不能重复放入此字段。无追加要求传空字符串。Java编译后生效，不编造已确认要求。")


class OptimizationReferenceArguments(StrictModel):
    semester_code: str = Field(min_length=1, max_length=20)
    preparation_id: str = Field(min_length=36, max_length=36)


class OptimizationRevisionArguments(OptimizationPrepareArguments):
    preparation_id: str = Field(min_length=36, max_length=36)
    revision: int = Field(ge=1)


class OptimizationVersionArguments(OptimizationReferenceArguments):
    revision: int = Field(ge=1)


class OptimizationSelectArguments(OptimizationVersionArguments):
    candidate_id: str = Field(min_length=16, max_length=16)
    candidate_hash: str = Field(min_length=64, max_length=64)


TOOL_ARGUMENTS = {"resolve_entities": EntityArguments,
                  "read_timetable": TimetableArguments, "analyze_timetable": TimetableArguments,
                  "compare_timetables": CompareArguments,
                  "list_timetable_sources": SourceListArguments, "read_rules_and_exclusions": RulesArguments,
                  "check_change_candidates": ChangeCandidateArguments,
                  "find_available_slots": AvailableSlotsArguments, "read_task_progress": TaskProgressArguments,
                  "read_change_history": HistoryArguments,
                  "read_optimization_scope": OptimizationScopeArguments,
                  "prepare_schedule_optimization": OptimizationPrepareArguments,
                  "read_schedule_optimization": OptimizationReferenceArguments,
                  "revise_schedule_optimization": OptimizationRevisionArguments,
                  "select_schedule_optimization": OptimizationSelectArguments,
                  "cancel_schedule_optimization": OptimizationVersionArguments,
                  "prepare_schedule_optimization_undo": OptimizationVersionArguments}

PREPARATION_TOOLS = frozenset({"prepare_schedule_optimization", "revise_schedule_optimization",
                               "select_schedule_optimization", "cancel_schedule_optimization", "prepare_schedule_optimization_undo"})
READ_TOOLS = frozenset(TOOL_ARGUMENTS) - PREPARATION_TOOLS
NATIVE_TOOLS = frozenset(TOOL_ARGUMENTS)
