import { fulfillSemesterFixture } from './semester-fixture'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 3 }
const courses = [
  { id: 1, name: '合班课程', teacher: '教师甲', classGroup: 'A班;B班', duration: 32, lessonCount: 2 },
  { id: 2, name: 'B班占位课', teacher: '教师乙', classGroup: 'B班', duration: 32, lessonCount: 2 },
  { id: 3, name: '毕业论文（设计）', teacher: '测甲丙（信）', classGroup: 'A班;B班', duration: 256, lessonCount: 16, weeklyScheduled: false },
]
const initial: Placement[] = [
  { id: 1, courseId: 1, className: 'A班', day: '周一', startUnit: 1, span: 2 },
  { id: 2, courseId: 1, className: 'B班', day: '周一', startUnit: 1, span: 2 },
  { id: 3, courseId: 2, className: 'B班', day: '周一', startUnit: 3, span: 2 },
]

async function setup(page: Page, fixture = initial, failSave = false, taskResult?: Record<string, unknown>, fixtureCourses: Course[] = courses) {
  const fixtureRules = taskResult?.rules ?? rules
  let saved = structuredClone(fixture)
  const requests: { path: string; body: Record<string, unknown> }[] = []
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'incremental-test')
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
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/courses') data = { records: fixtureCourses, total: fixtureCourses.length, page: 1, pageSize: 1000 }
    if (path === '/api/system/settings') data = fixtureRules
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'fixture' }
    if (path === '/api/schedules') data = { placements: saved, rules: fixtureRules }
    if (path === '/api/schedules/save') {
      const body = route.request().postDataJSON()
      requests.push({ path, body })
      if (failSave) { await route.fulfill({ json: { code: 4002, message: '验收：保存失败', data: null } }); return }
      saved = body.placements
      data = { scheduleId: 'manual-test' }
    }
    if (path === '/api/schedules/run') {
      requests.push({ path, body: route.request().postDataJSON() })
      data = { taskId: '99' }
    }
    if (path === '/api/schedules/tasks/99') data = taskResult ?? { status: 'completed', rules, placements: saved }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.schedule-table tbody > tr')).toHaveCount(12)
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.middle .placed-name').first()).toBeVisible()
  return requests
}

async function selectClass(page: Page, name: string) {
  await page.locator('.toolbar .el-select').click()
  await page.getByRole('option', { name, exact: true }).click()
}
async function drop(page: Page, period: number, day = 0, placementId = 1) {
  const transfer = await page.evaluateHandle(id => {
    const data = new DataTransfer()
    data.setData('payload', JSON.stringify({ courseId: 1, placementId: id, fromClassName: 'A班' }))
    return data
  }, placementId)
  // Before moving, Monday rows 2/4 may be merged; use Tuesday for movement or the first cell of row 3.
  await page.locator('.schedule-table tbody > tr').nth(period - 1).locator('td.drop-cell').nth(day)
    .dispatchEvent('drop', { dataTransfer: transfer })
}

