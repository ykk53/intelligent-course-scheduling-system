import { http } from '../http'
import type { ApiResponse, PageResult } from '../types'
import type { Course } from '@/types/domain'

export interface CourseListQuery {
  [key: string]: string | number | boolean | null | undefined
  page?: number
  pageSize?: number
  keyword?: string
  semester?: string
}

export function getCourseList(query: CourseListQuery = {}) {
  return http.get<ApiResponse<PageResult<Course>>>('/courses', { query, cache: 'no-store' })
}

/** Only publish a complete semester list; partial pages must never replace the course pool. */
export async function getAllCourses(semester: string): Promise<Course[]> {
  semester = semester.trim()
  if (!semester.trim()) throw new Error('请选择学期')
  const courses: Course[] = []
  const ids = new Set<number>()
  let total: number | undefined
  let pageSize = 1000
  let firstPageSignature = ''
  const signature = (rows: Course[]) => JSON.stringify(rows.map(course => [course?.id, course?.name, course?.weeklyScheduled]))
  for (let page = 1; ; page++) {
    const res = await getCourseList({ semester, page, pageSize })
    if (res.code !== 0) throw new Error(res.message || '课程加载失败')
    const data = res.data
    if (!data || !Array.isArray(data.records) || !Number.isSafeInteger(data.total) || data.total < 0
      || data.page !== page || !Number.isSafeInteger(data.pageSize) || data.pageSize < 1 || data.pageSize > pageSize
      || (page > 1 && data.pageSize !== pageSize)) throw new Error('课程列表返回不完整，请重新加载')
    if (total !== undefined && total !== data.total) throw new Error('课程名单在加载期间发生变化，请重新加载')
    total = data.total
    pageSize = data.pageSize
    if (data.records.length !== Math.min(pageSize, Math.max(0, total - (page - 1) * pageSize))) {
      throw new Error('课程列表返回不完整，请重新加载')
    }
    for (const course of data.records) {
      if (course?.semesterCode != null && course.semesterCode !== semester) throw new Error('课程名单与所选学期不一致，请重新加载')
      if (!course || !Number.isSafeInteger(course.id) || course.id < 1 || ids.has(course.id)
        || typeof course.name !== 'string' || !course.name.trim()) throw new Error('课程名单重复或已变化，请重新加载')
      ids.add(course.id)
      courses.push(course)
    }
    if (page === 1) firstPageSignature = signature(data.records)
    if (courses.length === total) {
      if (page > 1) {
        // Reimport replaces IDs even when the task count stays the same.
        const check = await getCourseList({ semester, page: 1, pageSize })
        if (check.code !== 0) throw new Error(check.message || '课程名单校验失败，请重新加载')
        if (!check.data || !Array.isArray(check.data.records) || check.data.total !== total
          || check.data.page !== 1 || check.data.pageSize !== pageSize || signature(check.data.records) !== firstPageSignature) {
          throw new Error('课程名单在加载期间发生变化，请重新加载')
        }
      }
      return courses
    }
  }
}

export interface CourseCreatePayload {
  name: string
  semesterCode: string
  teacher: string
  classGroup: string
  duration: number
  weeks: string
  lessonCount: number
  courseCode?: string
  requestId: string
}

export function createCourse(payload: CourseCreatePayload) {
  return http.post<ApiResponse<Course>>('/courses', payload)
}

export interface CourseDeletePreview {
  semesterCode: string
  courses: Array<{ id: number; name: string; courseCode?: string; teachingClass?: string; teacher?: string; classGroup: string }>
  version: string
  savedPlacementCount: number
  lessonCount: number
  draftCount: number
}

export function previewCourseDeletion(semesterCode: string, courseIds: number[]) {
  return http.post<ApiResponse<CourseDeletePreview>>('/courses/delete-preview', { semesterCode, courseIds })
}

export function deleteCourses(semesterCode: string, courseIds: number[], expectedVersion: string) {
  return http.post<ApiResponse<null>>('/courses/delete', { semesterCode, courseIds, expectedVersion })
}

export function importCourseTask(file: File, semester: string, excludeInternationalStudents = true, autoFillCampusByGrade = true, campusGrade = '26') {
  const formData = new FormData()
  formData.append('file', file)
  formData.append('semester', semester)
  formData.append('excludeInternationalStudents', String(excludeInternationalStudents))
  formData.append('autoFillCampusByGrade', String(autoFillCampusByGrade))
  formData.append('campusGrade', campusGrade)
  return http.post<
    ApiResponse<{
      semesterCode: string
      totalRows: number
      successRows: number
      excludedRows?: number
      previewCount: number
      previewCourses: Course[]
    }>
  >('/courses/import', formData)
}

export interface CourseImportField {
  key: string
  label: string
  required: boolean
  aliases: string[]
  description: string
}

export function getCourseImportFields() {
  return http.get<ApiResponse<CourseImportField[]>>('/courses/import-fields')
}
