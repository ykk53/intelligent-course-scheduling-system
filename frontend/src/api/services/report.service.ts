import { http } from '../http'
import type { ApiResponse } from '../types'

export interface ExportPdfPayload {
  semester: string
  className: string
}

export interface ImportHistoryResult {
  fileId: number
  semesterCode: string
  totalRows: number
  successRows: number
  failedRows: number
  sheetCount: number
}

export interface HistoricalTimetableEntry {
  classGroup: string
  courseName: string
  teacherName?: string
  weeksText?: string
  dayOfWeek: number
  startUnit: number
  spanUnits: number
  location?: string
}

export interface HistoricalClassList {
  semesterCode: string
  classGroups: string[]
}

export function exportSchedulePdf(payload: ExportPdfPayload) {
  // TODO: Replace endpoint path after backend API is finalized.
  return http.post<ApiResponse<{ downloadUrl: string }>>('/reports/schedule/pdf', payload)
}

export function importHistoricalTimetable(file: File, semesterCode?: string) {
  const form = new FormData()
  form.append('file', file)
  if (semesterCode) {
    form.append('semesterCode', semesterCode)
  }
  return http.post<ApiResponse<ImportHistoryResult>>('/reports/history/import', form)
}

export function listHistoricalClasses(semesterCode: string) {
  return http.get<ApiResponse<HistoricalClassList>>('/reports/history/classes', {
    query: { semesterCode },
  })
}

export function latestHistoricalClasses() {
  return http.get<ApiResponse<HistoricalClassList>>('/reports/history/classes/latest')
}

export function listHistoricalTimetable(semesterCode: string, classGroup: string) {
  return http.get<ApiResponse<HistoricalTimetableEntry[]>>('/reports/history/timetable', {
    query: { semesterCode, classGroup },
  })
}

export function getHistoryReports(query: { semester?: string; className?: string } = {}) {
  // TODO: Replace endpoint path after backend API is finalized.
  return http.get<ApiResponse<Array<{ id: string; semester: string; className: string; createdAt: string }>>>(
    '/reports/history',
    { query },
  )
}
