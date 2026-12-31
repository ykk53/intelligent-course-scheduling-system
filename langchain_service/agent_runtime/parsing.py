"""Parsing responsibilities extracted from the agent entry point."""
import json
import re
from typing import Any


SEMESTER_PATTERN = re.compile(r"20\d{2}-20\d{2}-[12]")


def explicit_target_clause(text: str) -> dict | None:
    """Ground a trailing standalone time clause after a relocation request.

    A time before the relocation verb describes the source and is not a target.
    Multiple times are left to structured interpretation and domain validation.
    """
    match=re.search(r'[，,；;]\s*((?:周|星期|礼拜)[一二三四五六日天](?:(?:上午|下午|晚上))?(?:第?[0-9一二三四五六七八九十至到\-]+节)?)\s*[。！!]?$',text)
    if not match:return None
    prefix=text[:match.start()]
    if not re.search(r'挪|移动|调整|调|改|安排|换|另找|另选',prefix):return None
    if re.search(r'(?:周|星期|礼拜)[一二三四五六日天]',prefix):return None
    target=match[1].replace('礼拜','星期')
    periods=_parse_period_range(target)
    return {'day':_parse_weekday(target),'period':periods[0] if periods else None,
            'end_period':periods[1] if periods else None,'part':_parse_part(target)}


TASK_ID_PATTERN = re.compile(r"\b[A-Za-z][A-Za-z0-9_-]{2,}\b")


LESSON_ID_PATTERN = re.compile(r"(?:lessonId|lesson_id|课程ID|课程序号)\s*[:：]?\s*(\d+)", re.IGNORECASE)


def _exclusion_intent(text: str) -> str:
    if not text:
        return ""
    list_words = [
        "哪些课程被排除", "排除了哪些", "排除课程", "被排除的课程",
        "自动排除", "手动排除", "没排的课程", "哪些课没排", "不参与排课", "未参与排课", "没有参与排课",
    ]
    explain_words = [
        "为什么没排", "为什么没有排", "怎么没排", "没排上",
        "被排除了吗", "是不是被排除", "排除原因", "怎么没安排",
    ]
    if any(word in text for word in list_words):
        return "list"
    if any(word in text for word in explain_words):
        return "explain"
    if re.search(r"(为什么|为啥|怎么).{0,40}(?:没排|没有排|没排上|没安排)", text):
        return "explain"
    return ""


FREE_BUSY_WORDS = [
    "有课吗", "有空吗", "没课吗", "上课吗", "有没有课", "是否上课",
    "有课", "有空", "没课", "空吗", "是空的",
]


FREE_BUSY_DAYS = ["", "周一", "周二", "周三", "周四", "周五", "周六", "周日"]


def _free_busy_kind(text: str) -> str:
    if not text or not any(word in text for word in FREE_BUSY_WORDS):
        return ""
    wants_busy = any(
        word in text for word in ["没课", "有空", "空吗", "是空的", "有课", "上课"])
    if ("哪些班级" in text or "哪些班" in text) and wants_busy:
        return "classes"
    if "哪些老师" in text and wants_busy:
        return "teachers"
    return "entities"


def _free_busy_scope(text: str, counts) -> tuple[int, int, int] | None:
    day = _parse_weekday(text)
    if day is None:
        return None
    part = _parse_part(text)
    periods = _parse_period_range(text)
    if periods is not None:
        start, end = periods
        if part:
            first, size = _part_bounds(part, counts)
            if start <= size:
                start = first + start - 1
                end = first + end - 1
        return day, max(1, start), max(start, end)
    if part:
        first, size = _part_bounds(part, counts)
        return day, first, first + size - 1
    total = counts.morning + counts.afternoon + counts.evening
    return day, 1, total


def _part_bounds(part: str, counts) -> tuple[int, int]:
    if part == "下午":
        return counts.morning + 1, counts.afternoon
    if part == "晚上":
        return counts.morning + counts.afternoon + 1, counts.evening
    return 1, counts.morning


