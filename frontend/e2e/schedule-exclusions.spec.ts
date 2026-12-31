import { fulfillSemesterFixture } from './semester-fixture'
import { test, expect } from '@playwright/test'
import type { Page, Locator } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'
import type { ScheduleExclusionCourse } from '../src/api/services/schedule.service'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const fixture: Course[] = [
  { id: 1, name: '数据库原理', teacher: '教师甲', classGroup: '甲班;乙班', duration: 32, lessonCount: 2 },
  { id: 2, name: '软件工程', teacher: '教师乙', classGroup: '甲班', duration: 32, lessonCount: 2 },
  { id: 3, name: '专业实习', teacher: '教师丙', classGroup: '甲班', duration: 16, lessonCount: 1, weeklyScheduled: false },
]

async function setup(page: Page, options: { initial?: Placement[]; readError?: boolean; rejectSave?: boolean; role?: string; empty?: boolean; delaySave?: boolean; sourceCourses?: Course[] } = {}) {
  let saved = structuredClone(options.initial || [])
  const sourceCourses = options.sourceCourses || fixture
  let rows: ScheduleExclusionCourse[] = (options.empty ? [] : sourceCourses).map(course => ({
    courseId: course.id, courseCode: course.courseCode || 'C00' + course.id, courseName: course.name, teacher: course.teacher,
    classGroup: course.classGroup, teachingClass: course.teachingClass || null, excluded: course.weeklyScheduled === false, automatic: course.id === 3 && course.weeklyScheduled === false,
  }))
  const state = { puts: [] as Record<string, unknown>[], saves: [] as Placement[][], runs: 0, readError: !!options.readError, rejectSave: !!options.rejectSave, coursePages: [] as number[] }
  let version = 1
  let courseReads = 0
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'exclusion-test')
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
      courseReads++
      const source = options.empty && courseReads > 1 ? [] : sourceCourses
      const params = new URL(route.request().url()).searchParams
      const currentPage = Number(params.get('page') || 1), size = Number(params.get('pageSize') || 1000)
      state.coursePages.push(currentPage)
      data = { records: source.slice((currentPage - 1) * size, currentPage * size).map(c => ({ ...c, weeklyScheduled: !rows.find(r => r.courseId === c.id)?.excluded })), total: source.length, page: currentPage, pageSize: size }
    }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: saved, rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'bindings' }
    if (path === '/api/schedules/exclusions') {
      expect(new URL(route.request().url()).searchParams.get('semester')).toBe('2025-2026-2')
      if (route.request().method() === 'PUT') {
        const body = route.request().postDataJSON() as { courseIds: number[]; version: string }
        state.puts.push(body)
        if (options.delaySave) await new Promise(resolve => setTimeout(resolve, 600))
        if (state.rejectSave) { await route.fulfill({ json: { code: 4002, message: '设置已变化，请重新加载后保存' } }); return }
        expect(body.version).toBe('version-' + version)
        rows = rows.map(r => ({ ...r, excluded: r.automatic || body.courseIds.includes(r.courseId) }))
        saved = saved.filter(p => !rows.find(r => r.courseId === p.courseId)?.excluded)
        version++
      } else if (state.readError) {
        await route.fulfill({ json: { code: 5000, message: '排除课程暂时无法读取' } }); return
      }
      data = { courses: rows, version: 'version-' + version }
    }
    if (path === '/api/schedules/save') {
      saved = route.request().postDataJSON().placements as Placement[]; state.saves.push(saved); data = { scheduleId: 'manual' }
    }
    if (path === '/api/schedules/run') { state.runs++; data = { taskId: 'exclusion-task' } }
    if (path === '/api/schedules/tasks/exclusion-task') data = { status: 'running', rules }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return state
}

async function open(page: Page) {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.locator('.setting-section').filter({ hasText: '5. 不参与排课的课程' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '不参与排课的课程', exact: true })
  await expect(dialog).toBeVisible()
  return dialog
}
async function move(dialog: Locator, name: string, exclude = true) {
  const panel = dialog.locator('.el-transfer-panel').nth(exclude ? 0 : 1)
  await panel.locator('.el-transfer-panel__item').filter({ hasText: name }).click()
  await dialog.getByRole('button', { name: exclude ? '排除课程' : '恢复排课', exact: true }).click()
}
async function save(page: Page, dialog: Locator) {
  await dialog.getByRole('button', { name: '保存排除设置', exact: true }).click()
  await expect(page.getByText('排除课程已保存', { exact: true }).last()).toBeVisible()
  await expect(dialog).not.toBeVisible()
}

