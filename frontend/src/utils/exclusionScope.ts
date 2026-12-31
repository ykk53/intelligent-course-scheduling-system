import type { Course } from '@/types/domain'
import type { ScheduleExclusionSettings } from '@/api/services/schedule.service'

export function assertExclusionScope(courses: Course[], candidate: unknown): asserts candidate is ScheduleExclusionSettings {
  const message = '课程名单与当前工作台不一致，请关闭窗口并重新加载课程后再设置排除；当前排除设置未保存'
  if (!candidate || typeof candidate !== 'object' || !('courses' in candidate) || !Array.isArray(candidate.courses)
    || !('version' in candidate) || typeof candidate.version !== 'string' || !candidate.version) throw new Error(message)
  const expected = new Map(courses.map(course => [course.id, course]))
  const seen = new Set<number>()
  const rows: unknown[] = candidate.courses
  for (const row of rows) {
    if (!row || typeof row !== 'object' || !('courseId' in row) || typeof row.courseId !== 'number'
      || !Number.isSafeInteger(row.courseId) || row.courseId < 1 || seen.has(row.courseId)
      || !('courseName' in row) || typeof row.courseName !== 'string'
      || !('excluded' in row) || typeof row.excluded !== 'boolean' || !('automatic' in row) || typeof row.automatic !== 'boolean'
      || (row.automatic && !row.excluded)) throw new Error(message)
    const course = expected.get(row.courseId)
    if (!course || course.name !== row.courseName
      || (typeof course.weeklyScheduled === 'boolean' && course.weeklyScheduled === row.excluded)) throw new Error(message)
    seen.add(row.courseId)
  }
  if (expected.size !== courses.length || seen.size !== expected.size) throw new Error(message)
}