def _parse_weekday(text: str) -> int | None:
    for index in range(1, len(FREE_BUSY_DAYS)):
        name = FREE_BUSY_DAYS[index]
        if name in text or name.replace("周", "星期") in text:
            return index
    if "周天" in text:
        return 7
    return None


def _parse_part(text: str) -> str:
    if "上午" in text:
        return "上午"
    if "下午" in text:
        return "下午"
    if "晚上" in text or "晚间" in text:
        return "晚上"
    return ""


def _parse_period_range(text: str) -> tuple[int, int] | None:
    match = re.search(r"第?(\d{1,2})(?:\s*[-~至到]\s*(\d{1,2}))?节", text)
    if match:
        start = int(match.group(1))
        end = int(match.group(2)) if match.group(2) else start
        return start, end
    sequence = re.search(r"([一二三四五六七八九])([一二三四五六七八九])节", text)
    if sequence:
        return _chinese_number(sequence.group(1)), _chinese_number(sequence.group(2))
    match = re.search(
        r"第?([一二三四五六七八九十]{1,3})(?:[~至到\-]([一二三四五六七八九十]{1,3}))?节",
        text,
    )
    if match:
        start = _chinese_number(match.group(1))
        end = _chinese_number(match.group(2)) if match.group(2) else start
        return start, end
    return None


def _chinese_number(value: str) -> int:
    mapping = {
        "一": 1, "二": 2, "三": 3, "四": 4, "五": 5, "六": 6,
        "七": 7, "八": 8, "九": 9, "十": 10, "十一": 11, "十二": 12,
        "十三": 13, "十四": 14, "十五": 15, "十六": 16, "十七": 17, "十八": 18,
    }
    return mapping.get(value, 1)


def _scope_label(day: int, start: int, end: int, counts) -> str:
    day_name = FREE_BUSY_DAYS[day]
    total = counts.morning + counts.afternoon + counts.evening
    if start == 1 and end == total:
        return f"{day_name}全天"
    if start == 1 and end == counts.morning:
        return f"{day_name}上午（第1-{end}节）"
    afternoon_start = counts.morning + 1
    afternoon_end = counts.morning + counts.afternoon
    if start == afternoon_start and end == afternoon_end:
        return f"{day_name}下午（第{start}-{end}节）"
    evening_start = counts.morning + counts.afternoon + 1
    if start == evening_start and end == total:
        return f"{day_name}晚上（第{start}-{end}节）"
    if start == end:
        return f"{day_name} 第{start}节"
    return f"{day_name} 第{start}-{end}节"


def _wants_free(text: str) -> bool:
    free_words = ["没课", "有空", "空吗", "是空的"]
    busy_words = ["有课", "上课"]
    return any(word in text for word in free_words) and not any(
        word in text for word in busy_words)


DRAFT_SLOT_PATTERN = re.compile(r"方案\s*([1-3１-３一二三])")


BARE_DRAFT_CHOICE_PATTERN = re.compile(
    r"^(?:(?:用|选|要|就)\s*)?第?\s*[1-3一二三１-３]\s*个?\s*方案[吧。！!]?$"
)


def _draft_intent(text: str) -> str:
    if not text or "方案" not in text:
        return ""
    slots = _draft_slots(text)
    if any(word in text for word in ["对比", "比较", "差异", "区别", "不同"]):
        return "diff_drafts"
    if len(slots) >= 2 and any(word in text for word in ["和", "与", "跟"]):
        return "diff_drafts"
    if any(word in text for word in [
        "分析", "评估", "评价", "检查", "合理", "质量", "有没有问题", "有什么问题", "负载", "课时",
        "空档", "课多", "课少", "怎么样", "如何",
    ]):
        return "analyze_draft"
    if any(word in text for word in [
        "列表", "哪些", "几个", "查看", "看看", "列出", "所有", "已保存", "多少",
    ]):
        return "list_drafts"
    return ""


