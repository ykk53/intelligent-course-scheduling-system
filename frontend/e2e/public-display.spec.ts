import fs from 'node:fs/promises'
import { test, expect, type Page, type TestInfo } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'

const rules = { periodCounts: { morning: 5, afternoon: 4, evening: 3 }, allowCourseOverlap: true, allowCrossPeriod: true, version: 2 }
const classes = ['演示电子291', '演示电子292']
const rows: Course[] = [
  { id: 101, name: '模拟公共课', teacher: '测甲丁', classGroup: classes.join(';'), classGroups: classes, weeks: '6-8,16周', duration: 12, lessonCount: 3, publicCourse: true, publicDay: 2, publicStartUnit: 10, location: '演示教学楼A103' },
  { id: 102, name: '模拟公共课', teacher: '测甲丁', classGroup: classes.join(';'), classGroups: classes, weeks: '9-15周', duration: 21, lessonCount: 3, publicCourse: true, publicDay: 2, publicStartUnit: 10, location: '线上' },
  { id: 103, name: '模拟通识课', teacher: '测甲乙', classGroup: '演示电子291', weeks: '1-16周', duration: 48, lessonCount: 3, publicCourse: true, publicDay: 2, publicStartUnit: 6 },
  { id: 104, name: '模拟语言课', teacher: '测甲戊', classGroup: classes.join(';'), weeks: '1-16周', duration: 32, lessonCount: 2, publicCourse: true, publicDay: 2, publicStartUnit: 4 },
  { id: 105, name: '模拟通识课', teacher: '测甲乙', classGroup: '演示电子292', weeks: '1-16周', duration: 48, lessonCount: 3, publicCourse: true, publicDay: 1, publicStartUnit: 3 },
]

