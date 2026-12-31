import { http } from '../http'
import type { OptimizationReceipt } from './optimization.service'
import type { ApiResponse } from '../types'

export interface AgentChatPayload {
  requestId?: string
  prompt: string
  sessionId?: string
  systemPrompt?: string
  model?: string
  temperature?: number
  inputs?: Record<string, unknown>
}

export interface AgentPendingAction {
  runtimeBuild?: string
  actionId?: string
  sessionId?: string
  semesterCode?: string
  expiresAt?: string
  type: string
  status?: string
  summary?: string
  payload?: Record<string, unknown>
}

export interface AgentMoveVerification {
    status: 'verified'
    lessonId: number
    actualTimeslotId: number
    day: number
    period: number
    manualChecked: boolean
    publishedChecked: boolean
}

export interface SlotMove { kind: string; originDay: string; targetDay: number; start: number; span: number }
export interface PoolTask { id: number; name: string; kind: string; teacher: string; teachingClass: string; partnerId?: number }
export type AgentChoice =
  | { kind: 'slots'; batch: string; summary: string; options: Array<{ index: number; moves: SlotMove[] }> }
  | { kind: 'pool'; batch: string; limit: number; tasks: PoolTask[] }
export type AgentChoiceInput =
  | { kind: 'slots'; batch: string; index: number }
  | { kind: 'pool'; batch: string; ids: number[] }

export interface AgentChatResult {
  choice?: AgentChoice
  runtimeStatus?: 'answer' | 'clarify' | 'partial' | 'failed' | 'proposal'
  evidence?: AgentEvidence[]
  warnings?: string[]
  traceId?: string
  verification?: AgentMoveVerification | { status: 'verified'; moves: AgentMoveVerification[] } | { status: 'verified'; optimizationReceipt: OptimizationReceipt }
  provider: string
  model: string
  sessionId?: string
  answer: string
  answerHtml?: string
  answerDetails?: string
  answerDetailsHtml?: string
  createdAt?: number
  pendingAction?: AgentPendingAction
}

export interface AgentEvidence {
  evidence_ref: string
  kind: 'runtime_context' | 'entity_resolution' | 'read_timetable' | 'analyze_timetable' | 'compare_timetables' | 'list_timetable_sources' | 'read_rules_and_exclusions' | 'check_change_candidates' | 'find_available_slots' | 'read_task_progress' | 'read_change_history' | 'read_optimization_scope' | 'prepare_schedule_optimization' | 'read_schedule_optimization' | 'revise_schedule_optimization' | 'select_schedule_optimization' | 'cancel_schedule_optimization' | 'prepare_schedule_optimization_undo'
  semester_code?: string
  source_ref?: string
  source_refs?: string[]
  source_version?: string
  total_matching?: number
  truncated?: boolean
  system_context?: { current_scheduling_semester?: string | null }
  scope?: {
    semester_code?: string
    page_semester?: string
    source?: string
    draft_slot?: number
    draft_name?: string
    plan_id?: number
    plan_version?: number
    plan_name?: string
    draft_version?: number
    class_name?: string
    teacher_name?: string
    course_name?: string
    course_id?: number
    day?: number
    task_id?: string
    limit?: number
    left?: Record<string, unknown>
    right?: Record<string, unknown>
  }
}

export function evidenceLabel(evidence: AgentEvidence) {
  const labels = { runtime_context: '系统上下文', entity_resolution: '对象查询', read_timetable: '已保存课表', analyze_timetable: '已保存课表分析', compare_timetables: '课表指标比较', list_timetable_sources: '课表来源目录', read_rules_and_exclusions: '系统规则与排除名单', check_change_candidates: '调课候选校验', find_available_slots: '可用时段', read_task_progress: '排课任务进度', read_change_history: '调课变更历史', read_optimization_scope: '优化教学任务范围', prepare_schedule_optimization: '后台优化准备', read_schedule_optimization: '优化状态', revise_schedule_optimization: '优化要求修订', select_schedule_optimization: '优化候选选择', cancel_schedule_optimization: '优化取消', prepare_schedule_optimization_undo: '优化撤销预览' }
  if (evidence.kind === 'runtime_context') return ['系统学期设置',
    `当前待排：${evidence.system_context?.current_scheduling_semester || '未设置'}`,
    evidence.scope?.page_semester ? `页面所选：${evidence.scope.page_semester}` : undefined].filter(Boolean).join(' · ')
  const day = evidence.scope?.day
  return [evidence.scope?.source === 'latest_plan' ? `最新已发布方案：${evidence.scope.plan_name || '未命名'}（版本${evidence.scope.plan_version}）` : evidence.scope?.source === 'draft' ? `方案${evidence.scope.draft_slot}：${evidence.scope.draft_name || '未命名'}（版本${evidence.scope.draft_version}）` : labels[evidence.kind] || '数据来源', evidence.scope?.semester_code || evidence.semester_code,
    evidence.scope?.class_name || evidence.scope?.teacher_name, evidence.scope?.course_name,
    typeof day === 'number' && day >= 1 && day <= 7 ? ['', '周一', '周二', '周三', '周四', '周五', '周六', '周日'][day] : undefined,
    evidence.truncated ? '记录已分页' : undefined].filter(Boolean).join(' · ')
}

export interface AgentConversationResetPayload {
  sessionId?: string
}

export interface AgentConversationResetResult {
  provider: string
  sessionId?: string
  createdAt?: number
}

export function chat(payload: AgentChatPayload, signal?: AbortSignal) {
  return http.post<ApiResponse<AgentChatResult>>('/agent/chat', payload, { timeoutMs: 110000, signal })
}

export function confirmAction(action: AgentPendingAction, sessionId?: string, semesterCode?: string) {
  return http.post<ApiResponse<AgentChatResult>>('/agent/actions/confirm', { actionId: action.actionId, sessionId, semesterCode })
}

export function cancelAction(action: AgentPendingAction, sessionId?: string, semesterCode?: string) {
  return http.post<ApiResponse<AgentChatResult>>('/agent/actions/cancel', { actionId: action.actionId, sessionId, semesterCode })
}

export interface AgentActionState {
  actionId: string
  status: 'pending' | 'applied' | 'cancelled' | 'expired'
  result?: AgentChatResult | null
  expiresAt: string
}

export function actionState(actionId: string, sessionId: string, semesterCode: string) {
  return http.get<ApiResponse<AgentActionState>>(`/agent/actions/${encodeURIComponent(actionId)}`, { query: { sessionId, semesterCode }, timeoutMs: 10000, cache: 'no-store' })
}

export function resetConversation(payload: AgentConversationResetPayload = {}) {
  return http.post<ApiResponse<AgentConversationResetResult>>('/agent/conversation/reset', payload)
}

export interface AgentRequestStatus {
  requestId: string
  sessionId: string
  status: 'running' | 'completed' | 'failed' | 'cancelled' | 'expired'
  cancellable: boolean
  result?: AgentChatResult
}

export function providers() {
  return http.get<ApiResponse<{ runtimeProtocol?: string; requestControlSupported?: boolean; chatChoicesSupported?: boolean }>>('/agent/providers')
}

export function requestStatus(requestId: string, sessionId: string) {
  return http.get<ApiResponse<AgentRequestStatus>>(`/agent/requests/${encodeURIComponent(requestId)}`, { query: { sessionId }, timeoutMs: 10000, cache: 'no-store' })
}

export function cancelRequest(requestId: string, sessionId: string) {
  return http.post<ApiResponse<AgentRequestStatus>>(`/agent/requests/${encodeURIComponent(requestId)}/cancel`, { sessionId }, { timeoutMs: 10000 })
}
