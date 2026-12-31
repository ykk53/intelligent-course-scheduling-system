"""Request-scoped diagnostics: no prompts, answers, credentials or raw backend payloads."""
from contextlib import contextmanager
from contextvars import ContextVar
from functools import wraps
import hashlib,json,re,time,uuid

_current=ContextVar('agent_request_trace',default=None)

class RequestTrace:
    def __init__(self,trace_id=None):
        self.id=str(uuid.UUID(trace_id)) if trace_id else str(uuid.uuid4())
        self.started=time.perf_counter();self.stages=[]
    def snapshot(self,result):
        task=result.get('state_update',{}).get('task') or {}
        slots=task.get('slots') or {}
        allowed={'semester_code','teacher_name','class_name','course_name','day','period','end_period','part','source_day','source_period','entity_kind','wants_free','draft_slot','compare_draft_slot','alternative_index'}
        params={key:sanitize(value) for key,value in slots.items() if key in allowed}
        return {'schema_version':1,'trace_id':self.id,'duration_ms':round((time.perf_counter()-self.started)*1000),
                'routing':result.get('routing',{}),'parameters':params,'tool_calls':result.get('tool_calls',[]),'stages':list(self.stages)}

def sanitize(value):
    if not isinstance(value,str):return value
    value=re.sub(r'(?i)(?:bearer\s+|sk-)[A-Za-z0-9_.\-]+','[redacted]',value)
    value=re.sub(r'eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+','[redacted]',value)
    value=re.sub(r'(?i)(?:password|api[_-]?key|token)\s*[:=]\s*\S+','[redacted]',value)
    return value[:200]

@contextmanager
def request_trace(trace_id=None):
    trace=RequestTrace(trace_id);token=_current.set(trace)
    try:yield trace
    finally:_current.reset(token)

@contextmanager
def span(stage,**attributes):
    trace=_current.get();started=time.perf_counter();record={'stage':stage,**{key:sanitize(value) for key,value in attributes.items()}}
    try:
        yield record;record['status']='ok'
    except Exception as error:
        record['status']='failed';record['error_type']=type(error).__name__
        if isinstance(getattr(error,'code',None),int):record['error_code']=error.code
        raise
    finally:
        record['duration_ms']=round((time.perf_counter()-started)*1000)
        if trace is not None:trace.stages.append(record)

def backend_fact(record,data):
    encoded=json.dumps(data,ensure_ascii=False,sort_keys=True,separators=(',',':'),default=str).encode()
    record['fact_hash']=hashlib.sha256(encoded).hexdigest()
    if isinstance(data,dict):
        for key in ('placements','records','candidates'):
            if isinstance(data.get(key),list):record['fact_count']=len(data[key]);break
    elif isinstance(data,list):record['fact_count']=len(data)

def traced_turn(method):
    @wraps(method)
    def wrapped(*args,**kwargs):
        def run(trace):
            with span('agent_turn'):
                result=method(*args,**kwargs)
            result['trace']=trace.snapshot(result)
            return result
        existing=_current.get()
        if existing is not None:return run(existing)
        with request_trace() as trace:return run(trace)
    return wrapped
