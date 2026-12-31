import { test, expect, type Page } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'

const semester = '2027-2028-1'
const classNames = ['计算机256', '计算机257']

async function setup(page: Page, overlap = true, sameTeacher = false) {
  const rules = { periodCounts: { morning: 5, afternoon: 4, evening: 3 }, allowCourseOverlap: overlap, allowCrossPeriod: false, version: 40 }
  const courses: Course[] = [
    { id: 100, name: '毛泽东思想和中国特色社会主义理论体系概论', teacher: '示甲丁', classGroup: classNames.join(';'), weeks: '1-16周', duration: 48, lessonCount: 3, publicCourse: true, importedCourse: true, publicDay: 1, publicStartUnit: 6, importPositionLocked: true },
    { id: 101, name: 'UI 与交互设计', teacher: sameTeacher ? '示甲丁' : '演壬己', classGroup: classNames.join(';'), weeks: '1-16周', duration: 32, lessonCount: 2, taskScheduled: true, importedCourse: true, taskTimeText: '星期二第6-7节{1-16周}', importPositionLocked: false },
  ]
  let placements: Placement[] = classNames.map((className, i) => ({ id: 1000 + i, courseId: 100, className, day: '周一', startUnit: 6, span: 3 }))
  const writes: Array<{ path: string; body: unknown }> = []
  const errors: string[] = []
  page.on('pageerror', error => { errors.push(error.message); console.log('public/task fixture page error:', error.message) })
  await page.addInitScript(({ semester }) => {
    localStorage.setItem('icss_access_token', 'public-task-overlap-fixture')
    localStorage.setItem('schedule-semester-selection', semester)
  }, { semester })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) { await route.continue(); return }
    const method = route.request().method()
    let data: unknown = null
    if (method !== 'GET') writes.push({ path, body: route.request().postDataJSON() })
    if (path === '/api/auth/me') data = { userId: 1, username: 'overlap-test', roles: ['ADMIN'] }
    else if (path === '/api/semesters') data = { version: 0, currentSemesterCode: semester, semesters: [
      { id: 245, code: semester, name: '2027-2028 学年第一学期', startDate: '2027-09-01', endDate: '2028-01-31', needsSchedule: true, hidden: false, hasSavedSchedule: true },
    ] }
    else if (path === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    else if (path === '/api/schedules/save') {
      const body = route.request().postDataJSON() as { placements: Placement[] }
      placements = structuredClone(body.placements)
    } else if (path === '/api/schedules/drafts/participation-preview') data = { version: 'overlap-participation', courses: [] }
    else if (path === '/api/schedules') data = { placements, rules, publicClassNames: classNames, supportedConstraints: ['不改动已排专业课'] }
    else if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'public-task-overlap' }
    else if (path === '/api/system/settings') data = rules
    else if (path === '/api/public-courses') data = { id: 8, fileName: '公共课.xls', courseCount: 1, classCount: 2, classNames, occupiedUnits: 6, createdAt: '' }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return { writes, errors }
}

async function drop(page: Page) {
  const transfer = await page.evaluateHandle(() => new DataTransfer())
  await page.locator('.course-card').filter({ hasText: 'UI 与交互设计' }).dispatchEvent('dragstart', { dataTransfer: transfer })
  const cell = page.locator('.schedule-table tbody > tr').nth(5).locator('td').nth(1)
  await cell.dispatchEvent('drop', { dataTransfer: transfer })
}

for (const className of classNames) {
  test(`${className} can overlap a public course, save, reload and export with red conflict display`, async ({ page }, info) => {
    const state = await setup(page)
    await page.locator('.toolbar-left .el-select').click()
    await page.getByRole('option', { name: className, exact: true }).click()
    await drop(page)
    await expect(page.locator('.placed.imported-professional-card').filter({ hasText: 'UI 与交互设计' })).toHaveCount(2)
    await expect(page.locator('.placed.public-course-card.overlap-part')).toHaveCount(2)
    await expect(page.locator('.placed.public-course-card.overlap-part').first()).toHaveCSS('background-color', 'rgb(254, 242, 242)')
    await page.getByRole('button', { name: '保存修改', exact: true }).click()
    await expect.poll(() => state.writes.filter(write => write.path === '/api/schedules/save').length).toBe(1)
    const saved = state.writes.find(write => write.path === '/api/schedules/save')!.body as { placements: Placement[] }
    expect(saved.placements.filter(p => p.courseId === 100).every(p => p.day === '周一' && p.startUnit === 6 && p.span === 3)).toBe(true)
    expect(saved.placements.filter(p => p.courseId === 101)).toHaveLength(2)
    await page.reload()
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await expect(page.locator('.placed.imported-professional-card')).toHaveCount(2)
    await page.screenshot({ path: info.outputPath('public-task-overlap.png'), fullPage: true })
    await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
    await page.locator('.export-page .el-select').click()
    await page.getByRole('option', { name: className, exact: true }).click()
    await expect(page.locator('.pdf-grid')).toContainText('UI 与交互设计')
    await expect(page.locator('.pdf-grid td.conflict').first()).toBeVisible()
    expect(state.errors).toEqual([])
  })
}

test('overlap disabled still rejects a task dropped on public occupancy', async ({ page }) => {
  const state = await setup(page, false)
  await drop(page)
  await expect(page.getByText('计算机256 班级时间冲突，无法放置', { exact: true })).toBeVisible()
  await expect(page.locator('.placed.imported-professional-card')).toHaveCount(0)
  expect(state.writes).toEqual([])
  expect(state.errors).toEqual([])
})

test('overlap enabled still rejects the same teacher and keeps public courses locked', async ({ page }) => {
  const state = await setup(page, true, true)
  await drop(page)
  await expect(page.getByText('教师时间冲突，无法放置', { exact: true })).toBeVisible()
  await expect(page.locator('.placed.imported-professional-card')).toHaveCount(0)
  await page.locator('.placed.public-course-card').dblclick()
  await expect(page.locator('.placed.public-course-card')).toHaveCount(1)
  expect(state.writes).toEqual([])
  expect(state.errors).toEqual([])
})