def _draft_slots(text: str) -> list[int]:
    slots: list[int] = []
    for match in DRAFT_SLOT_PATTERN.finditer(text or ""):
        raw = match.group(1)
        if raw in "123":
            slot = int(raw)
        elif "１" <= raw <= "３":
            slot = ord(raw) - ord("１") + 1
        else:
            slot = {"一": 1, "二": 2, "三": 3}.get(raw, 0)
        if slot and slot not in slots:
            slots.append(slot)
    return slots


def _extract_semester_code(text: str) -> str:
    match = SEMESTER_PATTERN.search(text or "")
    return match.group(0) if match else ""


def _extract_task_id(text: str) -> str:
    stripped = (text or "").strip()
    if not stripped:
        return ""
    if SEMESTER_PATTERN.fullmatch(stripped):
        return ""
    explicit = re.search(r"(?:任务ID|任务 ID|taskId|task_id|ID)\s*[是为:：]?\s*([A-Za-z0-9_-]+)", stripped, re.IGNORECASE)
    if explicit:
        return explicit.group(1)
    match = TASK_ID_PATTERN.search(stripped)
    return match.group(0) if match else ""


def _extract_task_id_from_output(text: str) -> str:
    explicit = re.search(r"(?:任务ID|任务 ID|taskId|task_id|ID)\s*[是为:：]?\s*([A-Za-z0-9_-]+)", text or "", re.IGNORECASE)
    return explicit.group(1) if explicit else ""


def _extract_lesson_id(text: str) -> str:
    match = LESSON_ID_PATTERN.search(text or "")
    return match.group(1) if match else ""


def _looks_like_question(text: str) -> bool:
    stripped = (text or "").strip()
    return any(marker in stripped for marker in ["请提供", "请先提供", "需要", "请问", "？", "?"])


def _guess_intent_from_question(text: str) -> str:
    if "排课" in text:
        return "start_auto_scheduling"
    if "教师" in text or "老师" in text:
        return "query_teacher_schedule"
    if "班级" in text or "课表" in text:
        return "query_class_schedule"
    return ""


def _guess_intent_from_user_input(text: str) -> str:
    if not text:
        return ""
    if any(word in text for word in ["排课进度", "任务进度", "排课怎么样", "任务ID", "任务 ID"]):
        return "check_scheduling_progress"
    if any(word in text for word in [
        "分析", "评估", "评价", "检查", "合理", "质量", "有没有问题", "有什么问题", "负载", "课时", "空档", "课多", "课少"
    ]) and ("排课" in text or "课表" in text or _extract_teacher_name(text) or _extract_class_name(text)):
        return "analyze_schedule"
    if _extract_teacher_name(text) and any(word in text for word in ["课", "课表", "课程"]):
        return "query_teacher_schedule"
    if _extract_class_name(text) and any(word in text for word in ["课", "课表", "课程"]):
        return "query_class_schedule"
    if any(word in text for word in ["搜索", "搜一下", "搜", "查找", "查一下", "找一下"]):
        return "search_courses"
    if any(word in text for word in ["开始排课", "自动排课", "重新排课", "创建排课"]):
        return "start_auto_scheduling"
    return ""


def _extract_search_keyword(text: str) -> str:
    value = SEMESTER_PATTERN.sub(" ", text or "")
    value = re.sub(r"(请|帮我|麻烦|给我|我想|想)?\s*(搜索一下|搜索|搜一下|搜|查找一下|查找|查一下|找一下|找)", " ", value)
    value = re.sub(r"(相关的|有关的)?(课程表|课程|课表|课|信息)", " ", value)
    value = re.sub(r"(的|相关|有关)$", "", value.strip()).strip()
    value = re.sub(r"[，。！？、,.!?;；:：\s]+", " ", value).strip()
    return value


def _looks_like_lesson_change_request(text: str) -> bool:
    return bool(text) and "课" in text and any(word in text for word in ["改到", "调到", "换到", "移动到"])


