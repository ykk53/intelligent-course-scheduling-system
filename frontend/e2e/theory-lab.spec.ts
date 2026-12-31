import { fulfillSemesterFixture } from './semester-fixture'
import process from 'node:process'
import { test, expect } from '@playwright/test'
import type { Page, JSHandle } from '@playwright/test'
import type { Placement, Course } from '../src/types/domain'
import type { TheoryLabBinding } from '../src/api/services/schedule.service'

test.use({ headless: true, channel: process.env.ICSS_E2E_BROWSER_CHANNEL, viewport: { width: 1440, height: 1100 } })

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: true, version: 2 }
const courses: Course[] = [
  { id: 1, name: 'GIS基础', teacher: '教师甲', classGroup: '甲班;乙班', duration: 32, lessonCount: 2, teachingClass: 'GIS-01', experimental: false },
  { id: 2, name: 'GIS基础', teacher: '教师甲', classGroup: '甲班;乙班', duration: 16, lessonCount: 1, teachingClass: 'GIS-01A', experimental: true },
  { id: 3, name: '遥感分析', teacher: '教师乙', classGroup: '甲班', duration: 32, lessonCount: 2, teachingClass: 'RS-01', experimental: false },
  { id: 4, name: '遥感分析', teacher: '教师乙', classGroup: '甲班', duration: 32, lessonCount: 2, teachingClass: 'RS-01A', experimental: true },
  { id: 5, name: '乙班占位课', teacher: '教师丙', classGroup: '乙班', duration: 16, lessonCount: 1 },
]
const bindings: TheoryLabBinding[] = [
  { theoryCourseId: 1, labCourseId: 2, courseName: 'GIS基础', teachingClass: 'GIS-01', teacher: '教师甲', classGroup: '甲班;乙班', roomName: '实验楼101', theoryUnits: 2, labUnits: 1, totalUnits: 3, automatic: true, bound: true },
  { theoryCourseId: 3, labCourseId: 4, courseName: '遥感分析', teachingClass: 'RS-01', teacher: '教师乙', classGroup: '甲班', theoryUnits: 2, labUnits: 2, totalUnits: 4, automatic: false, bound: false },
]

