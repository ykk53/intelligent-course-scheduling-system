import json
from typing import Any, Dict, List, Optional

from pydantic import BaseModel, ConfigDict, Field, field_validator, model_validator
from agent_runtime.task_models import TaskFrame


# ── Dify integration models ──────────────────────────────────────────

class ConversationState(BaseModel):
    model_config = ConfigDict(extra='allow')
    schema_version: int = 2
    task: TaskFrame | None = None
    semester_code: str = ""
    task_id: str = ""
    last_lesson_id: int = 0
    pending_intent: str = ""
    pending_slots: str = "{}"
    last_agent_question: str = ""
    context_summary: str = ""
    soft_constraint_state: str = "{}"

    @field_validator("pending_slots", "soft_constraint_state", mode="before")
    @classmethod
    def stringify_json_state(cls, value: Any) -> str:
        if value is None or value == "":
            return "{}"
        if isinstance(value, str):
            return value
        try:
            import json

            return json.dumps(value, ensure_ascii=False)
        except Exception:
            return "{}"


class DifyRequest(BaseModel):
    trace_id: str = Field(default='',max_length=36,pattern=r'^(?:[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12})?$')
    runtime_mode: str = Field(default='standalone', pattern='^(standalone|backend)$')
    input: str = Field(default="", description="User input from Dify")
    conversation_id: Optional[str] = Field(default=None, description="Dify conversation id")
    state: ConversationState = Field(default_factory=ConversationState)
    state_json: Optional[Any] = Field(default=None, description="Serialized conversation state from Java backend")
    chat_history_text: str = Field(default="", description="Recent conversation history from Java backend")
    session_id: Optional[str] = Field(default=None, description="Conversation session id")
    metadata: Dict[str, Any] = Field(default_factory=dict)

    @field_validator("input", "chat_history_text", mode="before")
    @classmethod
    def stringify_optional_text(cls, value: Any) -> str:
        if value is None:
            return ""
        if isinstance(value, str):
            return value
        try:
            return json.dumps(value, ensure_ascii=False)
        except Exception:
            return str(value)

    @field_validator("conversation_id", "session_id", mode="before")
    @classmethod
    def stringify_optional_id(cls, value: Any) -> Optional[str]:
        if value is None or value == "":
            return None
        return str(value)

    @field_validator("metadata", mode="before")
    @classmethod
    def normalize_metadata(cls, value: Any) -> Dict[str, Any]:
        if isinstance(value, dict):
            return value
        if not value:
            return {}
        if isinstance(value, str):
            try:
                parsed = json.loads(value)
                return parsed if isinstance(parsed, dict) else {}
            except Exception:
                return {}
        return {}

    @model_validator(mode="before")
    @classmethod
    def build_state_from_flat_fields(cls, data: Any) -> Any:
        if not isinstance(data, dict):
            return data
        if data.get("state"):
            return data
        if data.get("state_json"):
            try:
                state_json = data.get("state_json")
                if isinstance(state_json, str):
                    parsed_state = json.loads(state_json)
                else:
                    parsed_state = state_json
                if isinstance(parsed_state, dict):
                    data = dict(data)
                    data["state"] = parsed_state
                    return data
            except Exception:
                pass
        state_keys = {
            "semester_code",
            "task_id",
            "last_lesson_id",
            "pending_intent",
            "pending_slots",
            "last_agent_question",
            "context_summary",
            "soft_constraint_state",
        }
        flat_state = {key: data.get(key) for key in state_keys if key in data}
        if flat_state:
            data = dict(data)
            data["state"] = flat_state
        return data


class DifyResponse(BaseModel):
    success: bool
    message: str = "ok"
    data: Dict[str, Any] = Field(default_factory=dict)


# ── Java backend API wrapper ─────────────────────────────────────────

class ApiResponse(BaseModel):
    code: int = 0
    message: str = "success"
    data: Any = None


# ── Auth models ──────────────────────────────────────────────────────

class LoginRequest(BaseModel):
    username: str
    password: str


class LoginResponse(BaseModel):
    accessToken: str
    refreshToken: str
    username: str


# ── Schedule / Solver models ─────────────────────────────────────────

class SolveRequest(BaseModel):
    semesterCode: str


class SolveResult(BaseModel):
    taskId: str


class SwapCheckRequest(BaseModel):
    lessonId: int
    targetTimeslotId: int


class SwapCheckResult(BaseModel):
    valid: bool
    violations: List[str] = Field(default_factory=list)


class LessonUpdateRequest(BaseModel):
    timeslotId: int


