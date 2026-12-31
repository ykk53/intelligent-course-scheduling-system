import process from 'node:process'
import { expect, test } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'
import { fulfillSemesterFixture } from './semester-fixture'

test.use({ headless: true, channel: process.env.ICSS_E2E_BROWSER_CHANNEL })
const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const semester = '2025-2026-2'
async function setup(page: Page, option = '') {
  let courses: Course[] = [
    { id: 1, name: '删除目标', teachingClass: 'DEL01', teacher: '教师甲', classGroup: '甲班;乙班', classGroups: ['甲班', '乙班'], duration: 32, lessonCount: 2, semesterCode: semester },
    { id: 2, name: '保留课程', teacher: '教师乙', classGroup: '甲班', duration: 32, lessonCount: 2, semesterCode: semester },
  ]
  if (option === 'bound') courses.push({ ...courses[0]!, id: 3, teachingClass: 'DEL01A', experimental: true, lessonCount: 1 })
  let placements: Placement[] = option === 'saved' ? [{ id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 }] : []
  const selected: number[][] = []
  const errors: string[] = []
  let deleted = false
  page.on('pageerror', e => errors.push(e.message))
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'delete-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: [option === 'user' ? 'USER' : 'ADMIN'] }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/courses') {
      if (deleted && option === 'refresh') return route.fulfill({ json: { code: 5000, message: '刷新失败' } })
      data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    }
    if (path === '/api/schedules') data = { placements, rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: option === 'bound' && courses.some(c => c.id === 1) && courses.some(c => c.id === 3)
      ? [{ theoryCourseId: 1, labCourseId: 3, courseName: '删除目标', teachingClass: 'DEL01', teacher: '教师甲', classGroup: '甲班;乙班', theoryUnits: 2, labUnits: 1, totalUnits: 3, automatic: true, bound: true }] : [], version: 'binding-v1' }
    if (path === '/api/courses/delete-preview') {
      const body = route.request().postDataJSON() as { courseIds: number[] }
      data = { semesterCode: semester, courses: courses.filter(c => body.courseIds.includes(c.id)), version: 'delete-v1', savedPlacementCount: placements.length, lessonCount: 0, draftCount: 1 }
    }
    if (path === '/api/courses/delete') {
      const body = route.request().postDataJSON() as { courseIds: number[]; semesterCode: string; expectedVersion: string }
      selected.push(body.courseIds)
      expect(body.semesterCode).toBe(semester)
      expect(body.expectedVersion).toBe('delete-v1')
      if (option === 'network') return route.abort('failed')
      if (option === 'business') return route.fulfill({ json: { code: 4002, message: '课程或课表已变化，请重新打开删除确认' } })
      courses = courses.filter(c => !body.courseIds.includes(c.id))
      placements = placements.filter(p => !body.courseIds.includes(p.courseId))
      deleted = true
    }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return { selected, errors }
}
const detail = (p: Page) => p.getByRole('dialog', { name: '教学任务详情', exact: true })
const confirm = (p: Page) => p.getByRole('dialog', { name: '确认删除课程', exact: true })
async function open(p: Page, saved = false) {
  await p.locator(saved ? '.middle .placed' : '.left .course-card').filter({ hasText: '删除目标' }).click({ button: 'right' })
}
async function preview(p: Page) {
  await detail(p).getByRole('button', { name: '删除课程', exact: true }).click()
  await expect(confirm(p)).toBeVisible()
}
test('cancel/Escape never delete; confirmed pool deletion survives refresh', async ({ page }) => {
  const state = await setup(page)
  await open(page); await preview(page)
  await expect(confirm(page)).toContainText('甲班;乙班')
  await expect(confirm(page).getByRole('button', { name: '取消', exact: true })).toBeFocused()
  await page.keyboard.press('Escape')
  await expect(confirm(page)).toBeHidden()
  expect(state.selected).toEqual([])
  await preview(page)
  await confirm(page).getByRole('button', { name: '取消', exact: true }).click()
  expect(state.selected).toEqual([])
  await preview(page)
  await confirm(page).getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(detail(page)).toBeHidden()
  await expect(page.locator('.left .course-card')).toHaveCount(1)
  await page.reload()
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.left .course-card')).toHaveCount(1)
  await expect(page.locator('.left .course-card')).toContainText('保留课程')
  expect(state.selected).toEqual([[1]])
  expect(state.errors).toEqual([])
})
test('saved deletion removes placements and preserves other courses', async ({ page }) => {
  const state = await setup(page, 'saved')
  await open(page, true); await preview(page)
  await expect(confirm(page)).toContainText('1 条已保存位置')
  await confirm(page).getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await expect(page.locator('.left .course-card')).toHaveCount(1)
  expect(state.selected).toEqual([[1]])
})
for (const option of ['business', 'network']) test(`${option} failure keeps details and allows retry`, async ({ page }) => {
  const state = await setup(page, option)
  await open(page); await preview(page)
  await confirm(page).getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(confirm(page)).toBeHidden()
  await expect(detail(page)).toBeVisible()
  await expect(detail(page).getByRole('button', { name: '删除课程', exact: true })).toBeEnabled()
  await expect(page.getByText('课程已删除，相关排课数据已同步清理', { exact: true })).toHaveCount(0)
  await preview(page)
  expect(state.selected).toEqual([[1]])
  expect(state.errors).toEqual([])
})
test('refresh failure after deletion keeps the card removed and blocks editing', async ({ page }) => {
  await setup(page, 'refresh')
  await open(page); await preview(page)
  await confirm(page).getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(detail(page)).toBeHidden()
  await expect(page.getByRole('button', { name: '重新加载课程', exact: true })).toBeVisible()
  await expect(page.locator('.left .course-card').filter({ hasText: '删除目标' })).toHaveCount(0)
  await expect(page.locator('.toolbar')).toHaveAttribute('inert', '')
})
for (const both of [false, true]) test(`bound card requires explicit ${both ? 'both' : 'lab-only'} selection`, async ({ page }) => {
  const state = await setup(page, 'bound')
  await open(page)
  await expect(detail(page).getByRole('button', { name: '删除课程', exact: true })).toBeDisabled()
  await detail(page).getByRole('region', { name: '实验/实践教学任务', exact: true }).locator('.el-checkbox').click()
  await expect(detail(page).getByRole('checkbox', { name: '删除实验/实践教学任务', exact: true })).toBeChecked()
  if (both) await detail(page).getByRole('region', { name: '理论教学任务', exact: true }).locator('.el-checkbox').click()
  await preview(page)
  await expect(confirm(page).locator('.course-delete-list li')).toHaveCount(both ? 2 : 1)
  await confirm(page).getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(detail(page)).toBeHidden()
  await expect(page.locator('.left .course-card').filter({ hasText: '删除目标' })).toHaveCount(both ? 0 : 1)
  expect(state.selected).toEqual([both ? [1, 3] : [3]])
  expect(state.errors).toEqual([])
})
test('read-only users can inspect details without delete controls', async ({ page }) => {
  await setup(page, 'user'); await open(page)
  await expect(detail(page).getByRole('button', { name: '删除课程', exact: true })).toHaveCount(0)
})
