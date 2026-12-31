"""Small bridge for calling the async backend client from sync LangChain tools."""

import asyncio
import threading
from typing import Awaitable, TypeVar

T = TypeVar("T")

_loop: asyncio.AbstractEventLoop | None = None
_loop_lock = threading.Lock()


def _get_background_loop() -> asyncio.AbstractEventLoop:
    global _loop
    with _loop_lock:
        if _loop is not None and _loop.is_running() and not _loop.is_closed():
            return _loop
        loop = asyncio.new_event_loop()

        def run_loop() -> None:
            asyncio.set_event_loop(loop)
            loop.run_forever()

        thread = threading.Thread(target=run_loop, daemon=True)
        thread.start()
        _loop = loop
        return loop


def run_async(coro: Awaitable[T]) -> T:
    """从同步工具代码中运行一个可等待对象（awaitable）。
        LangChain 的标准 AgentExecutor 会同步调用这些工具。
        FastAPI 也可能在工作线程中调用它们，因此这个辅助函数能够同时处理“没有事件循环”的简单情况，以及相对少见的“已经在事件循环中”的情况，而不会将协程对象泄露给调用方。
    """
    future = asyncio.run_coroutine_threadsafe(coro, _get_background_loop())
    return future.result()
