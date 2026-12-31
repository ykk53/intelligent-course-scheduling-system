import { http } from '../http'
import type { ApiResponse } from '../types'
import type { LoginPayload, LoginResult } from '@/types/domain'

export function login(payload: LoginPayload) {
  return http.post<ApiResponse<LoginResult>>('/auth/login', payload)
}

export function logout() {
  return http.post<ApiResponse<null>>('/auth/logout')
}

export function getCurrentUser() {
  return http.get<ApiResponse<{ userId: number; username: string; displayName?: string; roles?: string[] }>>('/auth/me')
}