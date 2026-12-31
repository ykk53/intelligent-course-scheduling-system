import { effectScope, computed, ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { useAgentConversation } from '../useAgentConversation'
import type { ConversationScope } from '@/types/agentConversation'
import { saveConversation, loadConversation } from '@/utils/agentConversationStorage'

const api = vi.hoisted(() => ({ chat: vi.fn(), providers: vi.fn(), requestStatus: vi.fn(), cancelRequest: vi.fn(), actionState: vi.fn(), confirmAction: vi.fn(), cancelAction: vi.fn() }))
vi.mock('@/api/services', () => ({ agentApi: api }))
vi.mock('element-plus', () => ({ ElMessage: { error: vi.fn(), warning: vi.fn() }, ElMessageBox: {} }))
const scopes: ReturnType<typeof effectScope>[] = []
const scope = { username: 'alice', semester: '2026-2027-1' }
const result = { provider: 'langchain', model: 'test', answer: '已完成的回答', runtimeStatus: 'answer' as const }
function deferred<T>() { let resolve!: (value: T) => void; const promise = new Promise<T>(r => { resolve = r }); return { promise, resolve } }
function setup() {
  const context = ref<ConversationScope | null>(scope)
  const effects = effectScope(); scopes.push(effects)
  const chat = effects.run(() => useAgentConversation(computed(() => context.value)))!
  return { chat, context }
}
function status(state: string, requestId: string, sessionId: string, answer = false) {
  return { code: 0, data: { requestId, sessionId, status: state, cancellable: state === 'running', ...(answer ? { result } : {}) } }
}
beforeEach(() => {
  sessionStorage.clear(); vi.clearAllMocks(); vi.useFakeTimers()
  api.providers.mockResolvedValue({ code: 0, data: { requestControlSupported: true } })
  api.requestStatus.mockImplementation((id, session) => Promise.resolve(status('running', id, session)))
  api.actionState.mockImplementation(id => Promise.resolve({ code: 0, data: { actionId: id, status: 'pending' } }))
  api.cancelAction.mockResolvedValue({ code: 0, data: result })
})
afterEach(() => { scopes.splice(0).forEach(s => s.stop()); vi.useRealTimers() })

describe('request lifecycle', () => {
  it('keeps cached confirmations disabled before capabilities and actual state have resolved', async () => {
    saveConversation({ version: 1, ...scope, sessionId: 'session', draft: '', open: true,
      messages: [{ id: 'preview', role: 'assistant', content: '预览', html: '', createdAt: 1, status: 'complete', runtimeStatus: 'proposal',
        action: { actionId: 'server-action', type: 'lesson_batch' }, actionStatus: 'pending' }] })
    const capabilities = deferred<unknown>(); const state = deferred<unknown>()
    api.providers.mockReturnValueOnce(capabilities.promise)
    api.actionState.mockReturnValueOnce(state.promise)
    const { chat } = setup()
    expect(chat.chatBusy.value).toBe(true)
    expect(api.actionState).not.toHaveBeenCalled()
    capabilities.resolve({ code: 0, data: { requestControlSupported: true } }); await flushPromises()
    expect(chat.chatBusy.value).toBe(true)
    state.resolve({ code: 0, data: { actionId: 'server-action', status: 'pending' } }); await flushPromises()
    expect(chat.chatBusy.value).toBe(false)
    expect(chat.messages.value[0]?.actionStatus).toBe('pending')
  })
  it.each(['proposal', 'answer', 'partial', 'failed'] as const)('does not enable cached v3 %s confirmation when capability verification fails', async runtimeStatus => {
    saveConversation({ version: 1, ...scope, sessionId: 'session', draft: '', open: true,
      messages: [{ id: 'preview', role: 'assistant', content: '预览', html: '', createdAt: 1, status: 'complete', runtimeStatus,
        action: { actionId: 'server-action', type: 'lesson_batch' }, actionStatus: 'pending' }] })
    api.providers.mockRejectedValueOnce(new TypeError('offline'))
    const { chat } = setup(); await flushPromises()
    expect(chat.messages.value[0]?.actionStatus).toBe('interrupted')
    expect(api.confirmAction).not.toHaveBeenCalled()
  })
  it('keeps a tagged v3 action unverified even when its containing message has no runtime status', async () => {
    saveConversation({ version: 1, ...scope, sessionId: 'session', draft: '', open: true,
      messages: [{ id: 'preview', role: 'assistant', content: '预览', html: '', createdAt: 1, status: 'complete',
        action: { actionId: 'server-action', type: 'lesson_batch', runtimeBuild: 'agent-v3-actions-20261031' }, actionStatus: 'pending' }] })
    api.providers.mockResolvedValueOnce({ code: 0, data: { requestControlSupported: false } })
    const { chat } = setup(); await flushPromises()
    expect(chat.messages.value[0]?.actionStatus).toBe('interrupted')
    expect(api.confirmAction).not.toHaveBeenCalled()
  })
  it('removes confirmation controls when the server reports that a rejected preview expired', async () => {
    const action = { actionId: 'server-action', type: 'lesson_batch' }
    api.chat.mockResolvedValue({ code: 0, data: { ...result, pendingAction: action } })
    api.confirmAction.mockResolvedValue({ code: 4002, message: '预览已过期' })
    api.actionState.mockResolvedValue({ code: 0, data: { actionId: action.actionId, status: 'expired' } })
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '生成预览'; await chat.sendChat()
    const card = chat.messages.value.find(message => message.action)!
    await chat.handlePendingAction(card, true)
    expect(card.actionStatus).toBe('superseded')
    expect(card.actionError).toContain('过期')
  })
  it('cancels the previous semester preview without mutating the new scope', async () => {
    const action = { actionId: 'server-action', type: 'draft_lesson_change' }
    api.chat.mockResolvedValue({ code: 0, data: { ...result, pendingAction: action } })
    const { chat, context } = setup(); await flushPromises()
    chat.chatDraft.value = '生成预览'; await chat.sendChat()
    context.value = { ...scope, semester: '2026-2027-2' }; await flushPromises()
    expect(api.cancelAction).toHaveBeenCalledWith(action, expect.any(String), scope.semester)
    expect(chat.messages.value).toEqual([])
  })
  it('restores a confirmed action from server state after refresh without writing again', async () => {
    saveConversation({ version: 1, ...scope, sessionId: 'session', draft: '', open: true,
      messages: [{ id: 'preview', role: 'assistant', content: '预览', html: '', createdAt: 1, status: 'complete',
        action: { actionId: 'server-action', type: 'lesson_batch' }, actionStatus: 'applying' }] })
    api.actionState.mockResolvedValue({ code: 0, data: { actionId: 'server-action', status: 'applied', result: { ...result, runtimeStatus: null, evidence: null } } })
    const { chat } = setup(); await flushPromises()
    expect(chat.messages.value[0]?.actionStatus).toBe('confirmed')
    expect(chat.messages.value[1]?.content).toBe(result.answer)
    expect(api.confirmAction).not.toHaveBeenCalled()
    const stored = loadConversation(scope)
    expect(stored?.messages[1]?.content).toBe(result.answer)
    expect(stored?.messages[1]?.runtimeStatus).toBeUndefined()
    expect(stored?.messages[1]?.evidence).toBeUndefined()
  })
  it('queries actual state after a lost confirmation acknowledgement instead of submitting again', async () => {
    const action = { actionId: 'server-action', type: 'lesson_batch' }
    api.chat.mockResolvedValue({ code: 0, data: { ...result, pendingAction: action } })
    api.confirmAction.mockRejectedValue(new TypeError('lost acknowledgement'))
    api.actionState.mockResolvedValue({ code: 0, data: { actionId: action.actionId, status: 'applied', result } })
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '生成预览'; await chat.sendChat()
    const card = chat.messages.value.find(message => message.action)!
    await chat.handlePendingAction(card, true)
    expect(card.actionStatus).toBe('confirmed')
    expect(api.confirmAction).toHaveBeenCalledTimes(1)
    expect(api.actionState).toHaveBeenCalledWith(action.actionId, expect.any(String), scope.semester)
  })
  it('keeps a preview during analysis and reuses its card when the server preserves it', async () => {
    const action = { actionId: 'server-action', type: 'draft_lesson_change', summary: '预览' }
    api.chat.mockResolvedValueOnce({ code: 0, data: { ...result, runtimeStatus: 'proposal', pendingAction: action } })
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '生成预览'; await chat.sendChat()
    const card = chat.messages.value.find(message => message.action?.actionId === action.actionId)!
    const pending = deferred<unknown>(); api.chat.mockReturnValueOnce(pending.promise)
    chat.chatDraft.value = '解释预览'; const sending = chat.sendChat()
    expect(card.actionStatus).toBe('pending')
    expect(chat.chatBusy.value).toBe(true)
    pending.resolve({ code: 0, data: { ...result, pendingAction: action } }); await sending
    expect(card.actionStatus).toBe('pending')
    expect(chat.messages.value.filter(message => message.action?.actionId === action.actionId)).toHaveLength(1)
    api.chat.mockResolvedValueOnce({ code: 0, data: result })
    chat.chatDraft.value = '取消该预览'; await chat.sendChat()
    expect(card.actionStatus).toBe('superseded')
  })
  it('does not invalidate an existing preview when a new request transport fails', async () => {
    api.chat.mockResolvedValueOnce({ code: 0, data: { ...result, pendingAction: { actionId: 'server-action', type: 'lesson_batch' } } })
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '生成预览'; await chat.sendChat()
    const card = chat.messages.value.find(message => message.action)!
    api.chat.mockRejectedValueOnce(new Error('request failed'))
    chat.chatDraft.value = '解释'; await chat.sendChat()
    expect(card.actionStatus).toBe('pending')
  })
  it('stops only after server confirmation and ignores a late answer', async () => {
    const pending = deferred<unknown>(); api.chat.mockReturnValue(pending.promise)
    api.cancelRequest.mockImplementation((id, session) => Promise.resolve(status('cancelled', id, session)))
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; const sending = chat.sendChat()
    await vi.advanceTimersByTimeAsync(1200)
    expect(chat.canStop.value).toBe(true)
    await chat.stopCurrentRequest()
    expect(chat.messages.value[chat.messages.value.length - 1]?.status).toBe('cancelled')
    expect(chat.isAsking.value).toBe(false)
    const [payload, signal] = api.chat.mock.calls[0]!
    expect(payload.requestId).toMatch(/^[0-9a-f-]{36}$/)
    expect(signal.aborted).toBe(true)
    pending.resolve({ code: 0, data: result }); await sending
    expect(chat.messages.value[chat.messages.value.length - 1]?.content).toBe('本轮已停止。')
  })
  it('shows an already committed result when completion wins the stop race', async () => {
    api.chat.mockReturnValue(new Promise(() => {}))
    api.cancelRequest.mockImplementation((id, session) => Promise.resolve(status('completed', id, session, true)))
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; void chat.sendChat(); await vi.advanceTimersByTimeAsync(1200)
    await chat.stopCurrentRequest()
    expect(chat.messages.value[chat.messages.value.length - 1]?.content).toBe(result.answer)
    expect(chat.messages.value[chat.messages.value.length - 1]?.status).toBe('complete')
  })
  it('does not claim cancellation when the stop request fails', async () => {
    api.chat.mockReturnValue(new Promise(() => {})); api.cancelRequest.mockRejectedValue(new TypeError('network'))
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; void chat.sendChat(); await vi.advanceTimersByTimeAsync(1200)
    await chat.stopCurrentRequest()
    expect(chat.isAsking.value).toBe(true)
    expect(chat.messages.value[chat.messages.value.length - 1]?.status).toBe('pending')
  })
  it('recovers the answer through the receipt after the chat transport fails', async () => {
    api.chat.mockRejectedValue(new TypeError('network'))
    api.requestStatus.mockImplementation((id, session) => Promise.resolve(status('completed', id, session, true)))
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; await chat.sendChat(); await flushPromises()
    expect(chat.messages.value[chat.messages.value.length - 1]?.content).toBe(result.answer)
    expect(api.chat).toHaveBeenCalledTimes(1)
    expect(chat.isAsking.value).toBe(false)
  })
  it('restores a pending request after refresh without submitting the prompt again', async () => {
    const id = crypto.randomUUID()
    saveConversation({ version: 1, ...scope, sessionId: 'session', draft: '', open: true,
      messages: [{ id: 'reply', role: 'assistant', content: '', html: '', createdAt: 1, status: 'pending', requestId: id }] })
    api.requestStatus.mockResolvedValue(status('completed', id, 'session', true))
    const { chat } = setup(); await flushPromises()
    expect(chat.messages.value[0]?.content).toBe(result.answer)
    expect(api.chat).not.toHaveBeenCalled()
    expect(chat.messages.value[0]?.requestId).toBeUndefined()
  })
  it('does not fill another semester with the old response', async () => {
    const pending = deferred<unknown>(); api.chat.mockReturnValue(pending.promise)
    const { chat, context } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; const sending = chat.sendChat()
    context.value = { ...scope, semester: '2026-2027-2' }
    pending.resolve({ code: 0, data: result }); await sending
    expect(chat.messages.value).toEqual([])
    expect(chat.isAsking.value).toBe(false)
  })
  it('keeps legacy chat working when the server does not advertise request control', async () => {
    api.providers.mockResolvedValue({ code: 0, data: {} })
    api.chat.mockResolvedValue({ code: 0, data: result })
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; await chat.sendChat(); await vi.advanceTimersByTimeAsync(2400)
    expect(chat.requestControlSupported.value).toBe(false)
    expect(api.requestStatus).not.toHaveBeenCalled()
    expect(chat.messages.value[chat.messages.value.length - 1]?.content).toBe(result.answer)
  })
  it('reports an unknown receipt as unknown after restart rather than completed', async () => {
    api.chat.mockReturnValue(new Promise(() => {}))
    api.requestStatus.mockResolvedValue({ code: 4004 })
    const { chat } = setup(); await flushPromises()
    chat.chatDraft.value = '查询'; void chat.sendChat(); await vi.advanceTimersByTimeAsync(5000)
    expect(chat.messages.value[chat.messages.value.length - 1]?.status).toBe('interrupted')
    expect(chat.messages.value[chat.messages.value.length - 1]?.content).toContain('无法确认结果')
    expect(chat.isAsking.value).toBe(false)
  })
})
