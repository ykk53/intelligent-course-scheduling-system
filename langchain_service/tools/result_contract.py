"""A string-compatible tool result carrying explicit status for the domain runtime."""

class ToolReply(str):
    def __new__(cls, text, *, status='completed', missing_slots=()):
        value=super().__new__(cls,text)
        value.status=status
        value.missing_slots=list(missing_slots)
        return value