async function setup(page: Page, options: { mixed?: boolean; intersectingWeeks?: boolean; partialRanges?: boolean } = {}) {
  const courses = structuredClone(rows)
  if (options.intersectingWeeks) courses[1]!.weeks = '8-15周'
  if (options.partialRanges) courses[0]!.publicStartUnit = 9
  if (options.mixed) courses.push(
    { id: 106, name: '普通课程甲', teacher: '教师甲', classGroup: classes.join(';'), duration: 32, lessonCount: 2 },
    { id: 107, name: '普通课程乙', teacher: '教师乙', classGroup: classes.join(';'), duration: 32, lessonCount: 2 },
  )
  const placements: Placement[] = courses.flatMap(course => (course.classGroups || course.classGroup.split(';')).map((className, index) => ({
    id: course.id * 10 + index, courseId: course.id, className,
    day: course.publicDay === 1 ? '周一' : '周二', startUnit: course.publicStartUnit || 1, span: course.lessonCount!, roomName: course.location,
  })))
  const writes: string[] = []
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'public-display-test')
    localStorage.setItem('schedule-semester-selection', '2027-2028-1')
  })
  await page.route('**/api/**', async route => {
    const { pathname } = new URL(route.request().url())
    if (!pathname.startsWith('/api/')) { await route.continue(); return }
    if (route.request().method() !== 'GET') writes.push(pathname)
    let data: unknown = null
    if (pathname === '/api/auth/me') data = { userId: 1, username: 'display-test', roles: ['ADMIN'] }
    else if (pathname === '/api/semesters') data = { version: 0, currentSemesterCode: '2027-2028-1', semesters: [
      { id: 1, code: '2027-2028-1', name: '2027-2028 学年第一学期', startDate: '2027-09-01', endDate: '2028-01-31', needsSchedule: true, hidden: false, hasSavedSchedule: true },
    ] }
    else if (pathname === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    else if (pathname === '/api/schedules') data = { placements, rules, publicClassNames: classes, supportedConstraints: [] }
    else if (pathname === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'display-fixture' }
    else if (pathname === '/api/system/settings') data = rules
    else if (pathname === '/api/public-courses') data = { id: 1, fileName: '公共课.xls', courseCount: rows.length, classCount: 2, classNames: classes, occupiedUnits: 23, createdAt: '' }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.addStyleTag({ content: '*,*::before,*::after { animation: none !important; transition: none !important; }' })
  return { errors, writes }
}

async function selectClass(page: Page, name: string) {
  await page.locator('.toolbar-left .el-select').click()
  await page.getByRole('option', { name, exact: true }).click()
}

async function geometry(page: Page, info: TestInfo) {
  const boxes = await page.locator('.placed').evaluateAll(cards => cards.map(card => {
    const rect = card.getBoundingClientRect(), cell = card.parentElement!.getBoundingClientRect()
    const table = card.closest('table')!.getBoundingClientRect()
    return { text: card.textContent, top: rect.top, bottom: rect.bottom, cellTop: cell.top, cellBottom: cell.bottom, tableBottom: table.bottom }
  }))
  await fs.writeFile(info.outputPath('card-bounds.json'), JSON.stringify(boxes, null, 2))
  await page.locator('.placed').last().scrollIntoViewIfNeeded()
  await page.screenshot({ path: info.outputPath('timetable.png'), fullPage: true })
  return boxes
}

for (const name of classes) {
  test(`${name} disjoint public weeks share one three-period cell without overflow`, async ({ page }, info) => {
    const state = await setup(page)
    await selectClass(page, name)
    const boxes = await geometry(page, info)
    const cards = page.locator('.placed.public-course-card').filter({ hasText: '模拟公共课' })
    await expect(cards).toHaveCount(2)
    await expect(cards.first().locator('..')).toHaveAttribute('rowspan', '3')
    await expect(cards.first()).toContainText('6-8周，16周')
    await expect(cards.last()).toContainText('9-15周')
    await expect(page.locator('.overlap-part')).toHaveCount(0)
    for (const box of boxes) {
      expect(box.top).toBeGreaterThanOrEqual(box.cellTop)
      expect(box.bottom).toBeLessThanOrEqual(box.cellBottom + 1)
      expect(box.bottom).toBeLessThanOrEqual(box.tableBottom + 1)
    }
    const first = await cards.first().boundingBox(), second = await cards.last().boundingBox()
    expect(first!.y + first!.height).toBeLessThanOrEqual(second!.y)
    await cards.first().dblclick()
    await expect(cards).toHaveCount(2)
    expect(state.errors).toEqual([]); expect(state.writes).toEqual([])
  })

  test(`${name} green public cards stay inside split cells when other courses overlap that day`, async ({ page }, info) => {
    const state = await setup(page, { mixed: true })
    await selectClass(page, name)
    const boxes = await geometry(page, info)
    await expect(page.locator('.placed.overlap-part')).toHaveCount(4)
    const cards = page.locator('.placed.public-course-card').filter({ hasText: '模拟公共课' })
    await expect(cards).toHaveCount(6)
    await expect(cards.locator('..').first()).toHaveAttribute('rowspan', '1')
    for (const box of boxes) expect(box.bottom).toBeLessThanOrEqual(box.cellBottom + 1)
    expect(state.errors).toEqual([]); expect(state.writes).toEqual([])
  })
}

test('intersecting public weeks retain red per-period conflict display', async ({ page }, info) => {
  const state = await setup(page, { intersectingWeeks: true })
  const boxes = await geometry(page, info)
  const red = page.locator('.placed.public-course-card.overlap-part')
  await expect(red).toHaveCount(6)
  await expect(red.first()).toHaveCSS('background-color', 'rgb(254, 242, 242)')
  for (const box of boxes) expect(box.bottom).toBeLessThanOrEqual(box.cellBottom + 1)
  expect(state.errors).toEqual([]); expect(state.writes).toEqual([])
})

test('different public intervals remain aligned to the right periods without green card overflow', async ({ page }, info) => {
  const state = await setup(page, { partialRanges: true })
  const boxes = await geometry(page, info)
  const units = page.locator('.schedule-table tbody > tr')
  await expect(units.nth(8).locator('.placed').filter({ hasText: '模拟公共课' })).toHaveCount(1)
  await expect(units.nth(9).locator('.placed').filter({ hasText: '模拟公共课' })).toHaveCount(2)
  await expect(units.nth(10).locator('.placed').filter({ hasText: '模拟公共课' })).toHaveCount(2)
  await expect(units.nth(11).locator('.placed').filter({ hasText: '模拟公共课' })).toHaveCount(1)
  await expect(page.locator('.overlap-part')).toHaveCount(0)
  for (const box of boxes) expect(box.bottom).toBeLessThanOrEqual(box.cellBottom + 1)
  expect(state.errors).toEqual([]); expect(state.writes).toEqual([])
})

test('reload and export retain the two public week ranges without false red conflicts', async ({ page }, info) => {
  const state = await setup(page)
  await selectClass(page, '演示电子292')
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await selectClass(page, '演示电子292')
  await expect(page.locator('.placed').filter({ hasText: '模拟公共课' })).toHaveCount(2)
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await page.locator('.export-page .el-select').click()
  await page.getByRole('option', { name: '演示电子292', exact: true }).click()
  const paper = page.locator('.pdf-grid')
  await expect(paper).toContainText('模拟公共课')
  await expect(paper).toContainText('6-8,16周')
  await expect(paper).toContainText('9-15周')
  await expect(paper.locator('td.conflict')).toHaveCount(0)
  await page.screenshot({ path: info.outputPath('export.png'), fullPage: true })
  expect(state.errors).toEqual([]); expect(state.writes).toEqual([])
})
