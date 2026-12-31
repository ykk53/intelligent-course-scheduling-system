import { http } from '../http'
import type { ApiResponse } from '../types'
import type { OptimizationCandidate } from './optimization.service'

export type TaskMode = 'AUTO' | 'KEY' | 'STEP'
export interface TaskPreference {
  mode: TaskMode
  trialText: string
}
export type TaskKind = 'TRIAL' | 'REPORT'
export const stateLabel = {
  QUEUED: '等待执行',
  RUNNING: '执行中',
  PAUSING: '暂停中',
  PAUSED: '已暂停',
  NEEDS_INPUT: '等待补充',
  WAITING_APPROVAL: '等待确认',
  COMPLETED: '已完成',
  FAILED: '执行中断',
  CANCELLED: '已取消',
}
export interface TaskHeader {
  id: string
  goal: string
  revision: number
  state: keyof typeof stateLabel
}
export interface TaskEvent {
  sequence: number
  revision: number
  type: string
  summary: string
  at: string
}
export interface Checkpoint {
  revision: number
  parent: number | null
  goal: string
  candidate: boolean
  summary: string
  baseline: string | null
}
export interface AgentTask extends TaskHeader {
  unmet?: string
  attempts?: Array<{
    revision: number
    round: number
    gaps: number
    evening: number
    moved: number
    overlaps: number
    millis: number
    retained: boolean
    reason: string
  }>
  flow?: TaskFlow
  semesterCode: string
  teacherChoice?: { alias: string; names: string[] }
  runId: string
  kind: TaskKind
  mode: TaskMode
  stage: string
  className: string
  locks: number[]
  previewId?: string
  expiresAt?: string
  applied: boolean
  undo: boolean
  resultTaskId?: string
  summary: string
  checkpoints: Checkpoint[]
  plan?: { filters: string[]; groupBy: string; teacher: string; course: string; className: string }
  report?: {
    examined: number
    counts: Record<string, number>
    rows: Array<{
      courseId: number
      course: string
      classes: string[]
      teacher: string
      span: number
      participating: boolean
      scheduled: boolean
    }>
  }
}
export interface TaskReview {
  stale: boolean
  applied: boolean
  reasons: string[]
  differences: Array<{
    source: string
    courseId: number
    name: string
    before: string
    current: string
  }>
  unchangedTargets: number[]
  conflicts: number[]
}
export interface Artifact {
  policy?: {
    version: number
    periods: number
    facts: string[]
    courses: Record<
      number,
      { teacher: string; weeks: string; protection: string; checks: string[] }
    >
  }
  revision: number
  baseline: string
  scoreVersion: number
  elapsedMillis: number
  missingTeachers: number
  overlap: {
    units: number
    acceptedPublicUnits: number
    truncated: boolean
    details: Array<{
      className: string
      dayOfWeek: number
      startUnit: number
      endUnit: number
      firstCourse: string
      secondCourse: string
    }>
  }
  names: Record<number, string>
  candidates: OptimizationCandidate[]
  report: Array<{
    ruleId: string
    evidence: string[]
    priorityClass: string
    metricName: string
    metric: number
    totalUnits: number
  }>
}
export interface TaskGate {
  requestId: string
  action: string
  goal: string
}
export interface TaskFlow {
  steps: Array<{
    type: 'REPORT' | 'POLICY' | 'OPERATION' | 'TRIAL'
    text: string
    requireEmpty: boolean
  }>
  cursor: number
  gate?: TaskGate
  results: Array<{
    index: number
    summary: string
    counts?: Record<string, number>
    rowCount: number
    rows: NonNullable<AgentTask['report']>['rows']
    citations: Array<{
      documentId: string
      revision: number
      title: string
      source: string
      excerpt: string
    }>
    receipt?: string
  }>
}
export interface TaskTools {
  library?: boolean
  enabled: boolean
  trial: boolean
  write: boolean
  tools: Array<{ name: string; description: string; scope: string }>
}
export interface TaskView {
  task: AgentTask
  events: TaskEvent[]
}
export type Operation = 'control' | 'messages' | 'revisions' | 'restore' | 'approve' | 'undo'
export interface TaskInput {
  action?: 'PAUSE' | 'RESUME' | 'CANCEL' | 'MODE' | 'QUESTION' | 'VARIANT' | 'RECHECK' | 'REUSE'
  text?: string
  mode?: TaskMode
  className?: string
  locks?: number[]
  checkpointId?: number
  previewId?: string
  candidateHash?: string
  courseId?: number
  day?: number
  period?: number
  swapCourseId?: number
  sourceCourseIds?: number[]
}
async function checked<T>(request: Promise<ApiResponse<T>>) {
  const res = await request
  if (res.code !== 0) throw new Error(res.message || '任务操作未完成')
  return res.data
}
const base = '/agent/tasks'
export const taskApi = {
  nextTerms: () =>
    checked(http.get<ApiResponse<string[]>>(base + '/next-semester', { cache: 'no-store' })),
  preference: () =>
    checked(
      http.get<ApiResponse<TaskPreference | null>>(base + '/preferences', { cache: 'no-store' }),
    ),
  remember: (value: TaskPreference) =>
    checked(http.put<ApiResponse<TaskPreference>>(base + '/preferences', value)),
  forget: () => checked(http.delete<ApiResponse<null>>(base + '/preferences')),
  tools: () => checked(http.get<ApiResponse<TaskTools>>('/agent/tools', { cache: 'no-store' })),
  list: (semesterCode: string, offset = 0) =>
    checked(
      http.get<ApiResponse<TaskHeader[]>>(base, {
        query: { semesterCode, offset },
        cache: 'no-store',
      }),
    ),
  get: (id: string) =>
    checked(http.get<ApiResponse<TaskView>>(`${base}/${id}`, { cache: 'no-store' })),
  review: (id: string, revision: number) =>
    checked(
      http.get<ApiResponse<TaskReview>>(`${base}/${id}/review`, {
        query: { revision },
        cache: 'no-store',
      }),
    ),
  artifact: (id: string, revision: number) =>
    checked(
      http.get<ApiResponse<Artifact>>(`${base}/${id}/artifacts`, {
        query: { revision },
        cache: 'no-store',
      }),
    ),
  create: (body: {
    requestId: string
    semesterCode: string
    goal: string
    kind: TaskKind
    mode: TaskMode
    className: string
    locks: number[]
    sessionId?: string
  }) => checked(http.post<ApiResponse<AgentTask>>(base, body)),
  command: (
    task: AgentTask,
    op: Operation,
    requestId: string,
    input: TaskInput,
    answer?: string,
  ) => {
    const command = { ...input, requestId, expectedRevision: task.revision, runId: task.runId }
    if (op === 'approve' && answer !== undefined)
      return checked(
        http.post<ApiResponse<AgentTask>>(`${base}/${task.id}/dialog-approve`, { command, answer }),
      )
    return checked(http.post<ApiResponse<AgentTask>>(`${base}/${task.id}/${op}`, command))
  },
  events: (id: string, cursor: number, signal: AbortSignal, onEventId: (seq: number) => void) =>
    http.get<void>(`${base}/${id}/events`, {
      headers: { 'Last-Event-ID': String(cursor), Accept: 'text/event-stream' },
      signal,
      onEventId,
      cache: 'no-store',
      timeoutMs: 70000,
    }),
}
