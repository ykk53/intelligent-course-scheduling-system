import { fulfillSemesterFixture } from './semester-fixture'
import { test, expect } from '@playwright/test'
import type { Page, Locator } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'
import type { CourseCreatePayload } from '../src/api/services/course.service'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const fixture: Course[] = [
  { id: 1, name: '数据库原理', courseCode: 'DB001', teacher: '教师甲', teachingClass: 'DB甲', classGroup: '甲班;乙班', duration: 32, lessonCount: 2 },
  { id: 2, name: '数据库实验', courseCode: 'LAB001', teacher: '实验教师', teachingClass: 'DB甲A', classGroup: '甲班;乙班', duration: 16, lessonCount: 1, experimental: true },
  { id: 3, name: '软件工程', courseCode: 'SE001', teacher: '教师乙', classGroup: '甲班', duration: 32, lessonCount: 2 },
  { id: 4, name: '专业实习', teacher: '教师丙', classGroup: '甲班', duration: 16, lessonCount: 1, weeklyScheduled: false },
]
const pair = { theoryCourseId: 1, labCourseId: 2, courseName: '数据库原理', teachingClass: 'DB甲', teacher: '教师甲',
  classGroup: '甲班;乙班', theoryUnits: 2, labUnits: 1, totalUnits: 3, automatic: true, bound: true }
const report = '../.codex/local-acceptance/course-pool-20261026'

async function setup(page: Page, options: { role?: string; initial?: Placement[]; allPlaced?: boolean; maxSpan?: number; excludedCreation?: boolean } = {}) {
  const rows = structuredClone(options.allPlaced ? [fixture[2]!] : fixture)
  const state = { creates: [] as CourseCreatePayload[], saved: structuredClone(options.initial || []) as Placement[],
    saves: [] as Placement[][], runs: 0, fail: false, disconnect: false, delay: false }
  if (options.allPlaced) state.saved = [{ id: 1, courseId: 3, className: '甲班', day: '周一', startUnit: 1, span: 2 }]
  const ids = new Map<string, Course>()
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'course-pool-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    if (new URL(route.request().url()).pathname === '/api/semesters') return fulfillSemesterFixture(route)
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) { await route.continue(); return }
    let data: unknown = null
    if (path === '/api/schedules/drafts/participation-preview') {
      await route.fulfill({ json: { code: 0, message: 'success', data: { version: 'participation-fixture', courses: [] } } }); return
    }
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: [options.role || 'ADMIN'] }
    if (path === '/api/courses') {
      if (route.request().method() === 'POST') {
        const body = route.request().postDataJSON() as CourseCreatePayload
        state.creates.push(body)
        if (state.delay) await new Promise(resolve => setTimeout(resolve, 800))
        if (state.fail) { await route.fulfill({ json: { code: 4002, message: '验收：课程暂时不能保存，请重试' } }); return }
        let course = ids.get(body.requestId)
        if (!course) {
          course = { id: 20 + ids.size, name: body.name, courseCode: body.courseCode, teacher: body.teacher,
            classGroup: body.classGroup, classGroups: body.classGroup.split(';'), duration: body.duration,
            lessonCount: body.lessonCount, weeks: body.weeks, weeklyScheduled: !options.excludedCreation }
          ids.set(body.requestId, course); rows.push(course)
        }
        if (state.disconnect) { state.disconnect = false; await route.abort('failed'); return }
        data = course
      } else data = { records: rows, total: rows.length, page: 1, pageSize: 1000 }
    }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: state.saved, rules: options.maxSpan
      ? { ...rules, periodCounts: { morning: options.maxSpan, afternoon: options.maxSpan, evening: options.maxSpan } } : rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: options.allPlaced ? [] : [pair], version: 'bindings' }
    if (path === '/api/schedules/save') {
      state.saved = route.request().postDataJSON().placements as Placement[]; state.saves.push(structuredClone(state.saved)); data = { scheduleId: 'manual' }
    }
    if (path === '/api/schedules/run') { state.runs++; data = { taskId: 'pool-task' } }
    if (path === '/api/schedules/tasks/pool-task') data = { status: 'completed', placements: state.saved, rules }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return state
}
async function open(page: Page) {
  await page.locator('.left').getByRole('button', { name: '新增课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增课程', exact: true }); await expect(dialog).toBeVisible(); return dialog
}
async function name(dialog: Locator, value = '公共英语') { await dialog.getByRole('textbox', { name: '课程名称', exact: true }).fill(value) }
async function submit(dialog: Locator) { await dialog.getByRole('button', { name: '新增课程', exact: true }).click() }
async function create(page: Page, value = '公共英语') {
  const dialog = await open(page); await name(dialog, value); await submit(dialog); await expect(dialog).not.toBeVisible()
}
async function drop(page: Page, courseId: number, unit: number, day = 1, placementId: number | null = null) {
  const transfer = await page.evaluateHandle(({ courseId, placementId }) => {
    const data = new DataTransfer(); data.setData('payload', JSON.stringify({ courseId, placementId })); return data
  }, { courseId, placementId })
  await page.locator('.schedule-table tbody > tr').nth(unit - 1).locator('td.drop-cell').nth(day).dispatchEvent('drop', { dataTransfer: transfer })
  await transfer.dispose()
}
async function save(page: Page) {
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
}