async function setup(page: Page, initial: Placement[] = [], rejectBinding = false,
  fixtureCourses: Course[] = courses, fixtureBindings: TheoryLabBinding[] = bindings) {
  let saved = structuredClone(initial)
  let pairs = structuredClone(fixtureBindings)
  const writes: { path: string; body: Record<string, unknown> }[] = []
  await page.addInitScript(() => { localStorage.setItem('icss_access_token', 'theory-lab-test'); localStorage.setItem('schedule-semester-selection', '2025-2026-2') })
  await page.route('**/api/**', async route => {
    if (new URL(route.request().url()).pathname === '/api/semesters') return fulfillSemesterFixture(route)
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) { await route.continue(); return }
    let data: unknown = null
    if (path === '/api/schedules/drafts/participation-preview') {
      await route.fulfill({ json: { code: 0, message: 'success', data: { version: 'participation-fixture', courses: [] } } }); return
    }
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/courses') data = { records: fixtureCourses, total: fixtureCourses.length, page: 1, pageSize: 1000 }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: saved, rules }
    if (path === '/api/schedules/theory-lab-bindings') {
      if (route.request().method() === 'PUT') {
        const body = route.request().postDataJSON(); writes.push({ path, body })
        if (rejectBinding) { await route.fulfill({ json: { code: 4002, message: '设置已变化，请重新打开后保存' } }); return }
        pairs = pairs.map(pair => {
          const option = body.courses.find((item: { theoryCourseId: number }) => item.theoryCourseId === pair.theoryCourseId)
          return option ? { ...pair, theoryUnits: option.theoryUnits, labUnits: option.labUnits, bound: !option.separate, differentDay: option.differentDay } : pair
        })
      }
      data = { courses: pairs, version: 'fixture-version', maxContinuousUnits: 4 }
    }
    if (path === '/api/schedules/save') {
      const body = route.request().postDataJSON(); writes.push({ path, body }); saved = body.placements; data = { scheduleId: 'manual' }
    }
    if (path === '/api/schedules/run') {
      writes.push({ path, body: route.request().postDataJSON() }); data = { taskId: 'bound-test-task' }
    }
    if (path === '/api/schedules/tasks/bound-test-task') data = { status: 'running', rules }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return writes
}
async function drop(page: Page, courseId: number, period: number, day = 1, placementId: number | null = null) {
  const transfer = await page.evaluateHandle(({ courseId, placementId }) => {
    const data = new DataTransfer(); data.setData('payload', JSON.stringify({ courseId, placementId })); return data
  }, { courseId, placementId })
  const cell = page.locator('.schedule-table tbody > tr').nth(period - 1).locator('td.drop-cell').nth(day)
  const bounds = await cell.boundingBox()
  if (!bounds) throw new Error('Missing drop geometry')
  await cell.dispatchEvent('drop', { dataTransfer: transfer, clientX: bounds.x + bounds.width / 2, clientY: bounds.y + bounds.height / 2 })
}
async function previewAt(page: Page, period: number, day: number, transfer: JSHandle<DataTransfer>) {
  const cell = page.locator('.schedule-table tbody > tr').nth(period - 1).locator('td.drop-cell').nth(day)
  const bounds = await cell.boundingBox()
  if (!bounds) throw new Error('Missing preview geometry')
  await cell.dispatchEvent('dragenter', { dataTransfer: transfer, clientX: bounds.x + bounds.width / 2, clientY: bounds.y + bounds.height / 2 })
}
async function bindingDialog(page: Page) {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(page.getByText('已设置 1 门课绑定', { exact: true })).toBeVisible()
  await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
  await expect(dialog.locator('.el-transfer-panel').last().getByText('遥感分析', { exact: false })).toBeVisible()
  return dialog
}

async function dragToPeriod(page: Page, period: number) {
  const card = page.locator('.middle .placed').filter({ hasText: '理论课' }).first()
  const source = await card.boundingBox()
  const row = await page.locator('.schedule-table tbody > tr').nth(period - 1).locator('.lesson-col').boundingBox()
  const column = await page.locator('.schedule-table thead th').nth(1).boundingBox()
  if (!source || !row || !column) throw new Error('Missing drag geometry')
  await page.mouse.move(source.x + 15, source.y + 12)
  await page.mouse.down()
  await page.mouse.move(source.x + 20, source.y + 18, { steps: 3 })
  await page.mouse.move(column.x + column.width / 2, row.y + row.height / 2, { steps: 10 })
}

for (const span of [2, 3]) {
  test(`a ${span}-period card moves down one row inside its merged cell, then up, preserving shared classes`, async ({ page }) => {
    const fixtureCourses = courses.map(course => course.id === 1 ? { ...course, lessonCount: span } : course)
    const writes = await setup(page, [
      { id: 10, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span },
      { id: 11, courseId: 1, className: '乙班', day: '周一', startUnit: 1, span },
      { id: 12, courseId: 2, className: '甲班', day: '周三', startUnit: 6, span: 1 },
      { id: 13, courseId: 2, className: '乙班', day: '周三', startUnit: 6, span: 1 },
    ], false, fixtureCourses, bindings.map(pair => pair.theoryCourseId === 1
      ? { ...pair, theoryUnits: span, totalUnits: span + pair.labUnits, automatic: span === 2 } : pair))
    const theory = page.locator('.middle .placed').filter({ hasText: '理论课' })
    const lab = page.locator('.middle .experimental-card')
    await dragToPeriod(page, 2)
    // The new bottom row must be included even while the cursor is over the source card.
    await expect(page.locator('.schedule-table tbody > tr').nth(span).locator('td.drop-cell').first()).toHaveClass(/preview/)
    const preview = page.locator('.drop-preview')
    await expect(preview).toBeVisible()
    const bounds = await preview.boundingBox()
    const startRow = await page.locator('.schedule-table tbody > tr').nth(1).boundingBox()
    const endRow = await page.locator('.schedule-table tbody > tr').nth(span).boundingBox()
    expect(bounds).not.toBeNull()
    expect(startRow).not.toBeNull()
    expect(endRow).not.toBeNull()
    expect(Math.abs(bounds!.y - startRow!.y)).toBeLessThan(2)
    expect(Math.abs(bounds!.y + bounds!.height - endRow!.y - endRow!.height)).toBeLessThan(2)
    await page.screenshot({ path: `test-results/course-move-preview-${span}.png`, animations: 'disabled' })
    await page.mouse.up()
    await expect(theory).toContainText(`第 2–${span + 1} 节`)
    await expect(preview).toHaveCount(0)
    await expect(lab).toContainText('第 6–6 节')
    await page.getByRole('button', { name: '保存修改', exact: true }).click()
    await expect.poll(() => writes.filter(w => w.path.endsWith('/save')).length).toBe(1)
    const saved = writes.find(w => w.path.endsWith('/save'))!.body.placements as Placement[]
    expect(saved.filter(p => p.courseId === 1)).toEqual([
      expect.objectContaining({ id: 10, className: '甲班', day: '周一', startUnit: 2, span }),
      expect.objectContaining({ id: 11, className: '乙班', day: '周一', startUnit: 2, span }),
    ])
    await dragToPeriod(page, 1)
    await page.mouse.up()
    await expect(theory).toContainText(`第 1–${span} 节`)
    await page.getByRole('button', { name: '↶', exact: true }).click()
    await expect(theory).toContainText(`第 2–${span + 1} 节`)
    await page.reload()
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await expect(theory).toContainText(`第 2–${span + 1} 节`)
    await expect(lab).toContainText('第 6–6 节')
  })
}

test('rejected and cancelled drags clear the preview and retain every shared placement', async ({ page }) => {
  await setup(page, [
    { id: 10, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 },
    { id: 11, courseId: 1, className: '乙班', day: '周一', startUnit: 1, span: 2 },
    { id: 12, courseId: 5, className: '乙班', day: '周一', startUnit: 3, span: 1 },
  ])
  const theory = page.locator('.middle .placed').filter({ hasText: '理论课' })
  const preview = page.locator('.drop-preview')
  await dragToPeriod(page, 2)
  await page.mouse.up()
  await expect(page.getByText('乙班 班级时间冲突，无法放置', { exact: true })).toBeVisible()
  await expect(theory).toContainText('第 1–2 节')
  await expect(preview).toHaveCount(0)
  await dragToPeriod(page, 12)
  await expect(preview).toHaveCount(0)
  await page.mouse.up()
  await expect(page.getByText('目标时段超出节次范围，或连课跨越了禁止跨越的时间段', { exact: true })).toBeVisible()
  await expect(theory).toContainText('第 1–2 节')
  await dragToPeriod(page, 4)
  await expect(preview).toBeVisible()
  await page.keyboard.press('Escape')
  await page.mouse.up()
  await expect(preview).toHaveCount(0)
  await page.locator('.schedule-table tbody > tr').nth(3).locator('td.drop-cell').first().dispatchEvent('dragover')
  await expect(preview).toHaveCount(0)
  await expect(theory).toContainText('第 1–2 节')
  await dragToPeriod(page, 4)
  await page.mouse.up()
  await expect(theory).toContainText('第 4–5 节')
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(theory).toContainText('第 1–2 节')
})

test('one pool card previews the total, splits into two cards, permits manual separation and restores grouping on return', async ({ page }) => {
  const writes = await setup(page)
  await expect(page.locator('.left .course-card')).toHaveCount(3)
  await expect(page.locator('.left .course-card.experimental-card')).toHaveCount(1)
  const practicePool = page.locator('.left .course-card.experimental-card')
  await expect(practicePool).toContainText('实验/实践课')
  await expect(practicePool).toContainText('节数：2')
  await expect(practicePool).toHaveCSS('background-color', 'rgb(255, 248, 223)')
  const theoryPool = page.locator('.left .course-card').filter({ hasText: 'GIS基础' }).first()
  await expect(theoryPool).toContainText('理论＋实验 · 已绑定')
  await expect(theoryPool).toContainText('节数：3')
  await expect(theoryPool).toContainText('理论 2 节＋实验 1 节')
  const transfer = await page.evaluateHandle(() => new DataTransfer())
  await theoryPool.dispatchEvent('dragstart', { dataTransfer: transfer })
  await previewAt(page, 2, 1, transfer)
  await expect(page.locator('.drop-cell.preview')).toHaveCount(3)
  await drop(page, 1, 2)
  const theory = page.locator('.middle .placed').filter({ hasText: '理论课' })
  const lab = page.locator('.middle .experimental-card')
  await expect(lab).toContainText('实验/实践课')
  await expect(theory).toContainText('第 2–3 节'); await expect(lab).toContainText('第 4–4 节')
  await expect(lab).toHaveCSS('background-color', 'rgb(255, 248, 223)')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  const saved = writes.find(w => w.path.endsWith('/save'))!.body.placements as Placement[]
  expect(saved).toHaveLength(4)
  expect(saved.filter(p => p.courseId === 1).every(p => p.startUnit === 2 && p.day === '周二')).toBe(true)
  const savedLab = saved.find(p => p.courseId === 2 && p.className === '甲班')!
  await lab.dispatchEvent('dragstart', { dataTransfer: transfer })
  await previewAt(page, 6, 3, transfer)
  await expect(page.locator('.drop-cell.preview')).toHaveCount(1)
  await drop(page, 2, 6, 3, savedLab.id)
  await expect(theory).toContainText('第 2–3 节'); await expect(lab).toContainText('第 6–6 节')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect.poll(() => writes.filter(w => w.path.endsWith('/save')).length).toBe(2)
  const separated = writes.filter(w => w.path.endsWith('/save')).at(-1)!.body.placements as Placement[]
  expect(separated.filter(p => p.courseId === 1).every(p => p.startUnit === 2 && p.day === '周二')).toBe(true)
  expect(separated.filter(p => p.courseId === 2).every(p => p.startUnit === 6 && p.day === '周四')).toBe(true)
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(theory).toContainText('第 2–3 节'); await expect(lab).toContainText('第 6–6 节')
  await lab.dblclick()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await expect(page.locator('.left .course-card').filter({ hasText: 'GIS基础' })).toHaveCount(1)
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await expect(lab).toContainText('第 6–6 节')
  await page.screenshot({ path: 'test-results/theory-lab-cards.png', fullPage: true, animations: 'disabled' })
})

test('crossing, negative theory anchor and a conflict in another shared class leave both untouched', async ({ page }) => {
  await setup(page, [{ id: 1, courseId: 5, className: '乙班', day: '周二', startUnit: 3, span: 1 }])
  await drop(page, 1, 3)
  await expect(page.getByText('目标时段超出节次范围，或连课跨越了禁止跨越的时间段')).toBeVisible()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await drop(page, 1, 11)
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await drop(page, 1, 1)
  await expect(page.getByText('乙班 班级时间冲突，无法放置', { exact: true })).toBeVisible()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
})

test('split-hour import displays one theory unit and two yellow practice units for the same 48-hour course', async ({ page }) => {
  const network: Course[] = [
    { id: 1, name: '网络工程', teacher: '教师甲', classGroup: '甲班', duration: 48, weeks: '1-16周',
      lessonCount: 1, teachingClass: 'NET-01', experimental: false },
    { id: 2, name: '网络工程', teacher: '教师甲', classGroup: '甲班', duration: 48, weeks: '1-16周',
      lessonCount: 2, teachingClass: 'NET-01A', experimental: true },
  ]
  const pair: TheoryLabBinding = { theoryCourseId: 1, labCourseId: 2, courseName: '网络工程', teachingClass: 'NET-01',
    teacher: '教师甲', classGroup: '甲班', theoryUnits: 1, labUnits: 2, totalUnits: 3, automatic: true, bound: true }
  const writes = await setup(page, [], false, network, [pair])
  const pool = page.locator('.left .course-card')
  await expect(pool).toHaveCount(1)
  await expect(pool).toContainText('节数：3')
  await expect(pool).toContainText('理论 1 节＋实验 2 节')
  await drop(page, 1, 1, 0)
  const theory = page.locator('.middle .placed').filter({ hasText: '理论课' })
  const practice = page.locator('.middle .placed.experimental-card')
  await expect(theory).toContainText('第 1–1 节')
  await expect(practice).toContainText('实验/实践课')
  await expect(practice).toContainText('第 2–3 节')
  await expect(practice).toHaveCSS('background-color', 'rgb(255, 248, 223)')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect.poll(() => writes.filter(write => write.path.endsWith('/save')).length).toBe(1)
  expect(writes.find(write => write.path.endsWith('/save'))!.body.placements).toEqual([
    expect.objectContaining({ courseId: 1, span: 1, startUnit: 1 }),
    expect.objectContaining({ courseId: 2, span: 2, startUnit: 2 }),
  ])
})

test('starting automatic scheduling saves and retains already separated manual positions', async ({ page }) => {
  const writes = await setup(page, [
    { id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 },
    { id: 2, courseId: 2, className: '甲班', day: '周三', startUnit: 6, span: 1 },
  ])
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => writes.filter(w => w.path === '/api/schedules/run').length).toBe(1)
  const saved = writes.find(w => w.path.endsWith('/save'))!.body.placements as Placement[]
  expect(saved).toHaveLength(4)
  expect(saved.filter(p => p.courseId === 1).every(p => p.day === '周一' && p.startUnit === 1)).toBe(true)
  expect(saved.filter(p => p.courseId === 2).every(p => p.day === '周三' && p.startUnit === 6)).toBe(true)
})

