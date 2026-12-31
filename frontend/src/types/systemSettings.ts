export interface PeriodCounts {
  morning: number
  afternoon: number
  evening: number
}

export type PeriodKey = keyof PeriodCounts

export interface ScheduleRules {
  periodCounts: PeriodCounts
  allowCourseOverlap: boolean
  allowCrossPeriod: boolean
  version: number
  /** Absent on historical snapshots and older servers. */
  solveTimeLimitMinutes?: number | null
}

export interface TimetablePeriod { label: string; start: number; end: number }
export interface PeriodGroup { label: string; periods: TimetablePeriod[] }
