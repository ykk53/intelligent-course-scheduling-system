import type { StoreDefinition } from 'pinia'
import type { Course, Placement } from '@/types/domain'
import type { ScheduleRules } from '@/types/systemSettings'
import type { TimeSlot } from '@/constants/schedule'
import type { TheoryLabBindingSettings } from '@/api/services/schedule.service'

interface ScheduleState {
  semesterCode: string
  semesterBusy: boolean
  courses: Course[]
  publicClassNames: string[]
  resources: { timeSlots: TimeSlot[] }
  scheduleGrid: Array<{ courseId: number; timeSlotId: string }>
  engineStatus: string
  conflictLogs: string[]
  workbenchPlacements: Placement[]
  savedPlacements: Placement[]
  workbenchRules: ScheduleRules | null
  savedRules: ScheduleRules | null
  workbenchSourceTaskId: string
  savedSourceTaskId: string
  workbenchDirty: boolean
  appliedDraft: { id?: number; slot: number; version: number; name: string } | null
  workbenchParticipationIds: number[]
  workbenchDraftBindings: TheoryLabBindingSettings | null
  workflow: { importDone: boolean; scheduleDone: boolean }
}

interface ScheduleActions {
  activateSemester(code: string): void
  setImportedCourses(courses: Course[]): void
  setCourses(courses: Course[]): void
  startAIEngine(): Promise<void>
  moveCourse(courseId: number, timeSlotId: string): boolean
  clearSchedule(): void
  setWorkbenchPlacements(placements: Placement[]): void
  setWorkbenchRules(rules: ScheduleRules, sourceTaskId?: string): void
  clearWorkbenchPlacements(): void
  saveWorkbenchPlacements(): void
  setImportDone(done?: boolean): void
  setScheduleDone(done?: boolean): void
}

export const useScheduleStore: StoreDefinition<'schedule', ScheduleState, {
  classGroups(): string[]
  dashboardStats(): { teacherCount: number; courseCount: number; progress: number }
  unscheduledCourses(): Course[]
  calendarEvents(): Array<{ id: number; title: string; slotId: string }>
}, ScheduleActions>