test('legacy automatic rows stay protected; editable rows support cancel, save and changed dragging', async ({ page }) => {
  const writes = await setup(page)
  let dialog = await bindingDialog(page)
  await expect(dialog.locator('.el-transfer')).not.toContainText('GIS基础')
  await expect(dialog).toContainText('理论 2 节＋实验 2 节（共 4 节）')
  await expect(dialog).toContainText('可分开排课')
  await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').click()
  await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  expect(writes).toHaveLength(0)
  await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
  dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
  await expect(dialog.locator('.el-transfer-panel').last().getByText('遥感分析', { exact: false })).toBeVisible()
  await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').click()
  await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
  await page.screenshot({ path: 'test-results/theory-lab-transfer.png', fullPage: true })
  await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
  await expect(page.getByText('已设置 2 门课绑定', { exact: true })).toBeVisible()
  expect(writes[0]!.body).toEqual({ courses: [{ theoryCourseId: 3, theoryUnits: 2, labUnits: 2, separate: false, differentDay: false }], version: 'fixture-version' })
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await drop(page, 3, 5)
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await expect(page.locator('.middle .experimental-card')).toContainText('第 7–8 节')
})

for (const [theoryUnits, labUnits] of [[1, 1], [2, 1], [1, 2]] as const) {
  test(`a ${theoryUnits}+${labUnits} pair is listed, separates after save and refresh, and can bind again`, async ({ page }) => {
    const fixture = bindings.map(pair => pair.theoryCourseId === 1
      ? { ...pair, theoryUnits, labUnits, totalUnits: theoryUnits + labUnits, automatic: false } : pair)
    const fixtureCourses = courses.map(course => course.id === 1 ? { ...course, lessonCount: theoryUnits }
      : course.id === 2 ? { ...course, lessonCount: labUnits } : course)
    const writes = await setup(page, [], false, fixtureCourses, fixture)
    let dialog = await bindingDialog(page)
    const smallRow = () => dialog.locator('.el-transfer-panel__item').filter({ hasText: 'GIS基础' })
    await expect(dialog.locator('.el-transfer-panel').first()).toContainText('GIS基础')
    await expect(dialog).toContainText(`理论 ${theoryUnits} 节＋实验 ${labUnits} 节（共 ${theoryUnits + labUnits} 节）`)
    await expect(dialog).toContainText('任务表中已带上课时间的课程不展示')
    await smallRow().click()
    await dialog.getByRole('button', { name: '分开排课', exact: true }).click()
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    expect(writes).toHaveLength(0)
    await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
    await expect(dialog.locator('.el-transfer-panel').first()).toContainText('GIS基础')
    await smallRow().click()
    await dialog.getByRole('button', { name: '分开排课', exact: true }).click()
    await dialog.getByRole('button', { name: '设置 GIS基础 1', exact: true }).click()
    const options = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
    await options.getByText('不排在同天', { exact: true }).click()
    await expect(options.getByRole('checkbox', { name: '不排在同天', exact: true })).toBeChecked()
    await options.getByRole('button', { name: '应用', exact: true }).click()
    await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
    await expect(dialog).toBeHidden()
    expect(writes[0]!.body.courses).toEqual([
      { theoryCourseId: 1, theoryUnits, labUnits, separate: true, differentDay: true },
      { theoryCourseId: 3, theoryUnits: 2, labUnits: 2, separate: true, differentDay: false },
    ])
    await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
    await expect(page.locator('.left .course-card').filter({ hasText: 'GIS基础' })).toHaveCount(2)
    await drop(page, 1, 1, 0)
    await expect(page.locator('.middle .placed').filter({ hasText: 'GIS基础' })).toHaveCount(1)
    await expect(page.locator('.middle .placed.experimental-card')).toHaveCount(0)
    await page.reload()
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
    await expect(dialog.locator('.el-transfer-panel').last()).toContainText('GIS基础')
    await expect(smallRow()).toContainText('不排在同天')
    await smallRow().click()
    await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
    await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
    await expect(dialog).toBeHidden()
    expect(writes[1]!.body.courses).toContainEqual({ theoryCourseId: 1, theoryUnits, labUnits, separate: false, differentDay: false })
    await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
    await expect(page.locator('.left .course-card').filter({ hasText: 'GIS基础' })).toHaveCount(1)
    await drop(page, 1, 1, 0)
    await expect(page.locator('.middle .placed.experimental-card')).toContainText(`第 ${theoryUnits + 1}–${theoryUnits + labUnits} 节`)
  })
}

