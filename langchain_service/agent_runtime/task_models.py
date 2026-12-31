"""Typed semantic decisions and conversation stages; no execution authority lives here."""
from typing import Literal
from pydantic import BaseModel, ConfigDict, Field

Intent = Literal['teacher_schedule', 'class_schedule', 'course_search', 'analysis', 'free_busy', 'progress',
                 'draft_list', 'draft_diff', 'draft_analysis', 'exclusions', 'exclusion_reason',
                 'policy', 'move_lesson', 'batch_move', 'swap_lessons', 'alternative_choice',
                 'start_schedule', 'undo', 'change_history', 'help', 'greeting', 'cancel', 'unknown']


class TaskSlots(BaseModel):
    model_config = ConfigDict(extra='forbid')
    semester_code: str = Field(default='', max_length=20)
    teacher_name: str = Field(default='', max_length=100)
    class_name: str = Field(default='', max_length=100)
    course_name: str = Field(default='', max_length=200)
    keyword: str = Field(default='', max_length=200)
    day: int | None = Field(default=None, ge=1, le=7)
    period: int | None = Field(default=None, ge=1, le=18)
    end_period: int | None = Field(default=None, ge=1, le=18)
    part: Literal['', '上午', '下午', '晚上'] = ''
    source_day: int | None = Field(default=None, ge=1, le=5)
    source_period: int | None = Field(default=None, ge=1, le=18)
    source_part: Literal['', '上午', '下午', '晚上'] = ''
    draft_slot: int | None = Field(default=None, ge=1, le=3)
    compare_draft_slot: int | None = Field(default=None, ge=1, le=3)
    alternative_index: int | None = Field(default=None, ge=1, le=5)
    entity_kind: Literal['', 'teacher', 'class', 'teachers', 'classes'] = ''
    wants_free: bool = True
    task_id: str = Field(default='', max_length=100)
    other_class_name: str = Field(default='', max_length=100)
    other_course_name: str = Field(default='', max_length=200)
    other_day: int | None = Field(default=None, ge=1, le=5)
    other_period: int | None = Field(default=None, ge=1, le=18)


class SemanticDecision(BaseModel):
    model_config = ConfigDict(extra='forbid')
    intent: Intent
    slots: TaskSlots = Field(default_factory=TaskSlots)
    continuation: bool = False
    reset_time_filter: bool = False
    needs_clarification: bool = False
    multiple_intents: list[Intent] = Field(default_factory=list, max_length=3)


class TaskFrame(BaseModel):
    model_config = ConfigDict(extra='allow')
    intent: Intent = 'unknown'
    phase: Literal['collecting', 'ready', 'awaiting_confirmation', 'completed', 'cancelled', 'failed'] = 'ready'
    slots: TaskSlots = Field(default_factory=TaskSlots)
    missing_slots: list[str] = Field(default_factory=list)
    original_request: str = ''
    decision_source: Literal['rules', 'continuation', 'semantic_model', 'unavailable'] = 'rules'
    pending_action_id: str = ''
