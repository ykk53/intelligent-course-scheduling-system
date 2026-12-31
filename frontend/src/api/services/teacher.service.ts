import { http } from '../http'
import type { ApiResponse } from '../types'
import type { ScheduleRules } from '@/types/systemSettings'

export interface TeacherOption { id: number; name: string }
export interface TeacherPreferenceSlot { dayOfWeek: number; period: number; preference: -1 | 0 | 1 }
export interface TeacherPreferenceSettings {
  semester: string
  teacher: TeacherOption
  slots: TeacherPreferenceSlot[]
  rules: ScheduleRules
  version: string
  writable: boolean
  retainedSlotCount: number
}
export interface TeacherPreferenceRequest {
  semester: string
  teacherId: number
  version: string
  slots: TeacherPreferenceSlot[]
}

export function listTeachers(semester: string) {
  return http.get<ApiResponse<TeacherOption[]>>('/teachers', { query: { semester } })
}
export function getTeacherPreference(semester: string, teacherId: number) {
  return http.get<ApiResponse<TeacherPreferenceSettings>>('/teachers/preference', { query: { semester, teacherId } })
}
export function saveTeacherPreference(payload: TeacherPreferenceRequest) {
  return http.post<ApiResponse<TeacherPreferenceSettings>>('/teachers/preference', payload)
}

