import { http } from '../http'
import type { ApiResponse } from '../types'
import type { Placement } from '@/types/domain'
import type { ScheduleRules } from '@/types/systemSettings'

export interface ScheduleRunPayload {
  semester: string
  constraints?: string[]
  dateRange?: [string, string]
  specialRequirements?: string
}

export interface SaveSchedulePayload {
  semester: string
  placements: Placement[]
  sourceTaskId?: string
  rulesVersion?: number
  sourceDraftSlot?: number
  sourceDraftVersion?: number
  sourceDraftId?: number
  participatingCourseIds?: number[]
  confirmedParticipationCourseIds?: number[]
  exclusionsVersion?: string
}

export interface ScheduleDraft {
  id?: number | null
  slot: number
  name: string | null
  version: number
  updatedAt: string | null
  courseCount: number
  valid: boolean
  invalidReason: string | null
}
export interface ScheduleDraftDetail extends ScheduleDraft {
  placements: Placement[]
  rules: ScheduleRules
  sourceTaskId?: string
  participatingCourseIds?: number[]
  coursesToRestore?: ScheduleExclusionCourse[]
  bindings?: TheoryLabBindingSettings
}
export interface ScheduleParticipationPreview {
  version: string
  courses: ScheduleExclusionCourse[]
}
export function previewScheduleParticipation(payload: SaveSchedulePayload) {
  return http.post<ApiResponse<ScheduleParticipationPreview>>('/schedules/drafts/participation-preview', payload,
    { query: { semester: payload.semester } })
}
export function getScheduleDrafts(semester: string) {
  return http.get<ApiResponse<ScheduleDraft[]>>('/schedules/drafts', { query: { semester } })
}
export function getScheduleDraft(semester: string, slot: number) {
  return http.get<ApiResponse<ScheduleDraftDetail>>(`/schedules/drafts/${slot}`, { query: { semester } })
}
export function saveScheduleDraft(semester: string, slot: number, payload: SaveSchedulePayload & { name: string; expectedVersion: number; expectedDraftId?: number }) {
  return http.put<ApiResponse<ScheduleDraft>>(`/schedules/drafts/${slot}`, payload, { query: { semester } })
}

export function deleteScheduleDraft(semester: string, draft: ScheduleDraft) {
  return http.delete<ApiResponse<ScheduleDraft[]>>(`/schedules/drafts/${draft.slot}`, {
    query: { semester, draftId: draft.id, expectedVersion: draft.version },
  })
}

export function runSmartSchedule(payload: ScheduleRunPayload) {
  // TODO: Replace endpoint path after backend API is finalized.
  return http.post<ApiResponse<{ taskId: string }>>('/schedules/run', payload)
}

export interface ScheduleTaskResult {
  importedCourseChanges?: { courseId: number; name: string; teacher: string; classes: string;
    beforeDay: string; beforeStart: number; afterDay: string; afterStart: number; span: number; taskType?: string; weeks?: string }[]
  status: 'pending' | 'running' | 'completed' | 'failed' | 'needs_review'
  progress?: number
  elapsedSeconds?: number
  timeoutSeconds?: number
  placements?: Placement[]
  errorMessage?: string
  published?: boolean
  overlapUnits?: number
  overlapDetails?: { className: string; dayOfWeek: number; startUnit: number; endUnit: number; firstCourse: string; secondCourse: string }[]
  rules: ScheduleRules
}

export function getScheduleTaskResult(taskId: string) {
  return http.get<ApiResponse<ScheduleTaskResult>>(`/schedules/tasks/${taskId}`)
}

export function saveSchedule(payload: SaveSchedulePayload) {
  // TODO: Replace endpoint path after backend API is finalized.
  return http.post<ApiResponse<{ scheduleId: string }>>('/schedules/save', payload)
}

export function getScheduleBySemester(semester: string) {
  // TODO: Replace endpoint path after backend API is finalized.
  return http.get<ApiResponse<{ placements: Placement[]; publicClassNames?: string[]; rules: ScheduleRules; sourceTaskId?: string; supportedConstraints?: string[] }>>('/schedules', {
    query: { semester },
  })
}

export interface TheoryLabBinding {
  theoryCourseId: number
  labCourseId: number
  courseName: string
  teachingClass: string
  teacher: string
  classGroup: string
  roomName?: string
  theoryUnits: number
  labUnits: number
  totalUnits: number
  automatic: boolean
  bound: boolean
  forcedSeparate?: boolean
  differentDay?: boolean
}

export interface TheoryLabBindingSettings {
  courses: TheoryLabBinding[]
  maxContinuousUnits?: number
  version: string
}

export function getTheoryLabBindings(semester: string) {
  return http.get<ApiResponse<TheoryLabBindingSettings>>('/schedules/theory-lab-bindings', { query: { semester } })
}

export interface TheoryLabCourseOption {
  theoryCourseId: number
  theoryUnits: number
  labUnits: number
  separate: boolean
  differentDay: boolean
}

export function updateTheoryLabBindings(semester: string, courses: TheoryLabCourseOption[], version: string) {
  return http.put<ApiResponse<TheoryLabBindingSettings>>('/schedules/theory-lab-bindings',
    { courses, version }, { query: { semester } })
}

export interface ScheduleExclusionCourse {
  courseId: number
  courseCode: string | null
  courseName: string
  teacher: string | null
  classGroup: string | null
  teachingClass: string | null
  excluded: boolean
  automatic: boolean
}

export interface ScheduleExclusionSettings {
  courses: ScheduleExclusionCourse[]
  version: string
}

export function getScheduleExclusions(semester: string) {
  return http.get<ApiResponse<ScheduleExclusionSettings>>('/schedules/exclusions', { query: { semester }, cache: 'no-store' })
}

export function updateScheduleExclusions(semester: string, courseIds: number[], version: string) {
  return http.put<ApiResponse<ScheduleExclusionSettings>>('/schedules/exclusions',
    { courseIds, version }, { query: { semester } })
}