test('server rejection is visible and does not change binding count', async ({ page }) => {
  await setup(page, [], true)
  const dialog = await bindingDialog(page)
  await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').click()
  await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
  await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
  await expect(page.getByText('设置已变化，请重新打开后保存', { exact: true })).toBeVisible()
  await expect(dialog).toBeVisible()
  await expect(page.getByText('已设置 1 门课绑定', { exact: true })).toBeVisible()
})

const weekCourses: Course[] = [
  { id: 11, name: '全周理论课', teacher: '教师甲', classGroup: '甲班', duration: 32, lessonCount: 2, weeks: '1-16周' },
  { id: 12, name: '错峰满周实践课', teacher: '教师乙', classGroup: '甲班', duration: 16, lessonCount: 1, weeks: '2-17周', experimental: true },
  { id: 13, name: '中段理论课', teacher: '教师丙', classGroup: '甲班', duration: 16, lessonCount: 4, weeks: '9-12周' },
  { id: 14, name: '末段实践课', teacher: '教师丁', classGroup: '甲班', duration: 16, lessonCount: 4, weeks: '13-16周', experimental: true },
  { id: 15, name: '单周理论课', teacher: '教师戊', classGroup: '甲班', duration: 16, lessonCount: 2, weeks: '1-15周(单)' },
  { id: 16, name: '双周实践课', teacher: '教师己', classGroup: '甲班', duration: 16, lessonCount: 2, weeks: '2-16周（双）', experimental: true },
  { id: 17, name: '分段满周课', teacher: '教师庚', classGroup: '甲班', duration: 32, lessonCount: 2, weeks: '1-8周,10-17周' },
  { id: 18, name: '重叠周次课', teacher: '教师辛', classGroup: '甲班', duration: 24, lessonCount: 2, weeks: '1-8周,5-12周' },
  { id: 19, name: '默认周次课', teacher: '教师壬', classGroup: '甲班', duration: 32, lessonCount: 2 },
]