test('shared course moves, removes and undoes as one operation and checks every class', async ({ page }) => {
  const requests = await setup(page)
  await drop(page, 3)
  await expect(page.getByText('B班 班级时间冲突，无法放置', { exact: true })).toBeVisible()
  await expect(page.locator('.schedule-table tbody > tr').first().getByText('合班课程', { exact: true })).toBeVisible()
  await drop(page, 3, 1)
  await selectClass(page, 'B班')
  const tuesday = page.locator('.schedule-table tbody > tr').nth(2).locator('td.drop-cell').nth(1)
  await expect(tuesday.getByText('合班课程', { exact: true })).toBeVisible()
  await tuesday.getByText('合班课程', { exact: true }).dblclick()
  await expect(page.locator('.middle').getByText('合班课程', { exact: true })).toHaveCount(0)
  await selectClass(page, 'A班')
  await expect(page.locator('.middle').getByText('合班课程', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(page.locator('.middle').getByText('合班课程', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  const group = (requests[0]!.body.placements as Placement[]).filter(item => item.courseId === 1)
  expect(group.map(item => item.className).sort()).toEqual(['A班', 'B班'])
  expect(group.every(item => item.day === '周二' && item.startUnit === 3)).toBe(true)
  await page.screenshot({ path: 'test-results/incremental-shared-course.png', fullPage: true })
})

test('practice courses stay outside the weekly pool and legacy placements are omitted when saving', async ({ page }) => {
  const requests = await setup(page, [...initial,
    { id: 4, courseId: 3, className: 'A班', day: '周一', startUnit: 5, span: 4 }])
  await expect(page.locator('.workbench').getByText('毕业论文（设计）', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await expect(page.locator('.left').getByText('合班课程', { exact: true })).toBeVisible()
  await expect(page.locator('.left').getByText('毕业论文（设计）', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect((requests[0]!.body.placements as Placement[]).every(item => item.courseId !== 3)).toBe(true)
  await page.screenshot({ path: 'test-results/weekly-practice-scope.png', fullPage: true })
})

test('startup saves before solving and preserves occupied courses without a mode selector', async ({ page }) => {
  const requests = await setup(page)
  await drop(page, 3, 1)
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '排课设置' })
  await expect(dialog.getByText('全量重排', { exact: true })).toHaveCount(0)
  await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByText('将保留当前已排的 2 门课程，为剩余课程自动排课', { exact: true })).toBeVisible()
  await expect.poll(() => requests.length).toBe(2)
  expect(requests.map(item => item.path)).toEqual(['/api/schedules/save', '/api/schedules/run'])
  expect(requests[0]!.body.placements).toHaveLength(3)
  expect(requests[1]!.body).not.toHaveProperty('incremental')
  await page.keyboard.press('Control+z')
  await expect(page.locator('.schedule-table tbody > tr').nth(2).locator('td.drop-cell').nth(1)
    .getByText('合班课程', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
})

test('progress appears before saving and stays visible throughout slow startup requests', async ({ page }) => {
  const requests = await setup(page)
  const gates = []
  for (const url of ['**/api/schedules/save', '**/api/schedules?*', '**/api/schedules/run']) {
    let release = () => {}
    const response = new Promise<void>(resolve => { release = resolve })
    const requested = page.waitForRequest(url)
    await page.route(url, async route => {
      await response
      await route.fallback()
    })
    gates.push({ requested, release })
  }

  try {
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
    for (const gate of gates) {
      await gate.requested
      await expect(page.getByRole('heading', { name: '智能排课进行中', exact: true })).toBeVisible({ timeout: 1000 })
      await expect(page.getByText('正在保存当前课表并启动排课，请稍候…', { exact: true })).toBeVisible()
      await expect(page.getByRole('button', { name: '取消排课', exact: true })).toBeDisabled()
      gate.release()
    }
    await expect(page.getByRole('button', { name: '取消排课', exact: true })).toBeEnabled()
    await expect(page.getByText('正在保存当前课表并启动排课，请稍候…', { exact: true })).toHaveCount(0)
    expect(requests.map(item => item.path)).toEqual(['/api/schedules/save', '/api/schedules/run'])
    await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
  } finally {
    for (const gate of gates) gate.release()
  }
})

for (const failure of ['business', 'missing task ID', 'network']) {
  test(`a startup ${failure} failure closes progress and allows retrying`, async ({ page }) => {
    await setup(page)
    await page.route('**/api/schedules/run', async route => {
      if (failure === 'network') { await route.abort('failed'); return }
      await route.fulfill({ json: failure === 'business'
        ? { code: 4002, message: '验收：启动失败', data: null }
        : { code: 0, message: 'success', data: {} } })
    })
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
    const message = failure === 'business' ? '验收：启动失败'
      : failure === 'missing task ID' ? '排课任务启动失败：未获取到任务ID' : /Failed to fetch|NetworkError/
    await expect(page.getByText(message, { exact: true })).toBeVisible()
    await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
    await expect(page.locator('.middle').getByText('合班课程', { exact: true })).toBeVisible()
    await page.unroute('**/api/schedules/run')
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
    await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
  })
}

test('clearing keeps imported task positions through undo, save and reload without restoring pooled tasks', async ({ page }) => {
  const task: Course = { id: 4, name: '导入专业课', teacher: '教师丙', classGroup: 'A班;B班', duration: 32,
    lessonCount: 2, importedCourse: true, taskScheduled: true, importPositionLocked: false,
    taskTimeText: '星期二第1-2节{1-16周}', publicDay: 2, publicStartUnit: 1 }
  const publicCourse: Course = { id: 6, name: '锁定公共课', teacher: '教师丁', classGroup: 'A班', duration: 32,
    lessonCount: 2, publicCourse: true, importedCourse: true, publicDay: 4, publicStartUnit: 1 }
  const fixtureCourses = [...courses, task, { ...task, id: 5, name: '已回池专业课' }, publicCourse,
    { ...publicCourse, id: 7, name: '解锁公共课', importPositionLocked: false, publicDay: 5 }]
  const retained: Placement[] = [
    { id: 4, courseId: 4, className: 'A班', day: '周三', startUnit: 3, span: 2 },
    { id: 5, courseId: 4, className: 'B班', day: '周三', startUnit: 3, span: 2 },
    { id: 6, courseId: 6, className: 'A班', day: '周四', startUnit: 1, span: 2 },
  ]
  const fixture = [...initial, ...retained, { id: 7, courseId: 7, className: 'A班', day: '周五', startUnit: 1, span: 2 }]
  const requests = await setup(page, fixture, false, undefined, fixtureCourses)
  const taskCard = page.locator('.placed').filter({ hasText: task.name })
  await expect(taskCard).toHaveAttribute('draggable', 'true')
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await expect(page.locator('.placed')).toHaveCount(2)
  await expect(taskCard).toContainText('第 3–4 节')
  await expect(taskCard).not.toContainText('已锁定')
  await expect(page.locator('.left .course-card').filter({ hasText: '合班课程' })).toHaveCount(1)
  await expect(page.locator('.left .course-card').filter({ hasText: '已回池专业课' })).toHaveCount(1)
  await expect(page.locator('.left .course-card').filter({ hasText: '解锁公共课' })).toHaveCount(1)
  expect(requests).toEqual([])
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(page.locator('.placed')).toHaveCount(4)
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect(requests).toHaveLength(1)
  expect(requests[0]!.body.placements).toEqual(retained)
  await page.reload()
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.placed')).toHaveCount(2)
  await expect(taskCard).toContainText('第 3–4 节')
  await expect(taskCard).toHaveAttribute('draggable', 'true')
  await expect(page.locator('.left .course-card').filter({ hasText: '已回池专业课' })).toHaveCount(1)
})

test('clearing all courses saves an empty timetable before a full solve', async ({ page }) => {
  const requests = await setup(page)
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => requests.length).toBe(2)
  expect(requests[0]!.body.placements).toEqual([])
  expect(requests[1]!.path).toBe('/api/schedules/run')
  await expect(page.getByText(/将保留当前已排的/)).toHaveCount(0)
})

for (const enabled of [false, true]) {
  test(`heavy class priority is optional and submitted when enabled=${enabled}`, async ({ page }) => {
    const requests = await setup(page)
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '排课设置' })
    const checkbox = dialog.getByRole('checkbox', { name: '优先排课多的班级', exact: true })
    await expect(checkbox).not.toBeChecked()
    await dialog.getByText('优先排课多的班级', { exact: true }).click()
    await expect(checkbox).toBeChecked()
    if (!enabled) await dialog.getByText('优先排课多的班级', { exact: true }).click()
    await dialog.screenshot({ path: `test-results/heavy-class-priority-${enabled}.png` })
    await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
    await expect.poll(() => requests.length).toBe(2)
    expect(requests[1]!.body.constraints).toEqual(enabled ? ['优先排课多的班级'] : [])
    await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
  })
}

test('a failed save prevents solving and leaves existing cards available', async ({ page }) => {
  const requests = await setup(page, initial, true)
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByText('启动前检查未通过，本次未启动排课：验收：保存失败', { exact: true })).toBeVisible()
  expect(requests.map(item => item.path)).toEqual(['/api/schedules/save'])
  await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
  await expect(page.getByRole('button', { name: '排课设置', exact: true })).toBeEnabled()
  await expect(page.locator('.middle').getByText('合班课程', { exact: true })).toBeVisible()
})

// Audit every combination of the five visible preferences at the real request boundary.
for (let mask = 0; mask < 32; mask++) {
  test(`constraint audit submits the exact selection for mask=${mask}`, async ({ page }) => {
    const requests = await setup(page)
    const options = ['同课程尽量同天', '连排课程优先', '尽量避免周五下午排课',
      '尽量和历史课表保持一致', '优先排课多的班级']
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '排课设置' })
    for (const [index, option] of options.entries()) {
      const checkbox = dialog.getByRole('checkbox', { name: option, exact: true })
      await expect(checkbox).not.toBeChecked()
      if ((mask & (1 << index)) !== 0) await dialog.getByText(option, { exact: true }).click()
    }
    if (mask === 31) await dialog.screenshot({ path: 'test-results/constraint-audit-all-selected.png' })
    await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
    await expect.poll(() => requests.length).toBe(2)
    expect(requests[1]!.body.constraints).toEqual(options.filter((_, index) => (mask & (1 << index)) !== 0))
  })
}

test('legacy single-class placement is completed and saved for the whole course', async ({ page }) => {
  const requests = await setup(page, initial.filter(item => item.id !== 2))
  await selectClass(page, 'B班')
  await expect(page.locator('.middle').getByText('合班课程', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect((requests[0]!.body.placements as Placement[]).filter(item => item.courseId === 1)).toHaveLength(2)
})

test('starting again immediately after completion keeps the new progress dialog visible', async ({ page }) => {
  await setup(page)
  for (let run = 0; run < 2; run++) {
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
    await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
    await page.getByRole('button', { name: '查看课表', exact: true }).click()
    if (run === 0) await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  }
})

function overlapCandidate() {
  const placements = structuredClone(initial)
  placements[2]!.startUnit = 2
  return { status: 'needs_review', published: false, overlapUnits: 1, rules: { ...rules, allowCourseOverlap: true }, placements,
    overlapDetails: [{ className: 'B班', dayOfWeek: 1, startUnit: 2, endUnit: 2, firstCourse: '合班课程', secondCourse: 'B班占位课' }] }
}

async function launchOverlapCandidate(page: Page) {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible()
}

test('overlap candidate keeps the current timetable until explicitly adopted', async ({ page }) => {
  const requests = await setup(page, initial, false, overlapCandidate())
  await launchOverlapCandidate(page)
  await expect(page.getByText(/全学期仍有 1 个重合课节/)).toBeVisible()
  await expect(page.locator('.candidate-overlaps')).toContainText('合班课程 / B班占位课')
  await page.waitForTimeout(2000)
  await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible()
  expect(requests.filter(item => item.path === '/api/schedules/save')).toHaveLength(1)
  await page.getByRole('button', { name: '不保留此方案', exact: true }).click()
  await selectClass(page, 'B班')
  await expect(page.locator('.schedule-table tbody > tr').nth(2).getByText('B班占位课', { exact: true })).toBeVisible()
  await expect(page.locator('.middle .overlap-part')).toHaveCount(0)
})

test('overlap candidate adoption changes only the workbench before an explicit save', async ({ page }) => {
  const requests = await setup(page, initial, false, overlapCandidate())
  await launchOverlapCandidate(page)
  await page.getByRole('button', { name: '采用此方案', exact: true }).click()
  await selectClass(page, 'B班')
  await expect(page.locator('.middle .overlap-part').first()).toBeVisible()
  expect(requests.filter(item => item.path === '/api/schedules/save')).toHaveLength(1)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  const save = requests.filter(item => item.path === '/api/schedules/save').at(-1)!
  expect(save.body.sourceTaskId).toBe('99')
  expect((save.body.placements as Placement[]).find(p => p.courseId === 2)?.startUnit).toBe(2)
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await selectClass(page, 'B班')
  await expect(page.locator('.middle .overlap-part').first()).toBeVisible()
})

test('overlap candidate only offers connected actions with separated buttons', async ({ page }) => {
  const requests = await setup(page, initial, false, overlapCandidate())
  await launchOverlapCandidate(page)
  await expect(page.getByRole('button', { name: '继续求解', exact: true })).toHaveCount(0)
  await expect(page.locator('.scheduling-status-text')).not.toContainText('继续求解')
  await expect(page.locator('.scheduling-actions button')).toHaveText(['不保留此方案', '采用此方案'])
  for (const viewport of [{ width: 1440, height: 1000 }, { width: 1528, height: 732 }, { width: 1024, height: 600 }]) {
    await page.setViewportSize(viewport)
    const keep = await page.getByRole('button', { name: '不保留此方案', exact: true }).boundingBox()
    const adopt = await page.getByRole('button', { name: '采用此方案', exact: true }).boundingBox()
    expect(keep).not.toBeNull(); expect(adopt).not.toBeNull()
    expect(adopt!.y - keep!.y - keep!.height).toBeGreaterThanOrEqual(12)
    await expect(page.getByRole('button', { name: '采用此方案', exact: true })).toBeInViewport()
  }
  expect(requests.filter(item => item.path === '/api/schedules/run')).toHaveLength(1)
  await page.screenshot({ path: 'test-results/overlap-actions-separated.png', fullPage: true })
})

test('overlap candidate with incomplete data fails without changing the timetable', async ({ page }) => {
  await setup(page, initial, false, { status: 'needs_review', overlapUnits: 1, rules })
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '排课失败', exact: true })).toBeVisible()
  await expect(page.getByText('重合候选信息不完整，请刷新后重试', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '返回设置', exact: true }).click()
  await selectClass(page, 'B班')
  await expect(page.locator('.middle .overlap-part')).toHaveCount(0)
})