test('searches names, codes, teachers and teaching classes including the hidden laboratory half', async ({ page }) => {
  await setup(page); const input = page.getByRole('textbox', { name: '搜索待排课程' })
  await expect(page.locator('.left .course-card')).toHaveCount(2)
  for (const keyword of ['数据库', ' db001 ', '实验教师', 'DB甲A', ' lab001 ']) {
    await input.fill(keyword); await expect(page.locator('.left .course-card')).toHaveCount(1)
    await expect(page.locator('.left .course-card')).toContainText('理论＋实验 · 已绑定')
  }
  await input.fill('软件'); await expect(page.locator('.left .course-card')).toHaveCount(1)
  await expect(page.locator('.left .course-card')).toContainText('软件工程')
  await page.screenshot({ path: report + '/search.png', fullPage: true })
})
test('no matches keeps the search and add controls; clearing restores all cards', async ({ page }) => {
  await setup(page); const input = page.getByRole('textbox', { name: '搜索待排课程' })
  await input.fill('不存在'); await expect(page.getByText('未找到匹配课程', { exact: true })).toBeVisible()
  await expect(page.locator('.pool-count')).toHaveText('匹配 0 / 待排 2')
  await expect(page.getByRole('button', { name: '新增课程', exact: true })).toBeEnabled()
  await input.hover(); await page.locator('.pool-search .el-input__clear').click()
  await expect(page.locator('.left .course-card')).toHaveCount(2)
})
test('changing class clears search and limits results to the selected class', async ({ page }) => {
  await setup(page); await page.getByRole('textbox', { name: '搜索待排课程' }).fill('软件')
  await page.locator('.toolbar .el-select').click(); await page.getByRole('option', { name: '乙班', exact: true }).click()
  await expect(page.getByRole('textbox', { name: '搜索待排课程' })).toHaveValue('')
  await expect(page.locator('.left .course-card')).toHaveCount(1)
})
test('adds one unified course with the selected class and no category selector', async ({ page }) => {
  const state = await setup(page); const dialog = await open(page)
  await expect(dialog.getByText('用途', { exact: true })).toHaveCount(0)
  await expect(dialog.getByText('甲班', { exact: true })).toBeVisible()
  await name(dialog, '  公共英语  '); await dialog.getByRole('textbox', { name: '课程代码', exact: true }).fill(' ENG001 ')
  await page.screenshot({ path: report + '/create-dialog.png', fullPage: true, animations: 'disabled' })
  const box = await dialog.locator('.el-dialog').boundingBox()
  expect(box?.y).toBeGreaterThanOrEqual(0)
  expect((box?.y || 0) + (box?.height || 0)).toBeLessThanOrEqual(1000)
  await submit(dialog); await expect(dialog).not.toBeVisible()
  expect(state.creates).toHaveLength(1)
  expect(state.creates[0]).toMatchObject({ name: '公共英语', courseCode: 'ENG001', classGroup: '甲班', teacher: '', semesterCode: '2025-2026-2', lessonCount: 2 })
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toContainText('教师：未提供')
})
test('required fields and the current period limit are enforced without requests', async ({ page }) => {
  const state = await setup(page, { maxSpan: 1 }); const dialog = await open(page)
  await submit(dialog); await expect(dialog.getByText('请输入课程名称', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('spinbutton', { name: '连续节数' })).toHaveAttribute('max', '1')
  await expect(dialog.getByRole('spinbutton', { name: '连续节数' })).toHaveValue('1')
  expect(state.creates).toHaveLength(0)
})
test('cancel and window close do not write and reopening starts with a fresh form', async ({ page }) => {
  const state = await setup(page); let dialog = await open(page); await name(dialog, '未提交课程')
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).not.toBeVisible()
  dialog = await open(page); await expect(dialog.getByRole('textbox', { name: '课程名称', exact: true })).toHaveValue('')
  await dialog.getByRole('button', { name: '关闭此对话框', exact: true }).click(); expect(state.creates).toHaveLength(0)
})
test('business failure retains input and retry uses the same request identifier', async ({ page }) => {
  const state = await setup(page); state.fail = true; const dialog = await open(page); await name(dialog); await submit(dialog)
  await expect(dialog.getByRole('alert')).toContainText('验收：课程暂时不能保存，请重试')
  await expect(dialog.getByRole('textbox', { name: '课程名称', exact: true })).toHaveValue('公共英语')
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toHaveCount(0)
  state.fail = false; await submit(dialog); await expect(dialog).not.toBeVisible()
  expect(state.creates[0]!.requestId).toBe(state.creates[1]!.requestId)
})
test('lost response can be retried without adding a duplicate card', async ({ page }) => {
  const state = await setup(page); state.disconnect = true; const dialog = await open(page); await name(dialog); await submit(dialog)
  await expect(dialog.getByRole('alert')).toBeVisible(); await submit(dialog); await expect(dialog).not.toBeVisible()
  expect(state.creates[0]!.requestId).toBe(state.creates[1]!.requestId)
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toHaveCount(1)
  await page.reload(); await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toHaveCount(1)
})
test('saving disables duplicate submit, cancellation and escape', async ({ page }) => {
  const state = await setup(page); state.delay = true; const dialog = await open(page); await name(dialog); await submit(dialog)
  await expect(dialog.getByRole('button', { name: '取消', exact: true })).toBeDisabled()
  await page.keyboard.press('Escape'); await expect(dialog).toBeVisible()
  await expect(dialog).not.toBeVisible(); expect(state.creates).toHaveLength(1)
})
test('new course can be dragged, saved, restored after refresh and shown in export preview', async ({ page }) => {
  const state = await setup(page); await create(page); await drop(page, 20, 1); await save(page)
  expect(state.saved).toEqual([expect.objectContaining({ courseId: 20, className: '甲班', day: '周二', startUnit: 1, span: 2 })])
  await page.reload(); await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.middle .placed-name').filter({ hasText: '公共英语' })).toBeVisible()
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toHaveCount(0)
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.getByText('公共英语', { exact: true }).first()).toBeVisible()
})
test('adding a course preserves unsaved changes and the existing undo history', async ({ page }) => {
  const state = await setup(page); await drop(page, 3, 3); await create(page)
  await expect(page.locator('.middle .placed-name').filter({ hasText: '软件工程' })).toBeVisible()
  await page.keyboard.press('Control+z')
  await expect(page.locator('.middle .placed-name').filter({ hasText: '软件工程' })).toHaveCount(0)
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toHaveCount(1)
  await drop(page, 3, 3); await save(page); expect(state.saved).toHaveLength(1)
})
test('combined-class creation moves all classes together and saves all positions', async ({ page }) => {
  const state = await setup(page); const dialog = await open(page); await name(dialog)
  await dialog.locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: '乙班', exact: true }).click(); await page.keyboard.press('Escape')
  await submit(dialog); await expect(dialog).not.toBeVisible(); await drop(page, 20, 1); await save(page)
  expect(state.saved.filter(p => p.courseId === 20).map(p => p.className).sort()).toEqual(['乙班', '甲班'].sort())
  await page.locator('.middle .placed').filter({ hasText: '公共英语' }).dblclick()
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toHaveCount(1)
  await save(page); expect(state.saved).toHaveLength(0)
})
test('search does not change the automatic scheduling scope and new courses use normal rules', async ({ page }) => {
  const state = await setup(page); await drop(page, 3, 3); await create(page)
  await page.getByRole('textbox', { name: '搜索待排课程' }).fill('无匹配')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => state.runs).toBe(1)
  expect(state.saves[0]).toHaveLength(1); expect(state.saves[0]![0]!.courseId).toBe(3)
  await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
})
test('an empty pool keeps the add button and a new card becomes visible immediately', async ({ page }) => {
  await setup(page, { allPlaced: true }); await expect(page.getByText('当前班级暂无待排课程', { exact: true })).toBeVisible()
  await create(page); await expect(page.locator('.left .course-card')).toHaveCount(1)
  await expect(page.locator('.middle .placed-name').filter({ hasText: '软件工程' })).toBeVisible()
})
test('ordinary users can search but cannot create courses', async ({ page }) => {
  const state = await setup(page, { role: 'USER' }); await expect(page.getByRole('button', { name: '新增课程', exact: true })).toBeDisabled()
  await page.getByRole('textbox', { name: '搜索待排课程' }).fill('软件'); await expect(page.locator('.left .course-card')).toHaveCount(1)
  expect(state.creates).toHaveLength(0)
})

