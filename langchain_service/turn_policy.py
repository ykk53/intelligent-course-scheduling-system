"""Request-scoped execution policy. Model-supplied tool arguments cannot grant permission."""

import re
from contextlib import contextmanager
from contextvars import ContextVar

_start_allowed = ContextVar("schedule_start_allowed", default=False)
_CANCEL = re.compile(r"取消|算了|不用了|不弄了|先等等|等一下|停一下|先不(?:改|调|排|执行)|暂停|停止|不用(?:改|调|排|执行)|不要(?:再)?(?:改|调|排|执行)|先别|暂不|暂时不")
_NEGATIVE = re.compile(r"(?:不需要|不想|不用|不要|先别|别|暂不|暂时不|先不|不(?=改|调|排|执行|开始|启动|换)|取消|停止|暂停)[^，。！？；,!?;\n]{0,120}(?:开始|启动|排课|调课|调整|修改|执行|改到|调到|换到|移动|交换|换课|撤销|改|调|排)")
_READ = re.compile(r"查询|查一下|查查|查看|看看|看一下|列出|搜索|搜索|有哪些|有什么|有课吗|课表|进度|分析|对比|比较|你能做什么|能做什么|怎么|如何|为什么|是否|能否|可以吗|会不会")


def clauses(text: str) -> list[str]:
    return [part.strip() for part in re.split(r"[，。！？；,!?;\n]|但是|不过|然后|而是", text or "") if part.strip()]


def is_negative_write(text: str) -> bool:
    return bool(_NEGATIVE.search(text or ""))


def is_cancellation(text: str) -> bool:
    return bool(_CANCEL.search(text or "") or is_negative_write(text))


def explicit_start(text: str) -> bool:
    # A question or quoted example is not an instruction to start the solver.
    if re.search(r"(?:开始|启动|重新)(?:自动)?排课\s*[？?]", text or ""):
        return False
    command = re.compile(
        r"(?:(?:请|帮我|麻烦|现在|立即|马上|直接|确认|那就|好的|好|我想|我要|可以|为|给|在|针对|本学期|当前学期|这个学期|学期|\s))*"
        r"(?:(?:开始|启动|重新开始|重新启动|重新)(?:自动)?排课|自动排课|创建排课(?:任务)?)"
        r"(?:吧|了|一下|任务|谢谢|请执行|\s)*"
    )
    return any(command.fullmatch(re.sub(r"20\d{2}-20\d{2}-[12]", "", part))
               and not is_negative_write(part) for part in clauses(text))


def positive_request(text: str) -> str:
    """Keep corrections and independent read requests, discard cancelled clauses."""
    return "，".join(part for part in clauses(text) if not is_negative_write(part)
                    and not re.fullmatch(r"(?:请)?(?:取消|算了|先别执行|先不执行|停止|暂停)(?:刚才的?|此次|这次|那个|操作|调课|调整|排课|吧|了|谢谢)*", part))


def is_read_request(text: str) -> bool:
    return bool(_READ.search(text or "")) and not explicit_start(text)


def room_change_requested(text: str) -> bool:
    for part in clauses(text):
        if not re.search(r"教室|地点", part):
            continue
        if re.search(r"不用管|不管|不用换|不要换|不换|不调整|不用调整|不涉及|忽略|无需|不用改|不要改|不改", part):
            continue
        if re.search(r"(?:换|改|调|更换|调整|修改|安排|分配).{0,8}(?:教室|地点)|(?:教室|地点).{0,8}(?:换|改|调整|修改)", part):
            return True
    return False


@contextmanager
def request_permissions(text: str):
    token = _start_allowed.set(explicit_start(text))
    try:
        yield
    finally:
        _start_allowed.reset(token)


def scheduling_start_allowed() -> bool:
    return _start_allowed.get()
