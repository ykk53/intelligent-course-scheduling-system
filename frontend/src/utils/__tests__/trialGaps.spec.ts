import { it, expect } from 'vitest'
import { trialGaps } from '../trialGaps'

const policy = { facts: ['上午 5 节，下午 4 节，晚上 3 节'], periods: 12, version: 1, courses: {} }
const pos = (courseId: number, startUnit: number, span = 1, className = '一班') => ({
  courseId,
  startUnit,
  span,
  className,
  day: '周一' as const,
})
it('counts each class separately and keeps all courses at both boundaries', () => {
  const rows = [pos(1, 1, 2), pos(2, 4, 2), pos(3, 4), pos(1, 1, 2, '二班'), pos(4, 5, 1, '二班')]
  expect(trialGaps(rows, policy, 3)).toEqual([
    { className: '一班', day: '周一', start: 3, end: 3, before: [1], after: [2, 3] },
    { className: '二班', day: '周一', start: 3, end: 4, before: [1], after: [4] },
  ])
})
it('does not bridge lunch, evening breaks or different days', () => {
  expect(trialGaps([pos(1, 2), pos(2, 7), pos(3, 10), pos(4, 12)], policy, 1)).toEqual([
    { className: '一班', day: '周一', start: 11, end: 11, before: [3], after: [4] },
  ])
})
it('hides unverified gap details for missing or mismatched snapshots', () => {
  const rows = [pos(1, 1), pos(2, 3)]
  expect(trialGaps(rows, undefined, 1)).toBeUndefined()
  expect(trialGaps(rows, policy, 2)).toBeUndefined()
  expect(trialGaps(rows, { ...policy, periods: 10 }, 1)).toBeUndefined()
})
