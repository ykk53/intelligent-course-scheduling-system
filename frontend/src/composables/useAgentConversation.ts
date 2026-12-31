import { computed, nextTick, onScopeDispose, ref, watch } from 'vue'
import type { ComputedRef } from 'vue'
import type { SaveSchedulePayload } from '@/api/services/schedule.service'
import { ElMessage, ElMessageBox } from 'element-plus'
import { agentApi } from '@/api/services'
import type { AgentChatResult, AgentRequestStatus } from '@/api/services/agent.service'
import type { ConversationMessage, ConversationScope } from '@/types/agentConversation'
import { clearConversation, loadConversation, saveConversation } from '@/utils/agentConversationStorage'
import { createRequestId as newMessageId } from '@/utils/requestId'

import type { AssistantFocus } from './assistantFocus'
import type { AgentChoiceInput } from '@/api/services/agent.service'

export function useAgentConversation(context: ComputedRef<ConversationScope | null | undefined>, options?: { workbench: () => SaveSchedulePayload | undefined; focus?: (prompt: string) => AssistantFocus | undefined }) {
  const messages = ref<ConversationMessage[]>([])
  const chatDraft = ref('')
  const chatSessionId = ref('')
  const isChatOpen = ref(false)
  const isAsking = ref(false)
  const isApplyingAction = ref(false)
  const isResetting = ref(false)
  const isRecoveringActions = ref(false)
  const storageWarning = ref('')
  const chatBodyRef = ref<HTMLElement | null>(null)
  const atBottom = ref(true)
  const hasUnread = ref(false)
  const activeScope = ref<ConversationScope | null>(null)
  const requestControlSupported = ref(false)
  const chatChoicesSupported = ref(false)
  const canStop = ref(false)
  const isStopping = ref(false)
  type ActiveRun = { id: string; session: string; generation: number; reply: ConversationMessage; controller: AbortController; timer?: ReturnType<typeof setTimeout>; started: number; misses: number; controlled: boolean; polling?: boolean }
  let activeRun: ActiveRun | undefined
  let generation = 0
  let hydrating = false
  let recoveryFailed = false
  const chatBusy = computed(() => isAsking.value || isApplyingAction.value || isResetting.value || isRecoveringActions.value || !activeScope.value || !context.value)

  function persist() {
    if (!activeScope.value || hydrating) return
    // Keep a damaged cache and its notice until the user starts a new exchange or draft.
    if (recoveryFailed && !messages.value.length && !chatDraft.value && !chatSessionId.value) return
    try {
      saveConversation({ version: 1, ...activeScope.value, sessionId: chatSessionId.value,
        draft: chatDraft.value, open: isChatOpen.value, messages: messages.value })
      storageWarning.value = ''
      recoveryFailed = false
    } catch {
      storageWarning.value = '聊天记录暂时无法保存，刷新可能丢失，请检查浏览器存储空间。'
    }
  }

  async function scrollToLatest() {
    await nextTick()
    if (chatBodyRef.value) chatBodyRef.value.scrollTop = chatBodyRef.value.scrollHeight
    atBottom.value = true
    hasUnread.value = false
  }

  function handleChatScroll() {
    const body = chatBodyRef.value
    if (!body) return
    atBottom.value = body.scrollHeight - body.scrollTop - body.clientHeight < 64
    if (atBottom.value) hasUnread.value = false
  }

  function showNewMessage(follow: boolean) {
    if (follow) void scrollToLatest()
    else hasUnread.value = true
  }

  watch(context, scope => {
    if (scope === undefined) return
    if (scope && activeScope.value?.username === scope.username && activeScope.value.semester === scope.semester) return
    if (requestControlSupported.value && scope && activeScope.value?.username === scope.username
      && activeScope.value.semester !== scope.semester && chatSessionId.value) {
      void retireScope(chatSessionId.value, activeScope.value.semester, activeRun,
        messages.value.filter(message => message.actionStatus === 'pending' || message.actionStatus === 'interrupted').flatMap(message => message.action ? [message.action] : []))
    }
    disposeRun()
    requestControlSupported.value = false
    chatChoicesSupported.value = false
    generation += 1
    hydrating = true
    activeScope.value = scope
    messages.value = []
    chatDraft.value = ''
    chatSessionId.value = ''
    isAsking.value = false
    isApplyingAction.value = false
    isResetting.value = false
    isRecoveringActions.value = false
    storageWarning.value = ''
    recoveryFailed = false
    hasUnread.value = false
    atBottom.value = true
    try {
      if (scope) {
        const saved = loadConversation(scope)
        if (saved) {
          messages.value = saved.messages
          chatDraft.value = saved.draft
          chatSessionId.value = saved.sessionId
          isChatOpen.value = saved.open
        }
      } else {
        isChatOpen.value = false
        clearConversation()
      }
    } catch {
      recoveryFailed = true
      storageWarning.value = '无法恢复聊天记录，请检查浏览器缓存。'
    } finally {
      hydrating = false
    }
    if (scope && !storageWarning.value) persist()
    if (scope) void refreshCapabilities(generation)
    void scrollToLatest()
  }, { immediate: true, flush: 'sync' })

  watch([messages, chatDraft, chatSessionId, isChatOpen], persist, { deep: true, flush: 'sync' })
  watch(isChatOpen, open => { if (open && atBottom.value) void scrollToLatest() })

  function addMessage(role: ConversationMessage['role'], content: string, status: ConversationMessage['status'] = 'complete') {
    const message: ConversationMessage = { id: newMessageId(), role, content, html: '', createdAt: Date.now(), status }
    messages.value.push(message)
    return messages.value[messages.value.length - 1]!
  }

  function fillReply(message: ConversationMessage, result: AgentChatResult | undefined, fallback = '模型未返回有效内容') {
    window.dispatchEvent(new Event('optimization-updated'))
    message.content = result?.answer?.trim() || fallback
    message.html = result?.answerHtml || ''
    message.details = result?.answerDetails || undefined
    message.detailsHtml = result?.answerDetailsHtml || undefined
    message.provider = typeof result?.provider === 'string' ? result.provider : undefined
    message.model = typeof result?.model === 'string' ? result.model : undefined
    message.runtimeStatus = typeof result?.runtimeStatus === 'string' ? result.runtimeStatus : undefined
    message.choice = result?.choice ?? undefined
    message.evidence = Array.isArray(result?.evidence) ? result.evidence : undefined
    message.status = result?.runtimeStatus === 'failed' ? 'error' : 'complete'
  }

  function supersedeActions() {
    for (const message of messages.value) {
      if (message.actionStatus === 'pending') message.actionStatus = 'superseded'
    }
  }

  async function retireScope(session: string, semester: string, run: ActiveRun | undefined, actions: NonNullable<ConversationMessage['action']>[]) {
    const owned = new Map(actions.filter(action => action.actionId).map(action => [action.actionId!, action]))
    if (run?.controlled) {
      try {
        const receipt = await agentApi.cancelRequest(run.id, run.session)
        const action = receipt?.code === 0 ? receipt.data?.result?.pendingAction : undefined
        if (action?.actionId) owned.set(action.actionId, action)
      } catch { /* Ownership, expiry and snapshot checks still protect every old confirmation. */ }
    }
    for (const action of [...owned.values()].slice(-8)) {
      try { await agentApi.cancelAction(action, session, semester) }
      catch { /* A network failure must not update the new scope or claim a successful cancellation. */ }
    }
  }

  function disposeRun() {
    if (activeRun?.timer) clearTimeout(activeRun.timer)
    activeRun?.controller.abort()
    activeRun = undefined
    canStop.value = false
    isStopping.value = false
  }

  function live(run: ActiveRun) { return activeRun === run && generation === run.generation }

  function finish(run: ActiveRun, result?: AgentChatResult, status?: AgentRequestStatus['status']) {
    if (!live(run)) return
    if (result) {
      fillReply(run.reply, result)
      if (result.sessionId) chatSessionId.value = result.sessionId
      if (run.controlled) {
        const currentId = result.pendingAction?.actionId
        let restored = false
        for (const message of messages.value) {
          if (message.actionStatus !== 'pending') continue
          if (currentId && message.action?.actionId === currentId) {
            message.action = result.pendingAction
            restored = true
          } else message.actionStatus = 'superseded'
        }
        if (result.pendingAction && !restored) { run.reply.action = result.pendingAction; run.reply.actionStatus = 'pending' }
      } else if (result.pendingAction) { run.reply.action = result.pendingAction; run.reply.actionStatus = 'pending' }
    } else {
      run.reply.html = ''
      run.reply.status = status === 'cancelled' ? 'cancelled' : 'interrupted'
      run.reply.content = status === 'cancelled' ? '本轮已停止。' : status === 'expired'
        ? '本轮已失效，旧结果不会写入会话，请重新提问。' : '本轮未完成，请重新提问。'
    }
    delete run.reply.requestId
    disposeRun()
    isAsking.value = false
    showNewMessage(atBottom.value)
  }

  function applyStatus(run: ActiveRun, status: AgentRequestStatus) {
    if (!live(run) || status.requestId !== run.id || status.sessionId !== run.session) return
    canStop.value = status.cancellable
    if (status.status !== 'running') finish(run, status.result, status.status)
  }

  function schedulePoll(run: ActiveRun, delay = 1200) {
    if (!live(run)) return
    if (run.timer) clearTimeout(run.timer)
    run.timer = setTimeout(() => { void poll(run) }, delay)
  }

  async function poll(run: ActiveRun) {
    if (!live(run) || run.polling) return
    if (run.timer) clearTimeout(run.timer)
    run.polling = true
    try {
      const response = await agentApi.requestStatus(run.id, run.session)
      if (!live(run)) return
      if (response.code === 0 && response.data) {
        run.misses = 0
        applyStatus(run, response.data)
      } else if (response.code === 4004 && ++run.misses >= 4) {
        finish(run)
        run.reply.content = '未找到本轮请求，可能服务已重启或记录已过期；无法确认结果，请重新提问。'
      }
    } catch { /* Keep a transient status transport failure separate from server completion. */ }
    run.polling = false
    if (live(run) && Date.now() - run.started > 125000) {
      finish(run)
      run.reply.content = '暂时无法确认请求状态，请检查连接后重新提问。'
    }
    schedulePoll(run)
  }

  async function refreshCapabilities(requestGeneration: number) {
    const cards = messages.value.filter(message => message.action?.actionId && ['pending', 'interrupted'].includes(message.actionStatus || '')).slice(-8)
    isRecoveringActions.value = cards.length > 0
    const markUnverified = () => {
      if (generation !== requestGeneration) return
      for (const card of cards) if ((card.runtimeStatus !== undefined || typeof card.action?.runtimeBuild === 'string') && card.actionStatus === 'pending') {
        card.actionStatus = 'interrupted'
        card.actionError = '暂时无法核实预览状态，请恢复连接后刷新。'
      }
    }
    try {
      const response = await agentApi.providers()
      if (generation !== requestGeneration) return
      chatChoicesSupported.value = response.code === 0 && response.data?.chatChoicesSupported === true
      requestControlSupported.value = response.code === 0 && response.data?.requestControlSupported === true
      if (requestControlSupported.value && typeof agentApi.actionState === 'function') {
        await Promise.all(cards.map(card => recoverAction(card, requestGeneration)))
        if (generation !== requestGeneration) return
      } else markUnverified()
      const pending = [...messages.value].reverse().find(message => message.role === 'assistant' && message.status === 'interrupted' && message.requestId)
      if (!requestControlSupported.value || !pending?.requestId || !chatSessionId.value || activeRun) return
      const run: ActiveRun = { id: pending.requestId, session: chatSessionId.value, generation, reply: pending,
        controller: new AbortController(), started: Date.now(), misses: 0, controlled: true }
      activeRun = run
      pending.status = 'pending'
      isAsking.value = true
      void poll(run)
    } catch { markUnverified() }
    finally { if (generation === requestGeneration) isRecoveringActions.value = false }
  }

  async function recoverAction(message: ConversationMessage, requestGeneration: number) {
    const id = message.action?.actionId
    const session = chatSessionId.value
    const semester = activeScope.value?.semester
    if (!id || !session || !semester || typeof agentApi.actionState !== 'function') return
    try {
      const response = await agentApi.actionState(id, session, semester)
      if (generation !== requestGeneration || !['pending', 'interrupted'].includes(message.actionStatus || '')) return
      if (response.code !== 0 || !response.data || response.data.actionId !== id) throw new Error('状态查询失败')
      message.actionError = ''
      if (response.data.status === 'applied') {
        message.actionStatus = 'confirmed'
        if (response.data.result) fillReply(addMessage('assistant', ''), response.data.result)
        dispatchScheduleUpdate(semester, response.data.result)
      } else if (response.data.status === 'cancelled') message.actionStatus = 'cancelled'
      else if (response.data.status === 'expired') {
        message.actionStatus = 'superseded'
        message.actionError = '预览已过期或课表已变化，请重新生成预览。'
      } else if (response.data.status === 'pending') message.actionStatus = 'pending'
    } catch {
      if (generation !== requestGeneration) return
      message.actionStatus = 'interrupted'
      message.actionError = '暂时无法核实操作状态，请检查连接后刷新查询。'
    }
  }

  async function stopCurrentRequest() {
    const run = activeRun
    if (!run || !canStop.value || isStopping.value || !run.controlled) return
    isStopping.value = true
    try {
      const response = await agentApi.cancelRequest(run.id, run.session)
      if (!live(run)) return
      if (response.code !== 0 || !response.data) throw new Error(response.message || '停止失败，请查询本轮状态。')
      applyStatus(run, response.data)
    } catch (error) {
      if (live(run)) ElMessage.error(error instanceof Error ? error.message : '暂时无法确认停止结果。')
    } finally { if (live(run)) isStopping.value = false }
  }

  onScopeDispose(disposeRun)

  function dispatchScheduleUpdate(semester: string, result?: AgentChatResult | null) {
    const verification = result?.verification
    const receipt = verification && 'optimizationReceipt' in verification ? verification.optimizationReceipt : undefined
    window.dispatchEvent(new CustomEvent('agent-schedule-updated', { detail: { semester,
      ...(receipt ? { optimization: { preparationId: receipt.preparationId, resultTaskId: receipt.resultTaskId, inputFingerprint: receipt.inputFingerprint, submittedWorkbench: '' } } : {}) } }))
  }

  function ensureChatSession() {
    if (!chatSessionId.value) chatSessionId.value = `icss-${newMessageId()}`
  }

  function sendChat() { return submitChat(chatDraft.value.trim()) }
  function sendChoice(prompt: string, choice: AgentChoiceInput) { return submitChat(prompt, choice) }

  async function submitChat(prompt: string, choice?: AgentChoiceInput) {
    if (chatBusy.value || !activeScope.value) return
    if (!prompt) { ElMessage.warning('请输入问题后再发送'); return }
    const semester = activeScope.value.semester
    isAsking.value = true
    ensureChatSession()
    if (!requestControlSupported.value) supersedeActions()
    addMessage('user', prompt)
    const reply = addMessage('assistant', '', 'pending')
    const run: ActiveRun = { id: newMessageId(), session: chatSessionId.value, generation, reply,
      controller: new AbortController(), started: Date.now(), misses: 0, controlled: requestControlSupported.value }
    activeRun = run
    if (run.controlled) reply.requestId = run.id
    if (!choice) chatDraft.value = ''
    void scrollToLatest()
    if (run.controlled) schedulePoll(run, 200)
    try {
      const focus = !choice && chatChoicesSupported.value ? options?.focus?.(prompt) : undefined
      const response = await agentApi.chat({ prompt, requestId: run.id, sessionId: run.session,
        inputs: { text: prompt, semesterCode: semester, ...(choice && { choice }), ...(focus && { page_focus: focus }), ...(options?.workbench() ? { workbench_snapshot: options.workbench() } : {}) } }, run.controller.signal)
      if (!live(run)) return
      if (response.code !== 0) {
        // Duplicates and cancellation are resolved from the server receipt, without resubmitting.
        if (run.controlled && [4091, 4092, 4093].includes(response.code)) { void poll(run); return }
        throw new Error(response.message || '请求失败')
      }
      finish(run, response.data)
    } catch (error) {
      if (!live(run)) return
      const interrupted = error instanceof TypeError || (error instanceof DOMException && error.name === 'AbortError')
      if (interrupted && run.controlled) { void poll(run); return }
      reply.status = interrupted ? 'interrupted' : 'error'
      reply.content = interrupted ? '请求已中断或网络连接失败，请重新提问。'
        : error instanceof Error ? error.message : '请求失败，请稍后重试'
      delete reply.requestId
      disposeRun()
      isAsking.value = false
      showNewMessage(atBottom.value)
    }
  }

  function interrupt() {
    const run=activeRun
    if(!run||!activeScope.value)return false
    if(run.controlled)void retireScope(run.session,activeScope.value.semester,run,[])
    disposeRun()
    run.reply.status='interrupted'
    run.reply.content='我先停在这里。'
    delete run.reply.requestId
    isAsking.value=false
    isolate()
    return true
  }

  async function resetChatSession(confirmed=false) {
    if (chatBusy.value) return
    const requestGeneration = generation
    isResetting.value = true
    try {
      try {
        if(!confirmed)await ElMessageBox.confirm('新建会话将删除当前会话的全部历史记录，是否继续？', '新建会话', {
          type: 'warning', confirmButtonText: '确认新建', cancelButtonText: '取消',
        })
      } catch { return }
      if (generation !== requestGeneration) return
      const response = await agentApi.resetConversation({ sessionId: chatSessionId.value || undefined })
      if (generation !== requestGeneration) return
      if (response.code !== 0 || !response.data?.sessionId) throw new Error(response.message && response.code !== 0 ? response.message : '新建会话失败，请重试')
      chatSessionId.value = response.data.sessionId
      messages.value = []
      chatDraft.value = ''
      void scrollToLatest()
      ElMessage.success('已开启新会话')
    } catch (error) {
      if (generation === requestGeneration) ElMessage.error(error instanceof Error ? error.message : '新建会话失败，请重试')
    } finally {
      if (generation === requestGeneration) isResetting.value = false
    }
  }

  async function handlePendingAction(message: ConversationMessage, confirm: boolean) {
    if (chatBusy.value || !message.action || message.actionStatus !== 'pending' || !activeScope.value) return
    const requestGeneration = generation
    const semester = activeScope.value.semester
    isApplyingAction.value = true
    message.actionStatus = 'applying'
    message.actionError = ''
    let rejected = false
    let rejectionCode = 0
    try {
      const response = await (confirm ? agentApi.confirmAction(message.action, chatSessionId.value, semester) : agentApi.cancelAction(message.action, chatSessionId.value, semester))
      if (generation !== requestGeneration) return
      if (response.code !== 0) {
        rejected = true
        rejectionCode = response.code
        throw new Error(response.message || '操作失败')
      }
      const follow = atBottom.value
      message.actionStatus = confirm ? 'confirmed' : 'cancelled'
      fillReply(addMessage('assistant', ''), response.data, confirm ? '已执行' : '已取消此次调课')
      showNewMessage(follow)
      if (confirm) dispatchScheduleUpdate(semester, response.data)
    } catch (error) {
      if (generation !== requestGeneration) return
      message.actionStatus = confirm && !rejected ? 'interrupted' : 'pending'
      message.actionError = confirm && !rejected
        ? '操作结果尚未确认，请先检查课表，避免重复执行。'
        : error instanceof Error ? error.message : '操作失败，请稍后重试'
      if (confirm && requestControlSupported.value && (!rejected || [4002, 4004].includes(rejectionCode))) await recoverAction(message, requestGeneration)
    } finally {
      if (generation === requestGeneration) isApplyingAction.value = false
    }
  }

  function handleChatDraftKeydown(event: KeyboardEvent) {
    if (event.isComposing || event.key !== 'Enter' || event.shiftKey) return
    event.preventDefault()
    void sendChat()
  }

  function isolate() {
    supersedeActions()
    chatSessionId.value = 'icss-' + newMessageId()
  }

  return { addMessage, isolate, interrupt, chatSessionId, ensureChatSession, messages, chatDraft, isChatOpen, isAsking, isApplyingAction, isResetting, chatBusy,
    storageWarning, chatBodyRef, atBottom, hasUnread, scrollToLatest, handleChatScroll,
    sendChat, sendChoice, resetChatSession, handlePendingAction, handleChatDraftKeydown, stopCurrentRequest, requestControlSupported, chatChoicesSupported, canStop, isStopping }
}
