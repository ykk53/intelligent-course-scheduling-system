import type { PeriodGroup, ScheduleRules } from '@/types/systemSettings'

export function defaultScheduleRules(): ScheduleRules {
  return { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 0, solveTimeLimitMinutes: 2 }
}

export function legacyScheduleRules(): ScheduleRules {
  return { periodCounts: { morning: 5, afternoon: 4, evening: 3 }, allowCourseOverlap: false, allowCrossPeriod: true, version: -1 }
}

export function totalPeriods(rules: ScheduleRules): number {
  const { morning, afternoon, evening } = rules.periodCounts
  return morning + afternoon + evening
}

export function isLegalStart(rules: ScheduleRules, start: number, span: number): boolean {
  const end = start + span - 1
  if (!Number.isInteger(start) || !Number.isInteger(span) || start < 1 || span < 1 || end > totalPeriods(rules)) return false
  if (rules.allowCrossPeriod) return true
  const { morning, afternoon } = rules.periodCounts
  const part = (period: number) => period <= morning ? 0 : period <= morning + afternoon ? 1 : 2
  return part(start) === part(end)
}

export function periodGroups(rules: ScheduleRules): PeriodGroup[] {
  if (rules.version < 0) return [
    { label: '上午', periods: [{ label: '第一二节', start: 1, end: 2 }, { label: '第三节', start: 3, end: 3 }, { label: '第四五节', start: 4, end: 5 }] },
    { label: '下午', periods: [{ label: '第六七节', start: 6, end: 7 }, { label: '第八九节', start: 8, end: 9 }] },
    { label: '晚上', periods: [{ label: '第十十一十二节', start: 10, end: 12 }] },
  ]
  let start = 1
  return (['morning', 'afternoon', 'evening'] as const).map((key, index) => {
    const end = start + rules.periodCounts[key] - 1
    const periods = []
    while (start <= end) {
      const last = Math.min(start + 1, end)
      periods.push({ label: start === last ? `第${start}节` : `第${start}–${last}节`, start, end: last })
      start = last + 1
    }
    return { label: ['上午', '下午', '晚上'][index] || '', periods }
  })
}
