import { http } from '../http'
import type { ApiResponse } from '../types'
import type { CreateSemester, SemesterSettings } from '@/types/semesters'

export const listSemesters = () => http.get<ApiResponse<SemesterSettings>>('/semesters')
export const createSemester = (payload: CreateSemester, expectedVersion: number) =>
  http.post<ApiResponse<SemesterSettings>>('/semesters', { ...payload, expectedVersion })
export const setCurrentSemester = (id: number, expectedVersion: number) =>
  http.put<ApiResponse<SemesterSettings>>(`/semesters/${id}/current`, { expectedVersion })
export const setSemesterVisibility = (id: number, hidden: boolean, expectedVersion: number) =>
  http.put<ApiResponse<SemesterSettings>>(`/semesters/${id}/visibility`, { hidden, expectedVersion })
export const deleteSemester = (id: number, expectedVersion: number) =>
  http.delete<ApiResponse<SemesterSettings>>(`/semesters/${id}`, { query: { expectedVersion } })