test('pool cards show weeks and use grey only for fewer than sixteen actual weeks', async ({ page }) => {
  const writes = await setup(page, [], false, weekCourses, [])
  for (const name of ['全周理论课', '错峰满周实践课', '分段满周课', '默认周次课']) {
    await expect(page.locator('.left .course-card').filter({ hasText: name })).not.toHaveClass(/partial-weeks-card/)
  }
  for (const name of ['中段理论课', '末段实践课', '单周理论课', '双周实践课', '重叠周次课']) {
    const card = page.locator('.left .course-card').filter({ hasText: name })
    await expect(card).toHaveClass(/partial-weeks-card/)
    await expect(card).toHaveCSS('background-color', 'rgb(236, 236, 236)')
  }
  await expect(page.locator('.left .course-card').filter({ hasText: '默认周次课' })).toContainText('周次：1-16周')
  await expect(page.locator('.left .course-card').filter({ hasText: '单周理论课' })).toContainText('周次：1-15周（单）')
  await expect(page.locator('.left .course-card').filter({ hasText: '双周实践课' })).toContainText('周次：2-16周（双）')
  await expect(page.locator('.left .course-card').filter({ hasText: '错峰满周实践课' })).toHaveCSS('background-color', 'rgb(255, 248, 223)')
  const practice = page.locator('.left .course-card').filter({ hasText: '末段实践课' })
  await expect(practice).toContainText('实验/实践课')
  await expect(practice).toContainText('周次：13-16周')
  await expect(practice).toContainText('节数：4')
  await practice.hover()
  await expect(practice).toHaveCSS('background-color', 'rgb(222, 222, 222)')
  expect(writes).toHaveLength(0)
  await page.screenshot({ path: 'test-results/course-weeks-pool.png', fullPage: true })
})

