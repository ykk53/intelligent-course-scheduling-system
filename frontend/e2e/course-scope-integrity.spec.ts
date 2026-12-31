import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { Course } from '../src/types/domain'
import { fulfillSemesterFixture } from './semester-fixture'

const old: Course = { id: 1, name: '导入前的旧课程', teacher: '旧教师', classGroup: '甲班', duration: 32, lessonCount: 2 }
const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 1 }
async function setup(page: Page, options: { delayedInitial?: boolean; failRefresh?: boolean; count?: number } = {}) {
  const courses: Course[] = Array.from({ length: options.count || 107 }, (_, i) => ({
    id: 1001 + i, name: i === 0 || i >= 1002 ? '教育见习' : `新导入课程${i + 1}`,
    teacher: `教师${i}`, classGroup: '甲班', duration: 32, lessonCount: 2, weeklyScheduled: true,
  }))
  let release = () => {}, finish = () => {}
  const gate = new Promise<void>(resolve => { release = resolve })
  const finished = new Promise<void>(resolve => { finish = resolve })
  const state = { reads: 0, imports: 0, imported: false, failRefresh: !!options.failRefresh, release, finished }
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'scope-integrity-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/courses') {
      const first = ++state.reads === 1
      const source = state.imported ? courses : [old]
      const currentPage = Number(url.searchParams.get('page') || 1), size = Number(url.searchParams.get('pageSize') || 1000)
      if (first && options.delayedInitial) await gate
      if (!first && state.failRefresh) return route.fulfill({ json: { code: 5000, message: '完整课程暂不可用' } })
      data = { records: source.slice((currentPage - 1) * size, currentPage * size), total: source.length, page: currentPage, pageSize: size }
      await route.fulfill({ json: { code: 0, message: 'success', data } })
      if (first) finish()
      return
    }
    if (path === '/api/courses/import') {
      state.imports++; state.imported = true
      data = { semesterCode: '2025-2026-2', totalRows: courses.length, successRows: courses.length,
        previewCount: 100, previewCourses: courses.slice(0, 100) }
    }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: [], rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'binding' }
    if (path === '/api/schedules/exclusions') data = { version: 'scope', courses: courses.map(c => ({
      courseId: c.id, courseName: c.name, courseCode: null, teacher: c.teacher, classGroup: c.classGroup,
      teachingClass: null, automatic: false, excluded: false,
    })) }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await expect.poll(() => state.reads).toBe(1)
  return state
}
async function importFile(page: Page) {
  await page.locator('input[type="file"]').setInputFiles({ name: 'tasks.xlsx', mimeType: 'application/octet-stream', buffer: Buffer.from('fixture') })
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
}

test('an initial course request returning after reimport cannot replace the new imported list', async ({ page }) => {
  const state = await setup(page, { delayedInitial: true })
  try {
    await importFile(page)
    await expect(page.getByText('已解析 107 门课程', { exact: true })).toBeVisible()
    await expect(page.getByText('教育见习', { exact: true })).toBeVisible()
    state.release(); await state.finished
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(page.getByText('已解析 107 门课程', { exact: true })).toBeVisible()
    await expect(page.getByText('导入前的旧课程', { exact: true })).toBeHidden()
  } finally { state.release() }
})

test('a hundred-row import preview cannot enter scheduling until full course refresh succeeds', async ({ page }) => {
  const state = await setup(page, { failRefresh: true })
  await importFile(page)
  await expect(page.locator('.preview-card .el-alert')).toContainText('完整课程暂不可用')
  const next = page.getByRole('button', { name: '下一步：智能排课', exact: true })
  await expect(next).toBeDisabled()
  state.failRefresh = false
  await page.getByRole('button', { name: '重新加载课程', exact: true }).click()
  await expect(page.getByText('已解析 107 门课程', { exact: true })).toBeVisible()
  await expect(next).toBeEnabled()
  expect(state.imports).toBe(1)
})

test('reimport over a thousand courses preserves all name matches in the pool and exclusion window', async ({ page }) => {
  await setup(page, { count: 1005 })
  await importFile(page)
  await expect(page.getByText('已解析 1005 门课程', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('textbox', { name: '搜索待排课程' }).fill('教育')
  await expect(page.locator('.left .course-card')).toHaveCount(4)
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.locator('.setting-section').filter({ hasText: '5. 不参与排课的课程' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const left = page.getByRole('dialog', { name: '不参与排课的课程', exact: true }).locator('.el-transfer-panel').first()
  await expect(left.locator('.el-transfer-panel__item')).toHaveCount(1005)
  for (const keyword of ['教育', '见习', '教育见习']) {
    await left.getByPlaceholder('搜索课程代码、名称、教学班或教师').fill(keyword)
    await expect(left.locator('.el-transfer-panel__item:visible')).toHaveCount(4)
  }
})