test('overlap search uses the server budget for progress and timeout', async ({ page }) => {
  await setup(page, initial, false, { status: 'running', rules, timeoutSeconds: 300 })
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const response = page.waitForResponse(r => new URL(r.url()).pathname === '/api/schedules/tasks/99')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await response
  await page.clock.install()
  await page.clock.fastForward(181000)
  await expect(page.getByRole('heading', { name: '智能排课进行中', exact: true })).toBeVisible()
  await expect(page.locator('.progress-pct')).toHaveText(/6\d(?:\.\d)?%/)
  await page.clock.fastForward(200000)
  await expect(page.getByRole('heading', { name: '排课失败', exact: true })).toBeVisible()
})

for (const [minutes, elapsed, percentage] of [[1, 15, 25], [2, 30, 25], [5, 90, 30], [10, 180, 30]]) {
  test(`progress uses the frozen ${minutes}-minute budget and server elapsed time`, async ({ page }) => {
    const taskRules = { ...rules, solveTimeLimitMinutes: minutes }
    await setup(page, initial, false, { status: 'running', rules: taskRules,
      timeoutSeconds: minutes! * 60, elapsedSeconds: elapsed })
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
    await expect(page.getByRole('progressbar', { name: '排课进度', exact: true })).toHaveAttribute('aria-valuenow', String(percentage))
    await expect(page.locator('.progress-budget')).toHaveText(`最长 ${minutes} 分钟`)
    await expect(page.locator('.scheduling-card')).not.toContainText('已用')
    if (minutes === 5) await page.screenshot({ path: '../local-acceptance/solve-time-20261124/progress-5-minutes.png', fullPage: true, animations: 'disabled' })
    await page.route('**/api/schedules/tasks/99', route => route.fulfill({ json: { code: 0, message: 'success',
      data: { status: 'completed', rules: taskRules, placements: initial, elapsedSeconds: elapsed! + 1 } } }))
    await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
    await expect(page.getByRole('progressbar', { name: '排课进度', exact: true })).toHaveAttribute('aria-valuenow', '100')
  })
}

