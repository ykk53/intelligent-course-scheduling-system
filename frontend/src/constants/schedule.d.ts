import type { Course } from '@/types/domain'
export interface TimeSlot { id: string; day: string; period: string; periodIndex: number }
export const DAYS: string[]
export const PERIODS: string[]
export const TIME_SLOTS: TimeSlot[]
export const MOCK_COURSES: Course[]
export const DEFAULT_CLASS_GROUPS: string[]
