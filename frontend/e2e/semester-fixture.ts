import type { Route } from '@playwright/test'
export function semesterFixture() {
  return { version: 0, currentSemesterCode: '2025-2026-2', semesters: [
    { id: 1, code: '2024-2025-2', name: '2024-2025 学年第二学期', startDate: '2025-02-01', endDate: '2025-07-31', needsSchedule: false, hidden: false, hasSavedSchedule: false },
    { id: 2, code: '2025-2026-1', name: '2025-2026 学年第一学期', startDate: '2025-09-01', endDate: '2026-01-31', needsSchedule: false, hidden: false, hasSavedSchedule: false },
    { id: 3, code: '2025-2026-2', name: '2025-2026 学年第二学期', startDate: '2026-02-01', endDate: '2026-07-31', needsSchedule: true, hidden: false, hasSavedSchedule: true },
  ] }
}
export function fulfillSemesterFixture(route: Route) {
  return route.fulfill({ json: { code: 0, message: 'success', data: semesterFixture() } })
}
