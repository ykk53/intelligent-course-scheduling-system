"""Keep useful native clauses when an LLM connective fails the explicit-claim gate.

This is deterministic filtering, not a claim to prove arbitrary prose semantics.
No new facts, references, choices or action authority are created here.
"""
import re

FACT = re.compile(r"\{\{(fact:[a-f0-9-]{36})}}")
UNBOUND = re.compile(r"[0-9０-９]|周[一二三四五六日天]|星期[一二三四五六日天]|第[一二三四五六七八九十百]+[节课天号]|已(?:经)?(?:移到|移动|调整|调好|执行|排好|完成|生效|成功)|(?:调|排|改)好了|操作成功|完成调课|已(?:经)?确认.{0,6}(?:执行|调课|调整|预览)|(?:调整|预览|调课).{0,4}已(?:经)?确认|调课.{0,6}生效|时间.{0,4}兼容|(?:可(?:以)?|能).{0,3}放心.{0,3}(?:选|调)|保证|一定|肯定|全部|唯一|只有|(?:没有|无|不会).{0,6}(?:冲突|课程|可用|课时)|(?:都|均).{0,4}(?:可用|无课|空闲)")


def prose_allowed(text, chosen, names):
    supported='\n'.join(fact.get('text','') for fact in chosen)
    for name in sorted(names,key=len,reverse=True):
        if name in text:
            if name not in supported:return False
            text=text.replace(name,'')
    return not (UNBOUND.search(text) or '{{' in text or '}}' in text or 'fact:' in text)


def sanitize_reply(reply, catalog, names):
    text=reply.get('text','');parts=re.split(r'(\{\{fact:[a-f0-9-]{36}}})',text)
    refs=list(dict.fromkeys(ref for ref in FACT.findall(text) if ref in catalog))
    if not refs or len(refs)>8:return None,True
    chosen=[catalog[ref] for ref in refs];kept=[];changed=False
    for part in parts:
        match=FACT.fullmatch(part)
        if match:
            if match[1] in catalog:kept.append(part)
            else:changed=True
        elif prose_allowed(part,chosen,names) and not re.search(r'(?:没有|并非|并不|不是|相反)\s*$',part):kept.append(part)
        else:kept.append('\n');changed=True
    clean=''.join(kept).strip(' \n，、；。')
    if not prose_allowed(FACT.sub('',clean),chosen,names):return None,True
    kinds={fact.get('kind') for fact in chosen};step=reply.get('next_step','none')
    if 'identity_question' in kinds:step='confirm_identity'
    elif 'available_slot' in kinds:step='choose_slot'
    elif step=='choose_slot':step='none'
    elif step in {'search_slots','provide_target'} and 'course_block' not in kinds:step='none'
    elif step=='review_preview' and not kinds.intersection({'candidate','preview'}):step='none'
    if step!=reply.get('next_step','none'):changed=True
    return {'text':clean,'fact_refs':refs,'next_step':step},changed


def native_fallback(catalog, context=None, *, latest_read_failed=False):
    values=list(catalog.values());selected=[];context=context or {};step='none';status='partial'
    guards=[fact for fact in values if fact.get('kind')=='identity_question']
    if guards:selected=guards[:1];step='confirm_identity';status='clarify'
    elif latest_read_failed:
        # An earlier successful search is not a result for later failed conditions.
        # Keep the failure visible instead of re-offering old options as success.
        limits=[fact for fact in values if fact.get('kind')=='limitation']
        selected=limits[-1:]
        if not selected:return None
    else:
        summaries=[fact for fact in values if fact.get('kind')=='availability']
        if summaries:
            summary=summaries[-1];proof=summary.get('evidence_refs',[])
            options=[fact for fact in values if fact.get('kind')=='available_slot' and fact.get('evidence_refs')==proof][:3]
            impact=[fact for fact in values if fact.get('kind')=='availability_impact' and fact.get('evidence_refs')==proof][:1]
            selected=[summary,*options,*impact]
            if options:step='choose_slot';status='answer'
        else:
            totals=[fact for fact in values if fact.get('kind')=='scope_total']
            daily=[fact for fact in values if fact.get('kind')=='daily_totals']
            if daily:
                latest=daily[-1]
                selected=[fact for fact in totals if fact.get('evidence_refs')==latest.get('evidence_refs')][-1:]+[latest]
                status='answer'
                current=str(context.get('current_input',''))
                if re.search(r'优化|均衡|平均',current):
                    unavailable=[fact for fact in values if fact.get('kind')=='optimization_unavailable']
                    if unavailable:selected+=unavailable[-1:];status='partial'
            else:
                selected=[fact for fact in values if fact.get('kind') in {'scope_total','course_block','limitation'}][-3:]
    if not selected:return None
    text='\n\n'.join('{{'+fact['fact_ref']+'}}' for fact in selected)
    if step=='choose_slot':text+='\n\n你想选哪个时段？选定后我再生成预览，由你确认后执行。'
    refs=[fact['fact_ref'] for fact in selected]
    return {'status':status,'reply':{'text':text,'fact_refs':refs,'next_step':step},'evidence_refs':sorted({ref for fact in selected for ref in fact.get('evidence_refs',[])})}