class LessonAssignmentVO(BaseModel):
    lessonId: int
    teachingTaskId: Optional[int] = None
    courseId: Optional[int] = None
    courseName: Optional[str] = None
    teacherId: Optional[int] = None
    teacherName: Optional[str] = None
    classGroupIds: Optional[str] = None
    timeslotId: Optional[int] = None
    dayOfWeek: Optional[int] = None
    startUnit: Optional[int] = None
    spanUnits: Optional[int] = None


_DAY_MAP = {"周一": 1, "周二": 2, "周三": 3, "周四": 4, "周五": 5, "周六": 6, "周日": 7}


def day_str_to_int(day: str | None) -> int | None:
    if day is None:
        return None
    return _DAY_MAP.get(day.strip())


class PlacementDTO(BaseModel):
    """Matches Java PlacementDTO from GET /api/schedules (manual saved timetable)."""
    id: Optional[int] = None
    courseId: Optional[int] = None
    className: Optional[str] = None
    day: Optional[str] = None  # "周一"/"周二" — string, not int
    startUnit: Optional[int] = None
    span: Optional[int] = None

    @property
    def dayOfWeek(self) -> Optional[int]:
        return day_str_to_int(self.day)

    @property
    def spanUnits(self) -> Optional[int]:
        return self.span


class PlanPlacementVO(BaseModel):
    id: Optional[int] = None
    courseId: Optional[int] = None
    courseName: Optional[str] = None
    teacherName: Optional[str] = None
    className: Optional[str] = None
    day: Optional[str] = None
    dayOfWeek: Optional[int] = None
    startUnit: Optional[int] = None
    span: Optional[int] = None
    weeksText: Optional[str] = None


class PlanScheduleVO(BaseModel):
    planId: Optional[int] = None
    planName: Optional[str] = None
    versionNo: Optional[int] = None
    status: Optional[str] = None
    itemCount: int = 0
    placements: List[PlanPlacementVO] = Field(default_factory=list)
    message: Optional[str] = None


class PeriodCountsVO(BaseModel):
    morning: int = 5
    afternoon: int = 4
    evening: int = 3


class ScheduleRulesVO(BaseModel):
    periodCounts: PeriodCountsVO = Field(default_factory=PeriodCountsVO)
    allowCourseOverlap: bool = True
    allowCrossPeriod: bool = False
    version: Optional[int] = None


class EntityCandidateVO(BaseModel):
    name: Optional[str] = None
    gradeYear: Optional[int] = None
    classCode: Optional[str] = None
    distance: Optional[int] = None


class EntityResolutionVO(BaseModel):
    status: str = "not_found"
    type: Optional[str] = None
    query: Optional[str] = None
    canonicalName: Optional[str] = None
    candidates: List[EntityCandidateVO] = Field(default_factory=list)
    note: Optional[str] = None


class AlternativeSlotVO(BaseModel):
    timeslotId: Optional[int] = None
    dayOfWeek: Optional[int] = None
    day: Optional[str] = None
    startUnit: Optional[int] = None
    span: Optional[int] = None
    label: Optional[str] = None
    reason: Optional[str] = None


class AlternativeSlotsVO(BaseModel):
    targetValid: bool = False
    violations: List[str] = Field(default_factory=list)
    alternatives: List[AlternativeSlotVO] = Field(default_factory=list)
    message: Optional[str] = None


class TeacherLoadVO(BaseModel):
    teacherName: Optional[str] = None
    weeklyPeriods: int = 0
    daysWithClasses: int = 0
    maxDailyPeriods: int = 0


class ClassLoadVO(BaseModel):
    className: Optional[str] = None
    weeklyPeriods: int = 0
    maxDailyPeriods: int = 0
    gapCount: int = 0
    fridayAfternoonCount: int = 0


class ScheduleAnalysisVO(BaseModel):
    planId: Optional[int] = None
    planName: Optional[str] = None
    versionNo: Optional[int] = None
    status: Optional[str] = None
    itemCount: int = 0
    teacherCount: int = 0
    classCount: int = 0
    courseCount: int = 0
    morningPeriods: int = 0
    afternoonPeriods: int = 0
    eveningPeriods: int = 0
    fridayAfternoonCount: int = 0
    classOverlapCount: int = 0
    teacherOverlapCount: int = 0
    topTeachers: List[TeacherLoadVO] = Field(default_factory=list)
    topClasses: List[ClassLoadVO] = Field(default_factory=list)
    classOverlapExamples: List[str] = Field(default_factory=list)
    teacherOverlapExamples: List[str] = Field(default_factory=list)
    issues: List[str] = Field(default_factory=list)
    teacherFilter: Optional[str] = None
    classNameFilter: Optional[str] = None
    message: Optional[str] = None