test('shows codes and names, searches and keeps automatic exclusions read only', async ({ page }, testInfo) => {
  await setup(page); const dialog = await open(page)
  await expect(dialog.getByText('C001 · 数据库原理', { exact: false })).toBeVisible()
  await expect(dialog.locator('.el-transfer-panel').nth(1).getByRole('checkbox').last()).toBeDisabled()
  const filter = dialog.locator('.el-transfer-panel').first().getByPlaceholder('搜索课程代码、名称、教学班或教师')
  await filter.fill('C002')
  await expect(dialog.locator('.el-transfer-panel').first().getByText('C002 · 软件工程', { exact: false })).toBeVisible()
  await expect(dialog.locator('.el-transfer-panel').first().getByText('C001 · 数据库原理', { exact: false })).not.toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('exclusion-transfer.png'), fullPage: true })
})

test('cancel and close discard the selection without requests', async ({ page }) => {
  const state = await setup(page); let dialog = await open(page)
  await move(dialog, '数据库原理'); await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.getByText('已排除 1 门课', { exact: true })).toBeVisible()
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  dialog = await open(page)
  await expect(dialog.locator('.el-transfer-panel').first().getByText('数据库原理', { exact: false })).toBeVisible()
  expect(state.puts).toHaveLength(0)
})

test('manual candidates search includes class names with teaching-class codes and normalizes pasted text', async ({ page }) => {
  const state = await setup(page, { sourceCourses: [
    { id: 11, name: '模拟见习', courseCode: '990000101', teacher: '测甲丙（信）', classGroup: '演示（师范）291',
      teachingClass: '(2026-2027-1)-990000101-01', duration: 32, lessonCount: 2 },
    { id: 12, name: '软件工程', teacher: '教师乙', classGroup: '计算机（师范）242', duration: 32, lessonCount: 2 },
  ] })
  const dialog = await open(page)
  const left = dialog.locator('.el-transfer-panel').first()
  const filter = left.getByPlaceholder('搜索课程代码、名称、教学班或教师')
  await expect(left.locator('.el-transfer-panel__item').filter({ hasText: '模拟见习' })).toHaveCount(1)
  for (const keyword of ['模拟见习', '演示（师范）291', '演示(师范)291', '测甲丙(信)', '模拟 见习  ', '９９００００１０１']) {
    await filter.fill(keyword)
    await expect(left.locator('.el-transfer-panel__item:visible')).toHaveCount(1)
    await expect(left.locator('.el-transfer-panel__item:visible')).toContainText('模拟见习')
  }
  await expect(left.locator('.el-transfer-panel__item:visible')).toContainText('演示（师范）291')
  await move(dialog, '模拟见习')
  const right = dialog.locator('.el-transfer-panel').nth(1)
  await right.getByPlaceholder('搜索课程代码、名称、教学班或教师').fill('演示(师范)291')
  await expect(right.locator('.el-transfer-panel__item:visible')).toHaveCount(1)
  await save(page, dialog)
  expect(state.puts[0]?.courseIds).toEqual([11])
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.left .course-card').filter({ hasText: '模拟见习' })).toHaveCount(0)
})

test('save excludes from the pool and persists after refresh', async ({ page }) => {
  const state = await setup(page); const dialog = await open(page)
  await move(dialog, '数据库原理'); await save(page, dialog)
  expect(state.puts[0]?.courseIds).toEqual([1])
  await expect(page.getByText('已排除 2 门课', { exact: true })).toBeVisible()
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.left .course-card').filter({ hasText: '数据库原理' })).toHaveCount(0)
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.left .course-card').filter({ hasText: '数据库原理' })).toHaveCount(0)
  const reopened = await open(page)
  await expect(reopened.locator('.el-transfer-panel').nth(1).getByText('数据库原理', { exact: false })).toBeVisible()
})

test('restore returns the course to the pool and updates the count', async ({ page }) => {
  await setup(page); let dialog = await open(page); await move(dialog, '数据库原理'); await save(page, dialog)
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  dialog = await open(page); await move(dialog, '数据库原理', false); await save(page, dialog)
  await expect(page.getByText('已排除 1 门课', { exact: true })).toBeVisible()
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.left .course-card').filter({ hasText: '数据库原理' })).toHaveCount(1)
})

