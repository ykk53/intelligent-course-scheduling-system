import { beforeEach, describe, expect, it, vi } from 'vitest'
import type { ConversationSnapshot } from '@/types/agentConversation'
import { clearConversation, CONVERSATION_STORAGE_KEY, loadConversation, saveConversation } from '../agentConversationStorage'

const scope = { username: 'alice', semester: '2025-2026-2' }
function snapshot(): ConversationSnapshot {
  return { version: 1, ...scope, sessionId: 'icss-example', draft: '草稿', open: true,
    messages: [
      { id: 'user-1', role: 'user', content: '问题', html: '', createdAt: 1, status: 'complete' },
      { id: 'bot-1', role: 'assistant', content: '回答', html: '<p>回答</p>', createdAt: 2, status: 'complete' },
    ] }
}
beforeEach(() => { vi.restoreAllMocks(); sessionStorage.clear() })

describe('current conversation storage', () => {
  it('restores collapsed native details separately from the short answer', () => {
    const saved = snapshot(); saved.messages[1]!.details = '真实范围统计'; saved.messages[1]!.detailsHtml = '<p>真实范围统计</p>'
    saveConversation(saved); expect(loadConversation(scope)?.messages[1]).toEqual(saved.messages[1])
  })
  it('round trips message content, order, draft and session ID', () => {
    const saved = snapshot(); saveConversation(saved)
    expect(loadConversation(scope)).toEqual(saved)
  })
  it('does not return another account or semester conversation', () => {
    saveConversation(snapshot())
    expect(loadConversation({ ...scope, username: 'bob' })).toBeNull()
    expect(loadConversation({ ...scope, semester: '2025-2026-1' })).toBeNull()
  })
  it('preserves v3 failed status and source scope across refresh', () => {
    const saved = snapshot()
    saved.messages[1]!.runtimeStatus = 'failed'
    saved.messages[1]!.status = 'error'
    saved.messages[1]!.evidence = [{ evidence_ref: 'ev:source', kind: 'read_timetable',
      scope: { semester_code: scope.semester, class_name: '地信221', source: 'saved' }, truncated: true }]
    saveConversation(saved)
    expect(loadConversation(scope)?.messages[1]).toEqual(saved.messages[1])
  })
  it('restores optimization metadata evidence without treating it as execution authority', () => {
    const saved = snapshot()
    saved.messages[1]!.evidence = [{ evidence_ref: 'ev:optimization', kind: 'prepare_schedule_optimization', scope: { semester_code: scope.semester } }]
    saveConversation(saved)
    expect(loadConversation(scope)?.messages[1]?.evidence).toEqual(saved.messages[1]!.evidence)
  })
  it('rejects malformed v3 evidence instead of rendering damaged source entries', () => {
    const saved = snapshot()
    sessionStorage.setItem(CONVERSATION_STORAGE_KEY, JSON.stringify({ ...saved,
      messages: [{ ...saved.messages[1], evidence: [null] }] }))
    expect(() => loadConversation(scope)).toThrow('聊天记录缓存格式无效')
  })
  it('restores a comparison together with both supporting timetable sources', () => {
    const saved = snapshot()
    saved.messages[1]!.evidence = [
      { evidence_ref: 'ev:left', kind: 'analyze_timetable', source_ref: 'source:left', scope: { semester_code: scope.semester, source: 'saved' } },
      { evidence_ref: 'ev:right', kind: 'analyze_timetable', source_ref: 'source:right', scope: { semester_code: scope.semester, source: 'draft', draft_slot: 2 } },
      { evidence_ref: 'ev:comparison', kind: 'compare_timetables', source_refs: ['source:left', 'source:right'],
        scope: { left: { semester_code: scope.semester, source: 'saved' }, right: { semester_code: scope.semester, source: 'draft', draft_slot: 2 } } },
    ]
    saveConversation(saved)
    expect(loadConversation(scope)?.messages[1]!.evidence).toEqual(saved.messages[1]!.evidence)
  })
  it('restores a waiting reply as interrupted while keeping its question', () => {
    const saved = snapshot(); saved.messages[1]!.status = 'pending'; saveConversation(saved)
    const restored = loadConversation(scope)
    expect(restored?.messages[0]).toEqual(saved.messages[0])
    expect(restored?.messages[1]).toMatchObject({ status: 'interrupted', html: '', content: '请求已中断或网络连接失败，请重新提问。' })
  })
  it('retains a pending action but marks in-flight execution as uncertain', () => {
    const saved = snapshot(); saved.messages[1]!.action = { type: 'MOVE', payload: { lessonId: 4 } }
    saved.messages[1]!.actionStatus = 'pending'; saveConversation(saved)
    expect(loadConversation(scope)?.messages[1]?.actionStatus).toBe('pending')
    saved.messages[1]!.actionStatus = 'applying'; saveConversation(saved)
    expect(loadConversation(scope)?.messages[1]).toMatchObject({ actionStatus: 'interrupted', actionError: expect.stringContaining('避免重复执行') })
  })
  it('rejects malformed JSON and unsupported versions instead of silently claiming recovery', () => {
    sessionStorage.setItem(CONVERSATION_STORAGE_KEY, '{')
    expect(() => loadConversation(scope)).toThrow()
    sessionStorage.setItem(CONVERSATION_STORAGE_KEY, JSON.stringify({ ...snapshot(), version: 2 }))
    expect(() => loadConversation(scope)).toThrow('聊天记录缓存格式无效')
  })
  it('rejects malformed action payloads and duplicate message IDs', () => {
    const saved = snapshot(); saved.messages[1]!.id = 'user-1'; saveConversation(saved)
    expect(() => loadConversation(scope)).toThrow()
    sessionStorage.setItem(CONVERSATION_STORAGE_KEY, JSON.stringify({ ...snapshot(), messages: [{ ...snapshot().messages[1], action: { type: 'MOVE', payload: [] } }] }))
    expect(() => loadConversation(scope)).toThrow()
  })
  it('does not truncate long history', () => {
    const saved = snapshot(); saved.messages = Array.from({ length: 600 }, (_, i) => ({ ...saved.messages[0]!, id: String(i), content: `第${i}条` }))
    saveConversation(saved)
    expect(loadConversation(scope)?.messages).toHaveLength(600)
    expect(loadConversation(scope)?.messages[0]?.content).toBe('第0条')
  })
  it('surfaces storage failures to the caller', () => {
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new DOMException('Full', 'QuotaExceededError') })
    expect(() => saveConversation(snapshot())).toThrow()
  })
  it('clears only assistant history', () => {
    sessionStorage.setItem('unrelated', 'keep'); saveConversation(snapshot()); clearConversation()
    expect(loadConversation(scope)).toBeNull()
    expect(sessionStorage.getItem('unrelated')).toBe('keep')
  })
})
