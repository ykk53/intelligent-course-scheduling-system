import { http } from '../http'
import type { ApiResponse } from '../types'

export interface PublicCourseImportStatus {
  id: number
  fileName: string
  createdAt: string
  courseCount: number
  classCount: number
  classNames: string[]
  occupiedUnits: number
  // Returned for the current upload; a later status read has no upload receipt.
  filteredEntries?: { courseName: string; sheetName: string; cell: string }[] | null
}
export function getPublicCourseImport(semester: string) {
  return http.get<ApiResponse<PublicCourseImportStatus | null>>('/public-courses', { query: { semester }, cache: 'no-store' })
}
export function importPublicCourses(file: File, semester: string, excludeInternationalStudents = true) {
  const body = new FormData()
  body.append('file', file)
  body.append('semester', semester)
  body.append('excludeInternationalStudents', String(excludeInternationalStudents))
  return http.post<ApiResponse<PublicCourseImportStatus>>('/public-courses/import', body)
}
export function deletePublicCourseImport(semester: string, importId: number) {
  return http.post<ApiResponse<null>>('/public-courses/delete', { semester, importId })
}
export function setImportedCourseLock(semester: string, courseId: number, expectedLocked: boolean, locked: boolean) {
  return http.post<ApiResponse<null>>('/public-courses/lock', { semester, courseId, expectedLocked, locked })
}