test('excluding an already scheduled combined-class course clears all its positions before auto scheduling', async ({ page }) => {
  const initial: Placement[] = ['甲班', '乙班'].map((className, i) => ({ id: i + 1, courseId: 1, className, day: '周一', startUnit: 1, span: 2 }))
  const state = await setup(page, { initial }); const dialog = await open(page)
  await move(dialog, '数据库原理'); await save(page, dialog)
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => state.runs).toBe(1)
  expect(state.saves.at(-1)).toEqual([])
})

test('failed save keeps selections and allows retry without false success', async ({ page }) => {
  const state = await setup(page, { rejectSave: true }); const dialog = await open(page)
  await move(dialog, '数据库原理'); await dialog.getByRole('button', { name: '保存排除设置', exact: true }).click()
  await expect(page.getByText('设置已变化，请重新加载后保存', { exact: true })).toBeVisible()
  await expect(dialog).toBeVisible(); await expect(page.getByText('已排除 1 门课', { exact: true })).toBeVisible()
  await expect(dialog.locator('.el-transfer-panel').nth(1).getByText('数据库原理', { exact: false })).toBeVisible()
  state.rejectSave = false; await save(page, dialog)
})

test('load failure disables saving and reload recovers', async ({ page }) => {
  const state = await setup(page, { readError: true }); const dialog = await open(page)
  await expect(dialog.getByText('排除课程暂时无法读取', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '保存排除设置', exact: true })).toBeDisabled()
  state.readError = false; await dialog.getByRole('button', { name: '重新加载', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '保存排除设置', exact: true })).toBeEnabled()
  await expect(dialog.getByText('数据库原理', { exact: false })).toBeVisible()
})

test('ordinary user can view but cannot edit or save', async ({ page }) => {
  const state = await setup(page, { role: 'USER' }); const dialog = await open(page)
  await expect(dialog.getByText('仅管理员可修改排除课程，当前为只读模式。')).toBeVisible()
  await expect(dialog.getByRole('button', { name: '保存排除设置', exact: true })).toHaveCount(0)
  for (const checkbox of await dialog.locator('.el-transfer-panel__item').getByRole('checkbox').all()) await expect(checkbox).toBeDisabled()
  expect(state.puts).toHaveLength(0)
})

test('course list becoming empty clears old data, shows zero and saves an empty selection', async ({ page }) => {
  const state = await setup(page, { empty: true }); const dialog = await open(page)
  await expect(page.getByText('已排除 0 门课', { exact: true })).toBeVisible()
  await expect(dialog.getByText('暂无参与排课的课程')).toBeVisible()
  await save(page, dialog); expect(state.puts[0]?.courseIds).toEqual([])
})

test('excluding every scheduled course clears positions and disables export until a new schedule is saved', async ({ page }) => {
  const initial: Placement[] = [1, 2].map((courseId, index) => ({ id: index + 1, courseId, className: '甲班', day: '周一', startUnit: index * 2 + 1, span: 2 }))
  await setup(page, { initial }); const dialog = await open(page)
  await move(dialog, '数据库原理'); await move(dialog, '软件工程'); await save(page, dialog)
  await expect(page.getByText('已排除 3 门课', { exact: true })).toBeVisible()
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '下一步：生成课表', exact: true })).toBeDisabled()
})

test('saving exclusions preserves other unsaved course placements', async ({ page }) => {
  const state = await setup(page)
  const transfer = await page.evaluateHandle(() => {
    const data = new DataTransfer(); data.setData('payload', JSON.stringify({ courseId: 2, placementId: null })); return data
  })
  await page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').first().dispatchEvent('drop', { dataTransfer: transfer })
  const dialog = await open(page); await move(dialog, '数据库原理'); await save(page, dialog)
  expect(state.saves).toHaveLength(0)
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.middle .placed').filter({ hasText: '软件工程' })).toHaveCount(1)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect.poll(() => state.saves.length).toBe(1)
  expect(state.saves[0]?.map(p => p.courseId)).toEqual([2])
})

test('repeated clicks while saving send a single write', async ({ page }) => {
  const state = await setup(page, { delaySave: true }); const dialog = await open(page)
  await move(dialog, '数据库原理')
  const button = dialog.getByRole('button', { name: '保存排除设置', exact: true })
  await button.evaluate(el => { (el as HTMLButtonElement).click(); (el as HTMLButtonElement).click() })
  await expect(dialog).not.toBeVisible(); expect(state.puts).toHaveLength(1)
})