test('progress refreshes and polls once each second without resetting its clock', async ({ page }) => {
  await setup(page, initial, false, { status: 'running', rules, timeoutSeconds: 300, elapsedSeconds: 0 })
  let reads = 0
  await page.route('**/api/schedules/tasks/99', async route => {
    reads++
    await route.fulfill({ json: { code: 0, message: 'success',
      data: { status: 'running', rules, timeoutSeconds: 300, elapsedSeconds: 0 } } })
  })
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.locator('.progress-budget')).toBeVisible()
  await page.clock.install()
  await page.clock.pauseAt(new Date())
  const baseline = reads
  await page.clock.runFor(1000)
  await expect.poll(() => reads).toBe(baseline + 1)
  await expect(page.locator('.progress-pct')).toHaveText('0.3%')
  await page.clock.runFor(1000)
  await expect.poll(() => reads).toBe(baseline + 2)
  await expect(page.locator('.progress-pct')).toHaveText('0.7%')
})

test('slow polling never overlaps while progress still advances every second', async ({ page }) => {
  await setup(page, initial, false, { status: 'running', rules, timeoutSeconds: 300, elapsedSeconds: 0 })
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.locator('.progress-budget')).toBeVisible()
  const held: import('@playwright/test').Route[] = []
  await page.route('**/api/schedules/tasks/99', route => { held.push(route) })
  await page.clock.install()
  await page.clock.pauseAt(new Date())
  await page.clock.runFor(1000)
  await expect.poll(() => held.length).toBe(1)
  await page.clock.runFor(3000)
  expect(held).toHaveLength(1)
  await expect(page.locator('.progress-pct')).toHaveText('1.3%')
  await held[0]!.fulfill({ json: { code: 0, message: 'success',
    data: { status: 'running', rules, timeoutSeconds: 300, elapsedSeconds: 4 } } })
})
