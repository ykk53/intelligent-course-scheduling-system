import { describe, expect, it } from 'vitest'
import type { TheoryLabBinding } from '@/api/services/schedule.service'
import { bindingCourseIds, bindingDrop, isBindingLegalStart, validateBindingPlacements } from '../theoryLabPlacements'
import { defaultScheduleRules } from '../scheduleRules'

const pair: TheoryLabBinding = { theoryCourseId: 1, labCourseId: 2, courseName: 'GIS', teachingClass: 'GIS-01',
  teacher: '教师甲', classGroup: '甲班', theoryUnits: 2, labUnits: 1, totalUnits: 3, automatic: true, bound: true }
const rules = { ...defaultScheduleRules(), allowCrossPeriod: true, allowCourseOverlap: true }

describe('bound theory and lab placements', () => {
  it('moves either card with theory first, preserving the dragged card anchor', () => {
    expect(bindingDrop(1, 2, 2, [pair])).toEqual([{ courseId: 1, startUnit: 2, span: 2 }, { courseId: 2, startUnit: 4, span: 1 }])
    expect(bindingDrop(2, 4, 1, [pair])).toEqual(bindingDrop(1, 2, 2, [pair]))
    expect(bindingCourseIds(2, [pair])).toEqual([1, 2])
  })
  it('keeps over-three independent until manually bound', () => {
    const optional = { ...pair, automatic: false, bound: false, labUnits: 2, totalUnits: 4 }
    expect(bindingDrop(2, 6, 2, [optional])).toEqual([{ courseId: 2, startUnit: 6, span: 2 }])
    expect(bindingCourseIds(1, [optional])).toEqual([1])
    expect(bindingDrop(2, 7, 2, [{ ...optional, bound: true }])).toEqual([
      { courseId: 1, startUnit: 5, span: 2 }, { courseId: 2, startUnit: 7, span: 2 }])
  })
  it.each([[1, 1], [2, 1], [1, 2]])('keeps an explicitly separated %i+%i pair independent', (theoryUnits, labUnits) => {
    const separate = { ...pair, automatic: false, bound: false, theoryUnits, labUnits, totalUnits: theoryUnits + labUnits }
    expect(bindingCourseIds(1, [separate])).toEqual([1])
    expect(bindingCourseIds(2, [separate])).toEqual([2])
    expect(bindingDrop(2, 6, labUnits, [separate])).toEqual([{ courseId: 2, startUnit: 6, span: labUnits }])
    expect(() => validateBindingPlacements([{ id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: theoryUnits }], [separate], rules)).not.toThrow()
    expect(bindingCourseIds(2, [{ ...separate, bound: true }])).toEqual([1, 2])
  })
  it('rejects both boundaries and overflow even when cross-period and overlap are enabled', () => {
    expect(isBindingLegalStart(rules, 3, 3)).toBe(false)
    expect(isBindingLegalStart(rules, 7, 3)).toBe(false)
    expect(isBindingLegalStart(rules, 11, 3)).toBe(false)
    expect(isBindingLegalStart(rules, 0, 3)).toBe(false)
    expect(isBindingLegalStart(rules, 2, 3)).toBe(true)
    expect(isBindingLegalStart(rules, 6, 3)).toBe(true)
  })
  it('follows dynamic part lengths', () => {
    const custom = { ...rules, periodCounts: { morning: 1, afternoon: 2, evening: 6 } }
    expect(isBindingLegalStart(custom, 2, 3)).toBe(false)
    expect(isBindingLegalStart(custom, 4, 6)).toBe(true)
  })
  const theory = { id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 }
  const lab = { id: 2, courseId: 2, className: '甲班', day: '周一', startUnit: 3, span: 1 }
  it('accepts complete valid pairs and the empty pool', () => {
    expect(() => validateBindingPlacements([theory, lab], [pair], rules)).not.toThrow()
    expect(() => validateBindingPlacements([], [pair], rules)).not.toThrow()
  })
  it.each([
    [theory], [lab], [theory, { ...lab, day: '周二' }], [theory, { ...lab, startUnit: 4 }],
    [{ ...theory, startUnit: 2 }, { ...lab, startUnit: 1 }], [{ ...theory, span: 1 }, { ...lab, startUnit: 2 }],
    [{ ...theory, startUnit: 3 }, { ...lab, startUnit: 5 }],
  ])('rejects split, reversed, changed-duration or cross-part placements %j', (...placements) => {
    expect(() => validateBindingPlacements(placements, [pair], rules)).toThrow('理论在前、实验在后')
  })
  it('manual save permits separated complete pairs while keeping duration and pool grouping intact', () => {
    for (const separated of [
      [theory, { ...lab, day: '周二', startUnit: 6 }],
      [theory, { ...lab, startUnit: 8 }],
      [{ ...theory, startUnit: 3 }, { ...lab, startUnit: 1 }],
    ]) {
      expect(() => validateBindingPlacements(separated, [pair], rules, false)).not.toThrow()
      expect(() => validateBindingPlacements(separated, [pair], rules)).toThrow()
    }
    expect(() => validateBindingPlacements([theory], [pair], rules, false)).toThrow('整组')
    expect(() => validateBindingPlacements([{ ...theory, span: 1 }, lab], [pair], rules, false)).toThrow('原节数')
  })
})