def _extract_teacher_name(text: str) -> str:
    match = re.search(r"([\u4e00-\u9fa5A-Za-z·]{2,30})\s*(?:老师|教师)", text or "")
    if not match:
        return ""
    name = match.group(1)
    prefixes = [
        "完整列出", "列出", "查看",
        "只查一下", "只查询一下", "只查询", "先查一下", "先查询一下", "先查询", "先查看", "帮我查一下", "请查一下",
        "请帮我查询",
        "帮我查询",
        "麻烦查询",
        "请查询",
        "请问",
        "重新查询",
        "继续查询",
        "查询",
        "查一下",
        "帮我查",
        "我想查询",
        "想查询",
        "分析一下",
        "分析",
        "评估一下",
        "评估",
        "检查一下",
        "检查",
        "看一下",
        "对比一下",
        "对比",
        "比较一下",
        "比较",
        "请",
        "看看",
        "想知道",
        "确认是",
        "就是",
        "是",
    ]
    changed = True
    while changed:
        changed = False
        for prefix in prefixes:
            if name.startswith(prefix):
                name = name[len(prefix):]
                changed = True
                break
    return name.strip()


def _extract_class_name(text: str) -> str:
    normalized = re.sub(r"方案\s*[1-3１-３一二三]\s*(?:中|里|的)?", " ", text or "")
    match = re.search(r"([\u4e00-\u9fa5A-Za-z0-9（）()级]{2,30}班)", normalized)
    if match:
        return _strip_class_query_prefix(match.group(1).strip())
    match = re.search(
        r"([\u4e00-\u9fa5]{2,8}\d{3,4})(?:[这该本]?学期)?(?:(?:周|星期)[一二三四五六日天](?:上午|下午|晚上)?)?(?:的)?"
        r"(?:课程安排|课表|课程|排课|安排|课|$)",
        normalized,
    )
    return _strip_class_query_prefix(match.group(1).strip()) if match else ""


def _strip_class_query_prefix(name: str) -> str:
    prefixes = [
        "完整列出", "列出",
        "只查一下", "只查询一下", "只查询", "只查看", "先查一下", "先查询一下", "先查询", "先查看", "帮我查一下", "请查一下", "查一下",
        "分析一下", "分析", "查询一下", "查询", "查看一下", "查看", "看看",
        "对比一下", "对比", "比较一下", "比较", "评估一下", "评估",
        "检查一下", "检查", "看一下", "看",
    ]
    changed = True
    while changed:
        changed = False
        for prefix in prefixes:
            if name.startswith(prefix) and len(name) > len(prefix):
                name = name[len(prefix):]
                changed = True
                break
    return name.strip()


def _parse_json_object(value: str | dict | None) -> dict[str, Any]:
    if isinstance(value, dict):
        return dict(value)
    if not value:
        return {}
    text = str(value)
    try:
        parsed = json.loads(text)
        return parsed if isinstance(parsed, dict) else {}
    except Exception:
        result: dict[str, Any] = {}
        for item in re.split(r"[;；,，]\s*", text):
            if "=" not in item:
                continue
            key, raw_value = item.split("=", 1)
            key = key.strip()
            raw_value = raw_value.strip()
            if key:
                result[key] = raw_value or None
        return result


def _meaningful_json_text(value: Any) -> bool:
    if value is None:
        return False
    if isinstance(value, dict):
        return any(bool(item) for item in value.values())
    text = str(value).strip()
    if not text or text in {"{}", "[]", "null", "None"}:
        return False
    parsed = _parse_json_object(text)
    if parsed:
        return any(item not in ("", None, {}, [], "{}", "[]", "null") for item in parsed.values())
    return True


def _json_string(value: Any, default: str) -> str:
    if isinstance(value, str):
        return value or default
    if value is None:
        return default
    return json.dumps(value, ensure_ascii=False)


def _slot_missing(slots: dict[str, Any], key: str) -> bool:
    return key in slots and not slots.get(key)
