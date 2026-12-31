import { http } from '../http'
import type { ApiResponse } from '../types'
import type { Placement } from '@/types/domain'
import type { ScheduleRules } from '@/types/systemSettings'
import type { SaveSchedulePayload } from './schedule.service'
import type { AgentPendingAction, AgentChatResult } from './agent.service'

export type OptimizationStatus = 'QUEUED' | 'RUNNING' | 'READY' | 'NEEDS_INPUT' | 'NO_CANDIDATE' | 'FAILED' | 'CANCELLED' | 'STALE' | 'APPLIED' | 'INTERRUPTED'
export type OptimizationPosition = Pick<Placement, 'courseId' | 'className' | 'day' | 'startUnit' | 'span'>
export interface OptimizationRequest {
  sessionId: string; requestId: string; semesterCode: string; mode: 'BALANCE' | 'INSERT'; className: string
  requestedCourseIds: number[]; lockedCourseIds: number[]; allowCrossClass: boolean; maxMoves: number; budgetMillis: number
  requirementsText: string; workbench?: SaveSchedulePayload
}
export interface OptimizationTask {
  courseId: number; taskId: number | null; name: string; teachingClass: string | null; teacherName: string
  bound: boolean; defaultSpan: number; classes: Record<string, number>
}
export interface OptimizationChange {
  courseId: number; name: string; taskType: string; teacher: string; classes: string[]
  before: OptimizationPosition | null; after: OptimizationPosition | null; kind: 'MOVE' | 'INSERT' | 'RETURN_TO_POOL'
}
export interface OptimizationMetrics {
  dailyLoads: Record<string, number[]>; maximumDailyLoad: Record<string, number>; balance: number
  gaps: number; eveningUnits: number; totalUnits: number; taskCount: number
}
export interface OptimizationCandidate {
  id: string; label: string; hash: string; placements: OptimizationPosition[]
  optimizationChanges: OptimizationChange[]; formalChanges: OptimizationChange[]; workbenchChanges: OptimizationChange[]
  actualSynchronization: OptimizationChange[]; publishedSynchronization: OptimizationChange[]
  before: OptimizationMetrics; after: OptimizationMetrics; moved: number; inserted: number
  includedCourseIds: number[]; remainingCourseIds: number[]; affectedClasses: string[]; affectedTeachers: string[]; score: string; validation: string
}
export interface OptimizationReceipt {
  preparationId: string; revision: number; resultTaskId: string; planId: number; planVersion: number
  inputFingerprint: string; resultFingerprint: string; placements: OptimizationPosition[]
  requested: number; inserted: number; scheduled: number; remaining: number; undo: boolean; appliedAt: string
}
export interface OptimizationView {
  preparationId: string; revision: number; status: OptimizationStatus; expiresAt: string
  inputFingerprint: string; workbenchFingerprint: string; errorCode: string | null; errorMessage: string | null
  snapshot: {
    version: number; request: OptimizationRequest; rules: ScheduleRules; currentRules: ScheduleRules; catalog: OptimizationTask[]
    baselines: { saved: OptimizationPosition[]; workbench: OptimizationPosition[]; actual: OptimizationPosition[]; published: OptimizationPosition[]; sourceTaskId: string | null; hasWorkbench: boolean; workbenchHash: string }
    inheritedRequirements: { rules: Array<{ id: string; kind: string; priority: string; evidence: string[] }> }
    effectiveRequirements: { rules: Array<{ id: string; kind: string; priority: string; evidence: string[] }> }
    issues: string[]; candidates: OptimizationCandidate[]; receipt: OptimizationReceipt | null; undoOfId: string | null
    elapsedMillis: number; searchConclusion: string | null
  }
}
const base = '/schedule/optimizations'
export const optimizationApi = {
  capabilities: () => http.get<ApiResponse<{ enabled: boolean; hardMaxMoves?: number }>>(`${base}/capabilities`),
  current: (sessionId: string) => http.get<ApiResponse<OptimizationView | null>>(`${base}/current`, { query: { sessionId }, cache: 'no-store' }),
  get: (id: string, sessionId: string) => http.get<ApiResponse<OptimizationView>>(`${base}/${encodeURIComponent(id)}`, { query: { sessionId }, cache: 'no-store' }),
  prepare: (request: OptimizationRequest) => http.post<ApiResponse<OptimizationView>>(`${base}/prepare`, request),
  revise: (id: string, expectedRevision: number, request: OptimizationRequest) => http.post<ApiResponse<OptimizationView>>(`${base}/${encodeURIComponent(id)}/revise`, { expectedRevision, request }),
  select: (view: OptimizationView, candidate: OptimizationCandidate) => http.post<ApiResponse<AgentPendingAction>>(`${base}/${encodeURIComponent(view.preparationId)}/select`, { sessionId: view.snapshot.request.sessionId, revision: view.revision, candidateId: candidate.id, candidateHash: candidate.hash }),
  cancel: (view: OptimizationView) => http.post<ApiResponse<OptimizationView>>(`${base}/${encodeURIComponent(view.preparationId)}/cancel`, { sessionId: view.snapshot.request.sessionId, revision: view.revision }),
  undo: (view: OptimizationView, requestId: string) => http.post<ApiResponse<OptimizationView>>(`${base}/${encodeURIComponent(view.preparationId)}/undo`, { sessionId: view.snapshot.request.sessionId, revision: view.revision, requestId }),
  confirm: (action: AgentPendingAction, view: OptimizationView, candidate: OptimizationCandidate, workbench?: SaveSchedulePayload) => http.post<ApiResponse<AgentChatResult>>('/agent/actions/confirm', { actionId: action.actionId, sessionId: view.snapshot.request.sessionId, semesterCode: view.snapshot.request.semesterCode, optimizationRevision: view.revision, candidateHash: candidate.hash, workbench }),
}

/** Stable local comparison only; server authorization uses independently calculated fingerprints. */
export function optimizationWorkbenchKey(workbench?: SaveSchedulePayload) {
  if (!workbench) return ''
  return JSON.stringify({ semester: workbench.semester, sourceTaskId: workbench.sourceTaskId || '', rulesVersion: workbench.rulesVersion,
    sourceDraftId: workbench.sourceDraftId ?? null, sourceDraftSlot: workbench.sourceDraftSlot ?? null, sourceDraftVersion: workbench.sourceDraftVersion ?? null,
    placements: [...workbench.placements].map(p => ({ courseId: p.courseId, className: p.className.trim(), day: p.day, startUnit: p.startUnit, span: p.span })).sort((a, b) => a.courseId - b.courseId || a.className.localeCompare(b.className)) })
}