const observation: Course = { id: 4, name: '模拟见习', teacher: '测甲丙（信）', classGroup: '甲班', duration: 32, lessonCount: 2 }
function exclusionRows(courses: Course[]): ScheduleExclusionCourse[] {
  return courses.map(c => ({ courseId: c.id, courseCode: c.courseCode || 'C00' + c.id,
    courseName: c.name, teacher: c.teacher, classGroup: c.classGroup, teachingClass: c.teachingClass || null,
    excluded: c.weeklyScheduled === false, automatic: c.id === 3 && c.weeklyScheduled === false }))
}

test('late response from a closed exclusion dialog cannot hide courses in a reopened dialog', async ({ page }) => {
  await setup(page, { sourceCourses: [...fixture, observation] })
  let releaseFirst = () => {}, finishFirst = () => {}, reads = 0
  const gate = new Promise<void>(resolve => { releaseFirst = resolve })
  const finished = new Promise<void>(resolve => { finishFirst = resolve })
  await page.route('**/api/schedules/exclusions?*', async route => {
    const first = ++reads === 1
    if (first) await gate
    await route.fulfill({ json: { code: 0, message: 'success', data: {
      courses: exclusionRows(first ? fixture : [...fixture, observation]), version: first ? 'old' : 'fresh' } } })
    if (first) finishFirst()
  })
  try {
    let dialog = await open(page)
    await expect.poll(() => reads).toBe(1)
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    await expect(dialog).toBeHidden()
    await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
    dialog = await open(page)
    await expect(dialog.getByText('C004 · 模拟见习', { exact: false })).toBeVisible()
    await expect(dialog.getByRole('alert')).toHaveCount(0)
    releaseFirst(); await finished
    await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
    await expect(dialog.getByText('C004 · 模拟见习', { exact: false })).toBeVisible()
  } finally { releaseFirst() }
})

const completeScope = exclusionRows([...fixture, observation])
for (const [failure, rows] of [
  ['missing', completeScope.slice(0, 3)],
  ['different-id', [...completeScope.slice(0, 3), { ...completeScope[3]!, courseId: 999 }]],
  ['duplicate-id', [...completeScope.slice(0, 3), { ...completeScope[3]!, courseId: 1 }]],
  ['renamed', [...completeScope.slice(0, 3), { ...completeScope[3]!, courseName: '旧课程名称' }]],
  ['participation-changed', [...completeScope.slice(0, 3), { ...completeScope[3]!, excluded: true }]],
] as const) {
  test(`incomplete exclusion snapshot is reported instead of silently hiding courses: ${failure}`, async ({ page }) => {
    const state = await setup(page, { sourceCourses: [...fixture, observation] })
    await page.route('**/api/schedules/exclusions?*', route => route.fulfill({ json: {
      code: 0, message: 'success', data: { courses: rows, version: 'incomplete' } } }))
    const dialog = await open(page)
    await expect(dialog.getByRole('alert')).toContainText('课程名单')
    await expect(dialog.getByRole('button', { name: '保存排除设置', exact: true })).toBeDisabled()
    expect(state.puts).toHaveLength(0)
  })
}

test('courses beyond the first thousand remain in the pool and all exclusion choices', async ({ page }) => {
  const courses: Course[] = Array.from({ length: 1005 }, (_, i) => ({
    id: i + 1, name: i >= 1002 ? '模拟见习' : `导入课程${i + 1}`, teacher: `教师${i + 1}`,
    classGroup: '甲班', duration: 32, lessonCount: 2,
  }))
  const state = await setup(page, { sourceCourses: courses })
  await page.getByRole('textbox', { name: '搜索待排课程' }).fill('模拟见习')
  await expect(page.locator('.left .course-card').filter({ hasText: '模拟见习' })).toHaveCount(3)
  expect(state.coursePages.filter(p => p === 2)).toHaveLength(2)
  const dialog = await open(page)
  const left = dialog.locator('.el-transfer-panel').first()
  await expect(dialog.locator('.el-transfer-panel__item')).toHaveCount(1005)
  await left.getByPlaceholder('搜索课程代码、名称、教学班或教师').fill('教育')
  await expect(left.locator('.el-transfer-panel__item:visible')).toHaveCount(3)
})
