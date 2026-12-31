import type { ConversationMessage, ConversationScope, ConversationSnapshot } from '@/types/agentConversation'

export const CONVERSATION_STORAGE_KEY = 'icss-agent-conversation'

function record(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value)
}

function validChoice(value: unknown): boolean {
  if (!record(value) || typeof value.batch !== 'string' || !value.batch) return false
  if (value.kind === 'pool') return typeof value.limit === 'number' && value.limit > 0 && value.limit <= 20 &&
    Array.isArray(value.tasks) && value.tasks.every(task => record(task) && Number.isSafeInteger(task.id) &&
      ['name', 'kind', 'teacher', 'teachingClass'].every(key => typeof task[key] === 'string') &&
      (task.partnerId === undefined || Number.isSafeInteger(task.partnerId)))
  return value.kind === 'slots' && typeof value.summary === 'string' && Array.isArray(value.options) &&
    value.options.length <= 5 && value.options.every(option => record(option) && Number.isInteger(option.index) &&
      Array.isArray(option.moves) && option.moves.length > 0 && option.moves.length <= 2 &&
      option.moves.every(move => record(move) && typeof move.kind === 'string' && typeof move.originDay === 'string' &&
        [move.targetDay, move.start, move.span].every(Number.isInteger)))
}

function validMessage(value: unknown): value is ConversationMessage {
  if (!record(value) || typeof value.id !== 'string' || !value.id
    || !['user', 'assistant'].includes(String(value.role))
    || typeof value.content !== 'string' || typeof value.html !== 'string'
    || typeof value.createdAt !== 'number' || !Number.isFinite(value.createdAt)
    || !['pending', 'complete', 'error', 'interrupted', 'cancelled'].includes(String(value.status))) return false
  if (value.requestId !== undefined && (typeof value.requestId !== 'string' || !/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(value.requestId))) return false
  if (value.provider !== undefined && typeof value.provider !== 'string') return false
  if (value.details !== undefined && typeof value.details !== 'string') return false
  if (value.detailsHtml !== undefined && typeof value.detailsHtml !== 'string') return false
  if (value.model !== undefined && typeof value.model !== 'string') return false
  if (value.runtimeStatus !== undefined && !['answer', 'clarify', 'partial', 'failed', 'proposal'].includes(String(value.runtimeStatus))) return false
  if (value.evidence !== undefined && (!Array.isArray(value.evidence) || value.evidence.length > 24
    || !value.evidence.every(item => record(item) && typeof item.evidence_ref === 'string'
      && ['runtime_context', 'entity_resolution', 'read_timetable', 'analyze_timetable', 'compare_timetables', 'list_timetable_sources', 'read_rules_and_exclusions', 'check_change_candidates', 'find_available_slots', 'read_task_progress', 'read_change_history', 'read_optimization_scope', 'prepare_schedule_optimization', 'read_schedule_optimization', 'revise_schedule_optimization', 'select_schedule_optimization', 'cancel_schedule_optimization', 'prepare_schedule_optimization_undo'].includes(String(item.kind))
      && (item.scope === undefined || record(item.scope))))) return false
  if (value.choice != null && !validChoice(value.choice)) return false
  if (value.actionError !== undefined && typeof value.actionError !== 'string') return false
  if (value.actionStatus !== undefined
    && !['pending', 'applying', 'confirmed', 'cancelled', 'superseded', 'interrupted'].includes(String(value.actionStatus))) return false
  if (value.action !== undefined) {
    if (!record(value.action) || typeof value.action.type !== 'string') return false
    if (value.action.runtimeBuild !== undefined && (typeof value.action.runtimeBuild !== 'string' || value.action.runtimeBuild.length > 100)) return false
    if (value.action.summary !== undefined && typeof value.action.summary !== 'string') return false
    if (value.action.status !== undefined && typeof value.action.status !== 'string') return false
    if (value.action.payload !== undefined && !record(value.action.payload)) return false
  }
  return true
}

export function loadConversation(scope: ConversationScope): ConversationSnapshot | null {
  const raw = sessionStorage.getItem(CONVERSATION_STORAGE_KEY)
  if (!raw) return null
  const value: unknown = JSON.parse(raw)
  if (!record(value) || value.version !== 1 || typeof value.username !== 'string'
    || typeof value.semester !== 'string' || typeof value.sessionId !== 'string'
    || typeof value.draft !== 'string' || typeof value.open !== 'boolean'
    || !Array.isArray(value.messages) || !value.messages.every(validMessage)
    || new Set(value.messages.map(message => message.id)).size !== value.messages.length) {
    throw new Error('聊天记录缓存格式无效')
  }
  if (value.username !== scope.username || value.semester !== scope.semester) return null
  const messages = value.messages.map((message): ConversationMessage => {
    const restored = { ...message }
    if (restored.status === 'pending') {
      restored.status = 'interrupted'
      restored.content = restored.requestId ? '正在查询上一轮请求状态。' : '请求已中断或网络连接失败，请重新提问。'
      restored.html = ''
    }
    if (restored.actionStatus === 'applying') {
      restored.actionStatus = 'interrupted'
      restored.actionError = '操作结果尚未确认，请先检查课表，避免重复执行。'
    }
    return restored
  })
  return { version: 1, username: value.username, semester: value.semester,
    sessionId: value.sessionId, draft: value.draft, open: value.open, messages }
}

export function saveConversation(snapshot: ConversationSnapshot) {
  sessionStorage.setItem(CONVERSATION_STORAGE_KEY, JSON.stringify(snapshot))
}

export function clearConversation() {
  sessionStorage.removeItem(CONVERSATION_STORAGE_KEY)
}
