import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { ScheduleRules } from '../src/types/systemSettings'

const initialRules: ScheduleRules = { periodCounts: { morning: 6, afternoon: 6, evening: 6 }, allowCourseOverlap: true, allowCrossPeriod: false, version: 2, solveTimeLimitMinutes: 2 }
const courses = [
  { id: 1, name: '设置验证课程甲', teacher: '测试教师甲', classGroup: '测试班', duration: 32, lessonCount: 2 },
  { id: 2, name: '设置验证课程乙', teacher: '测试教师乙', classGroup: '测试班', duration: 32, lessonCount: 2 },
]
const placements = [
  { id: 1, courseId: 1, className: '测试班', day: '周一', startUnit: 1, span: 2, roomName: '测试教室甲' },
  { id: 2, courseId: 2, className: '测试班', day: '周一', startUnit: 1, span: 2, roomName: '测试教室乙' },
]

async function setup(page: Page, role = 'ADMIN', fixturePlacements = placements) {
  let rules = structuredClone(initialRules)
  let savedPlacements = structuredClone(fixturePlacements)
  let sourceTaskId = '91'
  const writes: unknown[] = []
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'browser-test-token')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())

    if (url.pathname === '/api/semesters') {
      await route.fulfill({ json: { code: 0, message: 'success', data: { version: 0, currentSemesterCode: '2025-2026-2', semesters: [
        { id: 1, code: '2024-2025-2', name: '2024-2025 学年第二学期', startDate: '2025-02-01', endDate: '2025-07-31', needsSchedule: false, hidden: false, hasSavedSchedule: false },
        { id: 2, code: '2025-2026-1', name: '2025-2026 学年第一学期', startDate: '2025-09-01', endDate: '2026-01-31', needsSchedule: false, hidden: false, hasSavedSchedule: false },
        { id: 3, code: '2025-2026-2', name: '2025-2026 学年第二学期', startDate: '2026-02-01', endDate: '2026-07-31', needsSchedule: true, hidden: false, hasSavedSchedule: true },
      ] } } }); return
    }
    if (!url.pathname.startsWith('/api/')) { await route.continue(); return }
    let data: unknown = null
    if (url.pathname === '/api/schedules/drafts/participation-preview') {
      await route.fulfill({ json: { code: 0, message: 'success', data: { version: 'participation-fixture', courses: [] } } }); return
    }
    if (url.pathname === '/api/auth/me') data = { userId: 1, username: 'browser-test', roles: [role] }
    else if (url.pathname === '/api/system/settings') {
      if (route.request().method() === 'PUT') {
        const payload = route.request().postDataJSON() as ScheduleRules
        writes.push(payload)
        rules = { ...payload, version: rules.version + 1 }
      }
      data = rules
    } else if (url.pathname === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    else if (url.pathname === '/api/schedules') data = { placements: savedPlacements, rules, sourceTaskId, supportedConstraints: ['同教师不同课程尽量相邻天'] }
    else if (url.pathname === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'fixture' }
    else if (url.pathname === '/api/schedules/run') {
      writes.push(route.request().postDataJSON())
      data = { taskId: '92' }
    } else if (url.pathname === '/api/schedules/tasks/92') {
      data = { status: 'completed', rules, placements: placements.map(({ id, courseId, className, day, startUnit, span }) =>
        ({ id, courseId, className, day, startUnit, span })) }
    }
    else if (url.pathname === '/api/schedules/save') {
      const payload = route.request().postDataJSON()
      writes.push(payload); savedPlacements = payload.placements; sourceTaskId = payload.sourceTaskId || sourceTaskId
      data = { scheduleId: 'manual-1' }
    }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  return writes
}

