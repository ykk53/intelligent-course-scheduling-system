import { http } from '../http'
import type { ApiResponse } from '../types'
import type { SaveSchedulePayload, ScheduleRunPayload } from './schedule.service'
import type { ScheduleRules } from '@/types/systemSettings'

export type PriorityClass = 'MUST' | 'SPECIAL' | 'REGULAR'
export type RequirementKind = 'FORBID_TIME' | 'ALLOW_TIME_ONLY' | 'PREFER_TIME' | 'SAME_COURSE_DAY' | 'CONSECUTIVE' | 'DAILY_BALANCE' | 'INTRA_PART_GAP'
export type Strength = 'NORMAL' | 'STRONG' | 'FOCUS'
export interface RequirementWindow {
  dayOfWeek: number
  part: 'MORNING' | 'AFTERNOON' | 'EVENING' | 'ALL' | 'PERIODS'
  startPeriod: number | null
  endPeriod: number | null
}
export interface Suggestion {
  kind: RequirementKind
  direction: 'PREFER' | 'AVOID' | null
  scopeType: 'ALL' | 'TEACHER' | 'CLASS' | 'TASK'
  objectText: string
  windows: RequirementWindow[]
  priorityClass: PriorityClass | null
  weightStrength: Strength | null
  evidenceText: string
  reason: string
}
export interface EditableRequirement {
  id: string
  suggestion: Suggestion
  scopeRef: string | null
  priorityClass: PriorityClass
  weightStrength: Strength | null
  windows: RequirementWindow[]
  priorityOrigin: string
  suggestedPriority: PriorityClass | null
  strengthOrigin?: string
}
export interface Coverage { text: string; status: 'MAPPED' | 'NEEDS_INPUT' | 'UNSUPPORTED'; reason: string }
export interface Relaxation { kind: RequirementKind; choice: 'LOWER' | 'STANDARD'; evidenceText: string; reason?: string | null }
export interface RequirementCandidate { ref: string; type: Suggestion['scopeType']; name: string; label: string; courseIds: number[]; classIds: number[] }
export interface RequirementSnapshot {
  sourceText: string
  run: ScheduleRunPayload
  baseline: SaveSchedulePayload
  rules: EditableRequirement[]
  relaxations: Relaxation[]
  coverage: Coverage[]
  candidates: RequirementCandidate[]
  compiled: { rules: { id: string; kind: RequirementKind; level: number; weight: number; courseIds: number[]; evidence: string[] }[] }
  issues: string[]
  timeRules: ScheduleRules
  policyVersion: string
  inputFingerprint: string
}
export interface RequirementPreparation {
  preparationId: string
  revision: number
  status: 'READY' | 'NEEDS_INPUT' | 'CONSUMED' | 'EXPIRED' | 'CANCELLED' | 'INVALIDATED'
  expiresAt: string
  snapshot: RequirementSnapshot
  taskId: string | null
  confirmedRevision: number | null
}
export interface PreparePayload {
  run: ScheduleRunPayload
  baseline: SaveSchedulePayload
  manualRules?: { rules: Suggestion[]; relaxations: Relaxation[]; coverage: Coverage[] }
}
export interface RequirementChange {
  ruleId: string
  scopeRef: string | null
  priorityClass: PriorityClass
  weightStrength: Strength | null
  windows: RequirementWindow[]
}
export interface RequirementReport {
  taskId: string
  preparationId: string
  confirmedRevision: number
  status: string
  currentArrangementsChanged: boolean
  message: string
  entries: { ruleId: string; evidence: string[]; priorityClass: PriorityClass; kind: RequirementKind; courseIds: number[]; status: string; metric: number; metricName: string; fixedViolationUnits: number; maximumDailyLoadDifference?: number; reason: string }[] | null
  regularAdjustments?: { kind: RequirementKind; choice: 'LOWER' | 'STANDARD'; active: boolean; metric: number; metricName: string; scope: string }[] | null
}
export function prepareRequirements(payload: PreparePayload) {
  return http.post<ApiResponse<RequirementPreparation>>('/schedules/requirements/prepare', payload, { timeoutMs: 100000 })
}
export function getRequirementPreparation(id: string) {
  return http.get<ApiResponse<RequirementPreparation>>(`/schedules/requirements/${encodeURIComponent(id)}`, { cache: 'no-store' })
}
export function reviseRequirements(id: string, expectedRevision: number, changes: RequirementChange[], cancel = false, regularWeightChoices?: Partial<Record<RequirementKind, 'LOWER' | 'STANDARD'>>) {
  return http.put<ApiResponse<RequirementPreparation>>(`/schedules/requirements/${encodeURIComponent(id)}`, { expectedRevision, changes, cancel, regularWeightChoices })
}
export function consumeRequirements(preparation: RequirementPreparation, requestId: string) {
  return http.post<ApiResponse<{ taskId: string; preparationId: string }>>('/schedules/run', {
    semester: preparation.snapshot.run.semester, preparationId: preparation.preparationId, revision: preparation.revision, requestId,
  })
}
export function getRequirementsReport(taskId: string) {
  return http.get<ApiResponse<RequirementReport>>(`/schedules/requirements/tasks/${encodeURIComponent(taskId)}/report`, { cache: 'no-store' })
}