test('placed cards retain weeks and grey through saving, reloading and returning to the pool', async ({ page }) => {
  const writes = await setup(page, [], false, weekCourses, [])
  await drop(page, 14, 5)
  const card = page.locator('.middle .placed').filter({ hasText: '末段实践课' })
  await expect(card).toHaveClass(/partial-weeks-card/)
  await expect(card).toHaveCSS('background-color', 'rgb(236, 236, 236)')
  await expect(card).toContainText('周次：13-16周')
  await expect(card).toContainText('第 5–8 节')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect.poll(() => writes.length).toBe(1)
  expect(writes[0]!.body.placements).toEqual([
    expect.objectContaining({ courseId: 14, startUnit: 5, span: 4 }),
  ])
  await page.reload()
  await expect(page).toHaveURL(/\/import$/)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(card).toHaveCSS('background-color', 'rgb(236, 236, 236)')
  await expect(card).toContainText('周次：13-16周')
  await page.screenshot({ path: 'test-results/course-weeks-placed.png', fullPage: true })
  await card.dblclick()
  const restored = page.locator('.left .course-card').filter({ hasText: '末段实践课' })
  await expect(restored).toHaveClass(/partial-weeks-card/)
  await expect(restored).toContainText('周次：13-16周')
})

test('bound pool cards show both week ranges and split into individually coloured cards', async ({ page }) => {
  const fixtureCourses = courses.slice(0, 2).map(course => ({ ...course,
    weeks: course.id === 1 ? '2-17周' : '1-15周(单)',
  }))
  await setup(page, [], false, fixtureCourses, bindings.slice(0, 1))
  const combined = page.locator('.left .course-card')
  await expect(combined).toHaveCount(1)
  await expect(combined).toHaveCSS('background-color', 'rgb(236, 236, 236)')
  await expect(combined).toContainText('理论周次：2-17周')
  await expect(combined).toContainText('实验/实践周次：1-15周（单）')
  await drop(page, 1, 1)
  const theory = page.locator('.middle .placed').filter({ hasText: '理论课' })
  const lab = page.locator('.middle .placed.experimental-card')
  await expect(theory).not.toHaveClass(/partial-weeks-card/)
  await expect(theory).toContainText('周次：2-17周')
  await expect(lab).toHaveCSS('background-color', 'rgb(236, 236, 236)')
  await expect(lab).toContainText('周次：1-15周（单）')
  await lab.dblclick()
  await expect(combined).toHaveCount(1)
  await expect(combined).toHaveClass(/partial-weeks-card/)
  await expect(combined).toContainText('实验/实践周次：1-15周（单）')
})