test('creation defaults to the currently selected class after switching classes', async ({ page }) => {
  const state = await setup(page)
  await page.locator('.toolbar .el-select').click(); await page.getByRole('option', { name: '乙班', exact: true }).click()
  await create(page)
  expect(state.creates[0]!.classGroup).toBe('乙班')
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toBeVisible()
})

test('a newly created course respects teacher conflicts across different classes', async ({ page }) => {
  const state = await setup(page, { initial: [{ id: 1, courseId: 3, className: '甲班', day: '周三', startUnit: 1, span: 2 }] })
  await page.locator('.toolbar .el-select').click(); await page.getByRole('option', { name: '乙班', exact: true }).click()
  const dialog = await open(page); await name(dialog)
  await dialog.getByRole('textbox', { name: '任课教师', exact: true }).fill('教师乙')
  await submit(dialog); await expect(dialog).not.toBeVisible()
  await drop(page, 20, 1, 2)
  await expect(page.getByText('教师时间冲突，无法放置', { exact: true })).toBeVisible()
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toBeVisible()
  await drop(page, 20, 1, 3); await save(page)
  expect(state.saved).toHaveLength(2)
  expect(state.saved).toContainEqual(expect.objectContaining({ courseId: 20, className: '乙班', day: '周四' }))
})

test('a new class can be entered and becomes the active class after creation', async ({ page }) => {
  const state = await setup(page); const dialog = await open(page); await name(dialog)
  await dialog.locator('.el-tag__close').click()
  const input = dialog.getByRole('combobox', { name: '适用班级' })
  await input.fill('丙班'); await input.press('Enter'); await input.press('Escape')
  await submit(dialog); await expect(dialog).not.toBeVisible()
  expect(state.creates[0]!.classGroup).toBe('丙班')
  await expect(page.locator('.toolbar .el-select')).toContainText('丙班')
  await expect(page.locator('.left .course-card').filter({ hasText: '公共英语' })).toBeVisible()
})

test('server-excluded courses stay out of the weekly pool and show an accurate success message', async ({ page }) => {
  const state = await setup(page, { excludedCreation: true }); await create(page, '集中实践课程')
  await expect(page.getByText('课程已新增，按现有规则不参与每周排课', { exact: true })).toBeVisible()
  await expect(page.locator('.left .course-card').filter({ hasText: '集中实践课程' })).toHaveCount(0)
  expect(state.creates).toHaveLength(1)
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(page.getByText('已排除 2 门课', { exact: true })).toBeVisible()
})