test('solve time sits below cross-period rules and is applied only after saving', async ({ page }) => {
  const writes = await setup(page)
  await page.goto('/settings')
  const row = page.locator('.solve-time-row')
  await expect(row.getByRole('heading', { name: '最长求解时间', exact: true })).toBeVisible()
  const previousRow = row.locator('xpath=preceding-sibling::*[1]')
  await expect(previousRow).toContainText('允许跨时间段排课')
  const select = page.locator('.solve-time-controls .el-select')
  await select.click()
  await page.getByRole('option', { name: '5 分钟', exact: true }).click()
  expect(writes).toHaveLength(0)
  await page.getByRole('button', { name: '取消修改', exact: true }).click()
  await expect(page.locator('.solve-time-controls .el-select')).toContainText('2 分钟（默认）')
  await select.click()
  await page.getByRole('option', { name: '5 分钟', exact: true }).click()
  await page.getByRole('button', { name: '保存规则', exact: true }).click()
  await page.getByRole('button', { name: '我知道了', exact: true }).click()
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({ solveTimeLimitMinutes: 5, version: 2 })
  await page.reload()
  await expect(page.locator('.solve-time-controls .el-select')).toContainText('5 分钟')
  await page.screenshot({ path: 'test-results/solve-time-settings.png', fullPage: true })
})

test('custom solve time keeps unsaved edits after a failure and restores the default', async ({ page }) => {
  const writes = await setup(page)
  await page.goto('/settings')
  const select = page.locator('.solve-time-controls .el-select')
  await select.click()
  await page.getByRole('option', { name: '自定义', exact: true }).click()
  const input = page.getByRole('spinbutton', { name: '自定义求解分钟数', exact: true })
  await input.fill('3')
  await input.press('Tab')
  await page.route('**/api/system/settings', async route => {
    if (route.request().method() === 'PUT') {
      await route.fulfill({ json: { code: 4002, message: '验收：规则版本已改变', data: null } }); return
    }
    await route.fallback()
  })
  await page.getByRole('button', { name: '保存规则', exact: true }).click()
  await expect(page.getByText('验收：规则版本已改变', { exact: true })).toBeVisible()
  await expect(input).toHaveValue('3')
  expect(writes).toHaveLength(0)
  await page.getByRole('button', { name: '恢复默认', exact: true }).click()
  await expect(page.locator('.solve-time-controls .el-select')).toContainText('2 分钟（默认）')
})

test('older backends leave solve time disabled without inventing unsaved rules', async ({ page }) => {
  await setup(page)
  await page.route('**/api/system/settings', route => {
    const { solveTimeLimitMinutes: _, ...oldRules } = initialRules
    void _
    return route.fulfill({ json: { code: 0, message: 'success', data: oldRules } })
  })
  await page.goto('/settings')
  await expect(page.getByRole('combobox', { name: '最长求解时间', exact: true })).toBeDisabled()
  await expect(page.getByRole('button', { name: '保存规则', exact: true })).toBeDisabled()
})

const teacherAdjacentOption = '同教师不同课程尽量相邻天'

test('teacher course adjacency stays hidden when the backend does not advertise support', async ({ page }) => {
  const writes = await setup(page)
  await page.addInitScript(option => {
    localStorage.setItem('schedule-settings:browser-test:2025-2026-2', JSON.stringify({ constraints: [option] }))
  }, teacherAdjacentOption)
  await page.route('**/api/schedules?*', route => route.fulfill({ json: { code: 0, message: 'success',
    data: { placements, rules: initialRules, sourceTaskId: '91' } } }))
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).toHaveCount(0)
  await expect(dialog.getByText('同课程尽量同天', { exact: true })).toBeVisible()
  await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
  expect(writes[1]).toMatchObject({ constraints: [] })
})

