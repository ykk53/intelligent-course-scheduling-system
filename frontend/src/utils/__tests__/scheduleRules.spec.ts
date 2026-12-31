import { describe, expect, it } from 'vitest'
import { defaultScheduleRules, isLegalStart, legacyScheduleRules, periodGroups, totalPeriods } from '../scheduleRules'

describe('schedule rules', () => {
  it.each([[1, 2, true], [4, 2, false], [5, 4, true], [8, 2, false], [9, 4, true], [12, 2, false], [0, 1, false], [1, 0, false], [1.5, 2, false]])('start %s span %s is legal: %s', (start, span, expected) => {
    expect(isLegalStart(defaultScheduleRules(), start, span)).toBe(expected)
  })
  it('allows crossings while retaining the daily limit', () => {
    const rules = { ...defaultScheduleRules(), allowCrossPeriod: true }
    expect(isLegalStart(rules, 4, 2)).toBe(true)
    expect(isLegalStart(rules, 12, 2)).toBe(false)
  })
  it('covers all eighteen periods exactly once and respects segment boundaries', () => {
    const rules = { ...defaultScheduleRules(), periodCounts: { morning: 6, afternoon: 6, evening: 6 } }
    const groups = periodGroups(rules)
    const units = groups.flatMap(group => group.periods.flatMap(period => Array.from({ length: period.end - period.start + 1 }, (_, i) => period.start + i)))
    expect(units).toEqual(Array.from({ length: 18 }, (_, i) => i + 1))
    expect(groups.map(group => group.periods[0]?.start)).toEqual([1, 7, 13])
    expect(totalPeriods(rules)).toBe(18)
    expect(isLegalStart(rules, 18, 1)).toBe(true)
    expect(isLegalStart(rules, 18, 2)).toBe(false)
  })
  it('keeps the original historical print groups', () => {
    expect(periodGroups(legacyScheduleRules()).map(group => group.periods.map(period => [period.start, period.end])))
      .toEqual([[[1, 2], [3, 3], [4, 5]], [[6, 7], [8, 9]], [[10, 12]]])
  })
})
