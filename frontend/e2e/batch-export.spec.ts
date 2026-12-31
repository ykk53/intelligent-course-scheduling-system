import { test, expect, type Page } from '@playwright/test'
import { fulfillSemesterFixture } from './semester-fixture'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const courses = [
  { id: 1, name: '高等数学', teacher: '张老师', classGroup: '甲班', duration: 32, lessonCount: 2 },
  { id: 2, name: '大学英语', teacher: '李老师', classGroup: '乙班', duration: 32, lessonCount: 2 },
  { id: 3, name: '程序设计', teacher: '王老师', classGroup: '丙班', duration: 32, lessonCount: 2 },
]
const placements = [
  { id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 },
  { id: 2, courseId: 2, className: '乙班', day: '周二', startUnit: 3, span: 2 },
  { id: 3, courseId: 3, className: '丙班', day: '周三', startUnit: 5, span: 2 },
]

async function setup(page: Page) {
  await page.context().addInitScript(() => {
    window.print = () => {}
  })
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'batch-export-token')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    if (!path.startsWith('/api/')) { await route.continue(); return }
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'batch-export', roles: ['ADMIN'] }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    if (path === '/api/schedules') data = { placements, rules, sourceTaskId: '91', publicClassNames: [], supportedConstraints: [] }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'fixture' }
    if (path === '/api/schedules/drafts/participation-preview') data = { version: 'fixture', courses: [] }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
}

async function enterExport(page: Page) {
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.locator('.export-page')).toBeVisible()
}

function paperBreak(popup: Page, index: number) {
  return popup.locator('.paper').nth(index).evaluate(element => (element as HTMLElement).style.breakAfter)
}

test('batch export prints every scheduled class in one job with page breaks', async ({ page }) => {
  await setup(page)
  await enterExport(page)
  await expect(page.getByRole('button', { name: /批量生成 PDF/u })).toContainText('3 个班')

  const [popup] = await Promise.all([
    page.waitForEvent('popup'),
    page.getByRole('button', { name: /批量生成 PDF/u }).click(),
  ])
  await expect.poll(() => popup.locator('.paper').count()).toBe(3)
  await expect(popup.locator('.paper')).toHaveText([/甲班/u, /乙班/u, /丙班/u])
  expect(await paperBreak(popup, 0)).toBe('page')
  expect(await paperBreak(popup, 1)).toBe('page')
  expect(await paperBreak(popup, 2)).toBe('auto')
  await expect(page.getByText(/已生成 3 个班级的课表/u)).toBeVisible()
  await popup.close()
})

test('single export still prints only the visible class after a batch render', async ({ page }) => {
  await setup(page)
  await enterExport(page)

  const [batch] = await Promise.all([
    page.waitForEvent('popup'),
    page.getByRole('button', { name: /批量生成 PDF/u }).click(),
  ])
  await expect.poll(() => batch.locator('.paper').count()).toBe(3)
  await batch.close()
  await expect(page.getByText(/已生成 3 个班级的课表/u)).toBeVisible()

  const [single] = await Promise.all([
    page.waitForEvent('popup'),
    page.getByRole('button', { name: '生成标准格式 PDF', exact: true }).click(),
  ])
  await expect.poll(() => single.locator('.paper').count()).toBe(1)
  await expect(single.locator('.paper').first()).toContainText('甲班')
  await single.close()
})
