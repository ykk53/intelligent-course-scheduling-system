import { describe, expect, it } from 'vitest'
import { assertExclusionScope } from '../exclusionScope'
import type { Course } from '@/types/domain'

const courses: Course[] = [{ id: 1, name: '教育见习', teacher: '', classGroup: '甲班', duration: 32 }]
const row = { courseId: 1, courseName: '教育见习', excluded: false, automatic: false }
describe('course and exclusion snapshot consistency', () => {
  it('accepts the full matching ID and name set without changing participation', () => {
    const settings = { courses: [{ ...row }], version: 'version' }
    assertExclusionScope(courses, settings)
    expect(settings.courses[0]).toEqual(row)
    expect(courses[0]).not.toHaveProperty('weeklyScheduled')
  })
  it('detects external participation changes while accepting a saved excluded course', () => {
    expect(() => assertExclusionScope([{ ...courses[0]!, weeklyScheduled: true }],
      { courses: [{ ...row, excluded: true }], version: 'v' })).toThrow('课程名单')
    expect(() => assertExclusionScope([{ ...courses[0]!, weeklyScheduled: false }],
      { courses: [{ ...row, excluded: true }], version: 'v' })).not.toThrow()
  })
  it.each([
    { courses: [], version: 'v' },
    { courses: [{ ...row, courseId: 2 }], version: 'v' },
    { courses: [row, row], version: 'v' },
    { courses: [{ ...row, courseName: '旧课程' }], version: 'v' },
    { courses: [{ ...row, automatic: true }], version: 'v' },
    { courses: [row], version: '' },
    { courses: null, version: 'v' },
  ])('rejects a partial, duplicated or stale snapshot: %j', settings => {
    expect(() => assertExclusionScope(courses, settings)).toThrow('课程名单')
  })
})