class ScheduleDraftVO(BaseModel):
    slot: int = 0
    name: Optional[str] = None
    version: int = 0
    updatedAt: Optional[str] = None
    courseCount: int = 0
    valid: bool = True
    invalidReason: Optional[str] = None
    placements: Optional[List[PlacementDTO]] = None
    rules: Optional[Dict[str, Any]] = None
    sourceTaskId: Optional[str] = None


class ScheduleDraftChangeVO(BaseModel):
    courseId: Optional[int] = None
    courseName: Optional[str] = None
    teacherName: Optional[str] = None
    className: Optional[str] = None
    fromTime: Optional[str] = None
    toTime: Optional[str] = None


class ScheduleDraftDiffVO(BaseModel):
    fromSlot: int = 0
    toSlot: int = 0
    fromName: Optional[str] = None
    toName: Optional[str] = None
    fromVersion: int = 0
    toVersion: int = 0
    fromCourseCount: int = 0
    toCourseCount: int = 0
    addedCount: int = 0
    removedCount: int = 0
    movedCount: int = 0
    added: List[ScheduleDraftChangeVO] = Field(default_factory=list)
    removed: List[ScheduleDraftChangeVO] = Field(default_factory=list)
    moved: List[ScheduleDraftChangeVO] = Field(default_factory=list)
    affectedTeachers: List[str] = Field(default_factory=list)
    affectedClasses: List[str] = Field(default_factory=list)
    rulesChanged: bool = False
    message: Optional[str] = None


class ScheduleTaskVO(BaseModel):
    status: str = ""  # pending / running / completed / failed
    progress: Optional[float] = None
    placements: List[LessonAssignmentVO] = Field(default_factory=list)
    errorMessage: Optional[str] = None


class ScheduleRunRequest(BaseModel):
    semester: str
    constraints: List[str] = Field(default_factory=list)
    dateRange: List[str] = Field(default_factory=list)
    specialRequirements: Optional[str] = None


class ScheduleSaveRequest(BaseModel):
    semester: str
    placements: List[Dict[str, Any]] = Field(default_factory=list)


# ── Course models ────────────────────────────────────────────────────

class CourseVO(BaseModel):
    id: Optional[int] = None
    name: Optional[str] = None
    teacher: Optional[str] = None
    semesterCode: Optional[str] = None
    semesterName: Optional[str] = None
    classGroup: Optional[str] = None
    duration: Optional[int] = None
    weeks: Optional[str] = None  # Java returns e.g. "1-16周"
    lessonCount: Optional[int] = None
    location: Optional[str] = None
    classGroups: List[str] = Field(default_factory=list)


class CourseListResult(BaseModel):
    records: List[CourseVO] = Field(default_factory=list)
    total: int = 0
    page: int = 1
    pageSize: int = 20


class ExcludedCourseVO(BaseModel):
    courseId: Optional[int] = None
    courseCode: Optional[str] = None
    courseName: Optional[str] = None
    teacher: Optional[str] = None
    classGroup: Optional[str] = None
    teachingClass: Optional[str] = None
    excluded: bool = False
    automatic: bool = False


class ScheduleExclusionSettingsVO(BaseModel):
    courses: List[ExcludedCourseVO] = Field(default_factory=list)
    version: Optional[str] = None


class HistoricalTimetableEntryVO(BaseModel):
    classGroup: Optional[str] = None
    courseName: Optional[str] = None
    teacherName: Optional[str] = None
    weeksText: Optional[str] = None
    dayOfWeek: Optional[int] = None
    startUnit: Optional[int] = None
    spanUnits: Optional[int] = None
    location: Optional[str] = None


# ── Tool request models ──────────────────────────────────────────────

class ScheduleQueryRequest(BaseModel):
    semester_code: str
    teacher_name: Optional[str] = None
    class_name: Optional[str] = None


class ModifyLessonRequest(BaseModel):
    lesson_id: int
    target_day: Optional[int] = None
    target_period: Optional[int] = None
    target_timeslot_id: Optional[int] = None
    apply: bool = False


class TaskProgressRequest(BaseModel):
    task_id: str


class CourseSearchRequest(BaseModel):
    semester: str
    keyword: Optional[str] = None
    page: int = 1
    pageSize: int = 50


class StartSolveRequest(BaseModel):
    semester_code: str
