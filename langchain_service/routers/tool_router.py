from fastapi import APIRouter, HTTPException

from backend_client import BackendError, get_backend_client
from schemas import (
    CourseSearchRequest,
    DifyResponse,
    ModifyLessonRequest,
    ScheduleQueryRequest,
    StartSolveRequest,
    TaskProgressRequest,
)
from tools.course_query_tool import _format_combined_results
from tools.solver_tool import format_task_progress

router = APIRouter(prefix="/tools", tags=["tools"])


@router.post("/query-schedule", response_model=DifyResponse)
async def query_schedule(payload: ScheduleQueryRequest) -> DifyResponse:
    if not payload.teacher_name and not payload.class_name:
        raise HTTPException(status_code=400, detail="teacher_name or class_name is required")

    client = get_backend_client()
    keyword = payload.teacher_name or payload.class_name or ""
    result = await client.list_courses(
        semester=payload.semester_code, keyword=keyword, page_size=50
    )
    historical = await client.search_historical_timetable(
        semester_code=payload.semester_code, keyword=keyword
    )

    records = list(result.records)
    if payload.teacher_name:
        records = [
            c for c in records
            if c.teacher and payload.teacher_name in c.teacher
        ]
    if payload.class_name:
        records = [
            c for c in records
            if (c.classGroup and payload.class_name in c.classGroup)
            or any(payload.class_name in cg for cg in c.classGroups)
        ]

    historical_records = list(historical)
    if payload.teacher_name:
        historical_records = [
            item for item in historical_records
            if item.teacherName and payload.teacher_name in item.teacherName
        ]
    if payload.class_name:
        historical_records = [
            item for item in historical_records
            if item.classGroup and payload.class_name in item.classGroup
        ]

    text = (
        _format_combined_results(records, historical_records, payload.semester_code)
        if records or historical_records
        else "未找到匹配的课程记录。"
    )

    return DifyResponse(
        success=True,
        data={
            "count": len(records) + len(historical_records),
            "text": text,
            "records": [record.model_dump() for record in records],
            "historical_records": [record.model_dump() for record in historical_records],
        },
    )


@router.post("/modify-lesson", response_model=DifyResponse)
async def modify_lesson(payload: ModifyLessonRequest) -> DifyResponse:
    if payload.apply:
        return DifyResponse(success=False, message="请通过当前会话的服务端预览动作编号确认调课；工具入口仅提供校验。")
    client = get_backend_client()
    timeslot_id = payload.target_timeslot_id
    if timeslot_id is None:
        if payload.target_day is None or payload.target_period is None:
            raise HTTPException(
                status_code=400,
                detail="target_timeslot_id or target_day + target_period is required",
            )
        try:
            timeslot_id = await client.resolve_timeslot(payload.lesson_id, payload.target_day, payload.target_period)
        except BackendError:
            return DifyResponse(success=False, message="目标时段不符合该课表的节次、跨段规则或当前权限。")

    check = await client.check_swap(payload.lesson_id, timeslot_id)
    if not check.valid:
        return DifyResponse(
            success=False,
            message="调课校验未通过",
            data={"valid": False, "violations": check.violations},
        )

    return DifyResponse(
        success=True,
        message="调课校验通过，尚未执行修改",
        data={"valid": True, "lesson_id": payload.lesson_id, "target_timeslot_id": timeslot_id},
    )

@router.post("/start-solve", response_model=DifyResponse)
async def start_solve(payload: StartSolveRequest) -> DifyResponse:
    return DifyResponse(success=False, message="请通过 /invoke 在当前请求明确发出开始排课指令；独立工具入口不能获得用户授权。")


@router.post("/task-progress", response_model=DifyResponse)
async def task_progress(payload: TaskProgressRequest) -> DifyResponse:
    client = get_backend_client()
    result = await client.get_task_result(payload.task_id)
    return DifyResponse(
        success=True,
        data={
            "task": result.model_dump(),
            "text": format_task_progress(result),
        },
    )


@router.post("/search-courses", response_model=DifyResponse)
async def search_courses(payload: CourseSearchRequest) -> DifyResponse:
    client = get_backend_client()
    result = await client.list_courses(
        semester=payload.semester,
        keyword=payload.keyword or "",
        page=payload.page,
        page_size=payload.pageSize,
    )
    return DifyResponse(success=True, data=result.model_dump())