test('actual overlapping segments stay red above grey and keep their week labels', async ({ page }) => {
  await setup(page, [
    { id: 1, courseId: 15, className: '甲班', day: '周一', startUnit: 1, span: 2 },
    { id: 2, courseId: 16, className: '甲班', day: '周一', startUnit: 2, span: 2 },
  ], false, weekCourses, [])
  const overlapping = page.locator('.middle .placed.overlap-part')
  await expect(overlapping).toHaveCount(2)
  for (const card of await overlapping.all()) {
    await expect(card).toHaveCSS('background-color', 'rgb(254, 242, 242)')
    await expect(card.locator('.course-weeks')).toHaveCSS('color', 'rgb(185, 28, 28)')
    await card.hover()
    await expect(card).toHaveCSS('background-color', 'rgb(254, 242, 242)')
    const fits = await card.evaluate(element => {
      const cell = element.closest('td')!.getBoundingClientRect()
      const rect = element.getBoundingClientRect()
      return rect.bottom <= cell.bottom && element.scrollHeight <= element.clientHeight + 1
    })
    expect(fits).toBe(true)
  }
  await expect(page.locator('.middle .placed.partial-weeks-card:not(.overlap-part)')).toHaveCount(2)
  await expect(overlapping.filter({ hasText: '单周理论课' })).toContainText('周次：1-15周（单）')
  await expect(overlapping.filter({ hasText: '双周实践课' })).toContainText('周次：2-16周（双）')
  await page.screenshot({ path: 'test-results/course-weeks-overlap.png', fullPage: true })
})

