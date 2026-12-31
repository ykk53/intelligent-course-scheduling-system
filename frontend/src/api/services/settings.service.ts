import { http } from '../http'
import type { ApiResponse } from '../types'
import type { ScheduleRules } from '@/types/systemSettings'

export function getSettings() {
  return http.get<ApiResponse<ScheduleRules | null>>('/system/settings')
}

export function updateSettings(payload: ScheduleRules) {
  return http.put<ApiResponse<ScheduleRules | null>>('/system/settings', payload)
}