test('teacher course adjacency is opt-in, explained and remembered after reload without writes', async ({ page }) => {
  const writes = await setup(page)
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  let dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).not.toBeChecked()
  await expect(dialog.locator('.el-checkbox').filter({ hasText: teacherAdjacentOption })).toHaveAttribute('title', /同一天或相邻几天/)
  await dialog.getByText(teacherAdjacentOption, { exact: true }).click()
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).toBeChecked()
  await page.reload()
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).toBeChecked()
  await dialog.getByText(teacherAdjacentOption, { exact: true }).click()
  await page.reload()
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(page.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).not.toBeChecked()
  expect(writes).toEqual([])
})

test('teacher course adjacency and existing preferences reach the same scheduling request', async ({ page }) => {
  const writes = await setup(page)
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
  for (const option of [teacherAdjacentOption, '同课程尽量同天', '连排课程优先']) {
    await dialog.getByText(option, { exact: true }).click()
  }
  await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
  expect(writes[1]).toMatchObject({ constraints: expect.arrayContaining([teacherAdjacentOption, '同课程尽量同天', '连排课程优先']) })
  await page.getByRole('button', { name: '查看课表', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).toBeChecked()
})

test('failed scheduling keeps teacher course adjacency available for retry and reload', async ({ page }) => {
  await setup(page)
  await page.route('**/api/schedules/run', route => route.fulfill({ json: { code: 4002, message: '验收：暂时无法排课', data: null } }))
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
  await dialog.getByText(teacherAdjacentOption, { exact: true }).click()
  await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByText('验收：暂时无法排课', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).toBeChecked()
  await expect(dialog.getByRole('button', { name: '启动智能排课', exact: true })).toBeEnabled()
  await page.reload()
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(dialog.getByRole('checkbox', { name: teacherAdjacentOption, exact: true })).toBeChecked()
})

test('admin drafts, cancels, saves and reloads global rules', async ({ page }) => {
  const writes = await setup(page)
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/settings')
  const morning = page.locator('.period-item').first().getByRole('spinbutton')
  await expect(morning).toHaveValue('6')
  await morning.fill('5')
  await morning.press('Tab')
  expect(writes).toHaveLength(0)
  await page.getByRole('button', { name: '取消修改', exact: true }).click()
  await expect(morning).toHaveValue('6')
  await morning.fill('5')
  await morning.press('Tab')
  await page.getByRole('button', { name: '保存规则', exact: true }).click()
  const notice = page.getByRole('dialog', { name: '排课规则已保存', exact: true })
  await expect(notice).toBeVisible()
  await expect(notice).toContainText('最长求解时间从下一次启动排课起生效，包括补排')
  await expect(notice).toContainText('正在运行的任务保持原时长')
  await expect(notice).toContainText('时段节数、重合及跨段规则将在清空已排课程后的下一次全量重排时生效')
  await page.screenshot({ path: 'test-results/settings-rule-save-notice.png', fullPage: true, animations: 'disabled' })
  await notice.getByRole('button', { name: '我知道了', exact: true }).click()
  await expect(notice).not.toBeVisible()
  expect(writes).toHaveLength(1)
  expect(writes[0]).toMatchObject({ periodCounts: { morning: 5, afternoon: 6, evening: 6 }, version: 2 })
  await page.reload()
  await expect(morning).toHaveValue('5')
  await page.waitForLoadState('networkidle')
  await expect(page.locator('.setting-card-head .el-tag')).toHaveText('共 17 节')
  await page.screenshot({ path: 'test-results/settings-admin.png', fullPage: true })
  expect(errors).toEqual([])
})

test('ordinary users see read-only rules and can keep a local shortcut preference', async ({ page }) => {
  const writes = await setup(page, 'USER')
  await page.goto('/settings')
  await expect(page.getByText('当前账号可查看排课规则，修改需要管理员权限。')).toBeVisible()
  await expect(page.getByRole('spinbutton').first()).toBeDisabled()
  await page.getByRole('button', { name: '排课助手设置', exact: true }).click()
  const toggle = page.getByRole('switch')
  await expect(toggle).toBeChecked()
  await page.locator('.setting-switch').click()
  await expect(toggle).not.toBeChecked()
  await page.reload()
  await page.getByRole('button', { name: '排课助手设置', exact: true }).click()
  await expect(toggle).not.toBeChecked()
  expect(writes).toHaveLength(0)
})

test('eighteen-period timetable renders every overlapping course and exports both', async ({ page }) => {
  const writes = await setup(page)
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.schedule-table tbody > tr')).toHaveCount(18)
  const firstCell = page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').first()
  await expect(firstCell.getByText('设置验证课程甲', { exact: true })).toBeVisible()
  await expect(firstCell.getByText('设置验证课程乙', { exact: true })).toBeVisible()
  const blockedDrop = await page.evaluateHandle(() => {
    const transfer = new DataTransfer()
    transfer.setData('payload', JSON.stringify({ courseId: 2, placementId: 2, fromClassName: '测试班' }))
    return transfer
  })
  await page.locator('.schedule-table tbody > tr').nth(5).locator('td.drop-cell').first().dispatchEvent('drop', { dataTransfer: blockedDrop })
  await expect(page.getByText('目标时段超出节次范围，或连课跨越了禁止跨越的时间段', { exact: true })).toBeVisible()
  await firstCell.getByText('设置验证课程甲', { exact: true }).dblclick()
  await expect(firstCell.getByText('设置验证课程甲', { exact: true })).toHaveCount(0)
  await expect(firstCell.getByText('设置验证课程乙', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(firstCell.getByText('设置验证课程甲', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect(writes[0]).toMatchObject({ sourceTaskId: '91', rulesVersion: 2, placements })
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.locator('.pdf-grid').getByText(/设置验证课程甲/)).toBeVisible()
  await expect(page.locator('.pdf-grid').getByText(/设置验证课程乙/)).toBeVisible()
  await expect(page.locator('.el-message')).toHaveCount(0, { timeout: 6000 })
  await expect(page.locator('.export-page')).toHaveCSS('opacity', '1')
  await page.screenshot({ path: 'test-results/settings-overlap-export.png', fullPage: true })
  expect(errors).toEqual([])
})

test('only the actual partial overlap is red in the workbench and exported timetable', async ({ page }) => {
  await setup(page,'ADMIN',[
    { ...placements[0]!, startUnit: 1, span: 3 },
    { ...placements[1]!, startUnit: 3, span: 2 },
  ])
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  const rows = page.locator('.schedule-table tbody > tr')
  await expect(rows).toHaveCount(18)
  await expect(rows.nth(0).locator('.overlap-part')).toHaveCount(0)
  await expect(rows.nth(1).locator('.overlap-part')).toHaveCount(0)
  await expect(rows.nth(2).locator('.overlap-part')).toHaveCount(2)
  await expect(rows.nth(3).locator('.overlap-part')).toHaveCount(0)
  await expect(rows.nth(2).locator('.overlap-part').first()).toHaveCSS('background-color','rgb(254, 242, 242)')
  const lastRedBottom = await rows.nth(2).locator('.overlap-part').last().evaluate(element => element.getBoundingClientRect().bottom)
  const nextRowTop = await rows.nth(3).evaluate(element => element.getBoundingClientRect().top)
  expect(lastRedBottom).toBeLessThanOrEqual(nextRowTop)
  await expect(page.locator('.workbench')).toHaveCSS('opacity','1')
  await page.screenshot({ path: 'test-results/partial-overlap-workbench.png', fullPage: true })
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  const printRows = page.locator('.pdf-grid tbody > tr')
  await expect(printRows.nth(0).locator('td.conflict')).toHaveCount(0)
  await expect(printRows.nth(1).locator('td.conflict')).toHaveCount(1)
  await expect(printRows.nth(2).locator('td.conflict')).toHaveCount(0)
  await expect(printRows.nth(1).locator('td.conflict')).toContainText('设置验证课程甲')
  await expect(printRows.nth(1).locator('td.conflict')).toContainText('设置验证课程乙')
  await expect(page.locator('.el-message')).toHaveCount(0, { timeout: 6000 })
  await expect(page.locator('.export-page')).toHaveCSS('opacity','1')
  await page.screenshot({ path: 'test-results/partial-overlap-export.png', fullPage: true })
})

test('Tab respects editable content, modifiers and the local preference', async ({ page }) => {
  await setup(page)
  await page.goto('/settings')
  await expect(page.getByRole('spinbutton').first()).toBeEnabled()
  await page.evaluate(() => (document.activeElement as HTMLElement)?.blur())
  await page.keyboard.press('Tab')
  await expect(page.locator('.agent-sidebar')).toHaveClass(/is-open/)
  await page.keyboard.press('Shift+Tab')
  await expect(page.locator('.agent-sidebar')).toHaveClass(/is-open/)
  await page.evaluate(() => {
    const editable = document.createElement('div')
    editable.id = 'shortcut-editable-test'
    editable.contentEditable = 'true'
    document.body.appendChild(editable)
    editable.focus()
  })
  await page.keyboard.press('Tab')
  await expect(page.locator('.agent-sidebar')).toHaveClass(/is-open/)
  await page.evaluate(() => document.getElementById('shortcut-editable-test')?.remove())
  await page.getByRole('button', { name: '收起面板', exact: true }).click()
  await page.getByRole('button', { name: '排课助手设置', exact: true }).click()
  await page.locator('.setting-switch').click()
  await page.evaluate(() => (document.activeElement as HTMLElement)?.blur())
  await page.keyboard.press('Tab')
  await expect(page.locator('.agent-sidebar')).not.toHaveClass(/is-open/)
})

test('roomless scheduling launches, polls, saves and exports without classroom controls', async ({ page }) => {
  const writes = await setup(page)
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '排课设置' })
  await expect(dialog.locator('.setting-title')).toHaveText(['1. 时间安排', '2. 约束条件', '3. 教师偏好', '4. 理论实验绑定设置', '5. 不参与排课的课程', '6. 其他特殊要求'])
  await expect(dialog.getByText('教室资源', { exact: true })).toHaveCount(0)
  await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '查看课表', exact: true }).click()
  expect(writes[0]).toMatchObject({ placements })
  expect(writes[1]).toMatchObject({ semester: '2025-2026-2' })
  expect(writes[1]).not.toHaveProperty('classrooms')
  await expect(page.locator('.panel').getByText(/上课地点/)).toHaveCount(0)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect(writes[2]).toMatchObject({ sourceTaskId: '92', rulesVersion: 2 })
  expect(JSON.stringify(writes[2])).not.toContain('roomName')
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.locator('.pdf-grid').getByText(/设置验证课程甲/)).toBeVisible()
  await expect(page.locator('.pdf-grid').getByText(/设置验证课程乙/)).toBeVisible()
  expect(errors).toEqual([])
})

test('drag ignores old shared classroom text while preserving it for saved timetable compatibility', async ({ page }) => {
  const legacy = placements.map(placement => ({ ...placement, roomName: '同一旧地点' }))
  const writes = await setup(page, 'ADMIN', legacy)
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  const target = page.locator('.schedule-table tbody > tr').nth(1).locator('td.drop-cell').first()
  const transfer = await page.evaluateHandle(() => {
    const data = new DataTransfer()
    data.setData('payload', JSON.stringify({ courseId: 2, placementId: 2, fromClassName: '测试班' }))
    return data
  })
  await target.dispatchEvent('drop', { dataTransfer: transfer })
  await expect(target.getByText('设置验证课程乙', { exact: true })).toBeVisible()
  await expect(page.getByText('教室时间冲突，无法放置', { exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect(writes[0]).toMatchObject({ placements: [legacy[0], { ...legacy[1], startUnit: 2 }] })
})