for (let round = 1; round <= 3; round++) {
  test(`binding options round ${round}: default consecutive, redistribute, different day, refresh and reverse`, async ({ page }) => {
    const fixture = bindings.map(pair => pair.theoryCourseId === 3 ? { ...pair, theoryUnits: 3, labUnits: 1, bound: true } : pair)
    const writes = await setup(page, [], false, courses.map(c => c.id === 3 ? { ...c, lessonCount: 3 } : c.id === 4 ? { ...c, lessonCount: 1 } : c), fixture)
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
    let dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
    await expect(dialog.locator('.el-transfer-panel').first()).toContainText('理论 3 节＋实验 1 节')
    await dialog.getByRole('button', { name: '设置 遥感分析 3', exact: true }).click()
    let options = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
    await expect(options.getByText('不排在同天', { exact: true })).toHaveCount(0)
    await options.getByRole('spinbutton', { name: '理论节数', exact: true }).fill('2')
    await options.getByRole('button', { name: '应用', exact: true }).click()
    await expect(dialog.locator('.el-transfer-panel').first()).toContainText('理论 2 节＋实验 2 节（共 4 节）')
    await dialog.locator('.el-transfer-panel').first().locator('.el-transfer-panel__item').click()
    await dialog.getByRole('button', { name: '分开排课', exact: true }).click()
    await dialog.getByRole('button', { name: '设置 遥感分析 3', exact: true }).click()
    options = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
    await options.getByText('不排在同天', { exact: true }).click()
    await expect(options.getByRole('checkbox', { name: '不排在同天', exact: true })).toBeChecked()
    await options.getByRole('button', { name: '应用', exact: true }).click()
    await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
    await expect(dialog).toBeHidden()
    expect(writes[0]!.body.courses).toEqual([{ theoryCourseId: 3, theoryUnits: 2, labUnits: 2, separate: true, differentDay: true }])
    await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
    const pool = page.locator('.left')
    await expect(pool).toContainText('遥感分析')
    await drop(page, 3, 1)
    await expect(page.locator('.middle .placed').filter({ hasText: '遥感分析' })).toContainText('第 1–2 节')
    await page.reload()
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    dialog = await bindingDialog(page)
    await expect(dialog.locator('.el-transfer-panel').last()).toContainText('不排在同天')
    await dialog.getByRole('button', { name: '设置 遥感分析 3', exact: true }).click()
    options = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
    await options.getByRole('spinbutton', { name: '理论节数', exact: true }).fill('3')
    await options.getByRole('button', { name: '应用', exact: true }).click()
    await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').click()
    await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
    await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
    expect(writes[1]!.body.courses).toEqual([{ theoryCourseId: 3, theoryUnits: 3, labUnits: 1, separate: false, differentDay: false }])
  })

  test(`oversized binding round ${round}: stays in separate list with explicit failed-left warning`, async ({ page }) => {
    await setup(page, [], false, courses, bindings.map(pair => pair.theoryCourseId === 3 ? { ...pair, totalUnits: 6, theoryUnits: 3, labUnits: 3, forcedSeparate: true } : pair))
    const dialog = await bindingDialog(page)
    await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').click()
    await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
    await expect(page.getByText('课程“遥感分析”超过当前最大时段 4 节，无法移到默认连排', { exact: true })).toBeVisible()
    await expect(dialog.locator('.el-transfer-panel').last()).toContainText('超过最大时段，须分开')
    await expect(dialog.locator('.el-transfer-panel').first().locator('.el-transfer-panel__item')).toHaveCount(0)
  })
}
