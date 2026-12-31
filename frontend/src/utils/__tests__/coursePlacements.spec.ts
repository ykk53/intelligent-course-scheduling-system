import { describe, expect, it } from 'vitest'
import { completeCoursePlacements, disjointPublicWeeks } from '../coursePlacements'
import type { Course, Placement } from '@/types/domain'

const course: Course = { id: 1, name: '合班课程', teacher: '教师', classGroup: 'A;B', duration: 32 }
const first: Placement = { id: 1, courseId: 1, className: 'A', day: '周一', startUnit: 1, span: 2, roomName: '旧地点' }

describe('shared course placements', () => {
  it('distinguishes disjoint public weeks while ordinary occupancy remains weekly', () => {
    const a = { ...course, publicCourse: true, weeks: '1-8,16周' }
    const b = { ...course, publicCourse: true, weeks: '9-15周' }
    expect(disjointPublicWeeks(a, b)).toBe(true)
    expect(disjointPublicWeeks(a, { ...b, weeks: '8-15周' })).toBe(false)
    expect(disjointPublicWeeks(a, { ...b, publicCourse: false })).toBe(false)
  })
  it('restores fixed public courses after clear or an older draft', () => {
    const fixed = { ...course, publicCourse: true, publicDay: 1, publicStartUnit: 3, lessonCount: 2, location: '教室' }
    const result = completeCoursePlacements([], [fixed])
    expect(result).toHaveLength(2)
    expect(result[0]).toMatchObject({ day: '周一', startUnit: 3, span: 2, roomName: '教室' })
    expect(completeCoursePlacements(result, [fixed])).toEqual(result)
    expect(() => completeCoursePlacements([first], [fixed])).toThrow('位置已锁定')
  })
  it('excludes practice placements without losing weekly courses or mutating history', () => {
    const practice = { ...course, id: 2, name: '专业实习', weeklyScheduled: false }
    const input = [first, { ...first, id: 3, courseId: 2 }]
    expect(completeCoursePlacements(input, [course, practice]).map(item => item.courseId)).toEqual([1, 1])
    expect(input).toHaveLength(2)
  })
  it('completes missing classes without mutating saved entries or copying legacy location', () => {
    const input = [{ ...first }]
    const result = completeCoursePlacements(input, [course])
    expect(result).toHaveLength(2)
    expect(result[1]).toMatchObject({ courseId: 1, className: 'B', day: '周一', startUnit: 1, span: 2 })
    expect(result[1]).not.toHaveProperty('roomName')
    expect(input).toEqual([first])
    expect(new Set(result.map(item => item.id)).size).toBe(2)
  })
  it('does not merge distinct courses with the same name', () => {
    expect(completeCoursePlacements([first], [course, { ...course, id: 2 }])).toHaveLength(2)
  })
  it('rejects inconsistent times rather than choosing one', () => {
    expect(() => completeCoursePlacements([first, { ...first, id: 2, className: 'B', startUnit: 3 }], [course]))
      .toThrow('安排不一致')
  })
  it('is idempotent and leaves empty timetables empty', () => {
    const result = completeCoursePlacements([first], [course])
    expect(completeCoursePlacements(result, [course])).toEqual(result)
    expect(completeCoursePlacements([], [course])).toEqual([])
  })
  it('keeps unlocked public and imported task cards in the pool after save completion', () => {
    for (const imported of [{ ...course, publicCourse: true }, { ...course, importedCourse: true, taskScheduled: true }]) {
      const unlocked = { ...imported, importPositionLocked: false, lessonCount: 2, publicDay: 1, publicStartUnit: 3 }
      expect(completeCoursePlacements([], [unlocked])).toEqual([])
      expect(completeCoursePlacements([first], [unlocked])).toHaveLength(2)
    }
  })
  it('restores a locked task position and refuses changed geometry or source span', () => {
    const task = { ...course, importedCourse: true, taskScheduled: true, importPositionLocked: true, lessonCount: 2, publicDay: 1, publicStartUnit: 3 }
    expect(completeCoursePlacements([], [task])).toHaveLength(2)
    expect(() => completeCoursePlacements([first], [task])).toThrow('位置已锁定')
    expect(() => completeCoursePlacements([{ ...first, span: 1 }], [{ ...task, importPositionLocked: false }])).toThrow('节数须保持来源安排')
  })
  it('recognizes independent disjoint task weeks without altering ordinary weekly occupancy', () => {
    const task = { ...course, taskScheduled: true, weeks: '1-8周' }
    expect(disjointPublicWeeks(task, { ...task, id: 2, weeks: '9-16周' })).toBe(true)
    expect(disjointPublicWeeks(task, { ...task, id: 2, taskScheduled: false, weeks: '9-16周' })).toBe(false)
  })
})
