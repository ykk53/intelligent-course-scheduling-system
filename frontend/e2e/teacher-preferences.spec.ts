import { test, expect, type Locator, type Page } from '@playwright/test'
import { fulfillSemesterFixture } from './semester-fixture'
import type { TeacherPreferenceRequest, TeacherPreferenceSettings } from '../src/api/services/teacher.service'

const semester = '2025-2026-2'
const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 0 }
const roster = [{ id: 11, name: '教师甲' }, { id: 12, name: '教师乙' }]
const courses = [
  { id: 1, name: '偏好验收课程', teacher: '教师甲', classGroup: '验收班', duration: 32, lessonCount: 2, weeks: '1-16' },
  { id: 2, name: '另一课程', teacher: '教师乙', classGroup: '验收班', duration: 32, lessonCount: 2, weeks: '1-16' },
]
async function setup(page: Page, options: { role?: string; empty?: boolean; periods?: number; writable?: boolean } = {}) {
  const state = { saveCode: 0, saveAbort: false, getCode: 0, rosterCode: 0, slowTeacher: 0, malformed: false, wrongScope: false, saves: [] as TeacherPreferenceRequest[],
    persisted: new Map<number, TeacherPreferenceSettings>(), errors: [] as string[] }
  for (const teacher of roster) state.persisted.set(teacher.id, { semester, teacher, slots: [], rules: options.periods === 18
    ? { ...rules, periodCounts: { morning: 6, afternoon: 6, evening: 6 } } : rules,
  version: `version-${teacher.id}`, writable: options.writable ?? true, retainedSlotCount: 0 })
  page.on('pageerror', error => state.errors.push(error.message))
  await page.addInitScript(code => {
    localStorage.setItem('icss_access_token', 'preference-browser-test')
    localStorage.setItem('schedule-semester-selection', code)
  }, semester)
  await page.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: [options.role || 'ADMIN'] }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    if (path === '/api/schedules') data = { placements: [], rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'binding-test' }
    if (path === '/api/teachers') {
      return route.fulfill({ json: { code: state.rosterCode, message: state.rosterCode ? '教师名单读取失败' : 'success', data: options.empty ? [] : roster } })
    }
    if (path === '/api/teachers/preference') {
      if (request.method() === 'GET') {
        const id = Number(url.searchParams.get('teacherId'))
        if (state.slowTeacher === id) await new Promise(resolve => setTimeout(resolve, 600))
        const original = state.persisted.get(id)
        const snapshot = state.malformed ? { ...original, rules: null } : state.wrongScope ? { ...original, semester: 'other-term' } : original
        return route.fulfill({ json: { code: state.getCode, message: state.getCode ? '偏好读取失败' : 'success', data: snapshot } })
      }
      const body = request.postDataJSON() as TeacherPreferenceRequest
      state.saves.push(body)
      if (state.saveAbort) return route.abort('failed')
      if (state.saveCode) return route.fulfill({ json: { code: state.saveCode, message: '偏好已变化，请重新加载', data: null } })
      const previous = state.persisted.get(body.teacherId)
      if (!previous) throw new Error('Unknown teacher')
      const saved = { ...previous, slots: body.slots, version: `${previous.version}-next` }
      state.persisted.set(body.teacherId, saved)
      return route.fulfill({ json: { code: 0, message: 'success', data: saved } })
    }
    return route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await open(page)
  return state
}
function dialog(page: Page) { return page.getByRole('dialog', { name: '教师偏好设置', exact: true }) }
function cell(page: Page, day: string, period: number, state: string) {
  return dialog(page).getByRole('button', { name: `${day}第${period}节：${state}`, exact: true })
}
async function open(page: Page) {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '设置教师偏好', exact: true }).click()
  await expect(dialog(page)).toBeVisible()
}
async function ready(page: Page) { await expect(cell(page, '周一', 1, '无偏好')).toBeVisible() }
async function chooseTeacher(page: Page, name: string) {
  await dialog(page).locator('.el-select__wrapper').click()
  await page.getByRole('option', { name, exact: true }).click()
}
function batchDialog(page: Page) { return page.getByRole('dialog', { name: '批量设置偏好', exact: true }) }
async function boundsOf(locator: Locator) {
  const bounds = await locator.boundingBox()
  if (!bounds) throw new Error('Preference element is not available for dragging')
  return bounds
}
async function dragCells(page: Page, from: [number, number], to: [number, number]) {
  const start = dialog(page).locator(`.pref-cell[data-day="${from[0]}"][data-period="${from[1]}"]`)
  const end = dialog(page).locator(`.pref-cell[data-day="${to[0]}"][data-period="${to[1]}"]`)
  await start.hover()
  const a = await boundsOf(start), b = await boundsOf(end)
  await page.mouse.move(a.x + a.width / 2, a.y + a.height / 2)
  await page.mouse.down()
  await page.mouse.move(b.x + b.width / 2, b.y + b.height / 2, { steps: 8 })
  await page.mouse.up()
}

test('drag selection updates only the chosen rectangle and saves exact teacher slots', async ({ page }) => {
  const state = await setup(page); await ready(page)
  await dialog(page).getByRole('button', { name: '多选', exact: true }).click()
  await expect(dialog(page).getByRole('button', { name: '退出多选', exact: true })).toHaveAttribute('aria-pressed', 'true')
  await dragCells(page, [1, 1], [3, 2])
  await expect(batchDialog(page)).toContainText('已选 6 个时段')
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(6)
  await expect(dialog(page).locator('.pref-cell.prefer')).toHaveCount(0)
  expect(state.saves).toEqual([])
  await batchDialog(page).getByRole('button', { name: '尽量安排', exact: true }).click()
  await expect(batchDialog(page)).toBeHidden()
  await expect(dialog(page).locator('.pref-cell.prefer')).toHaveCount(6)
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(0)
  await expect(cell(page, '周四', 1, '无偏好')).toBeVisible()
  await expect(cell(page, '周一', 3, '无偏好')).toBeVisible()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
  expect(state.saves).toEqual([{ semester, teacherId: 11, version: 'version-11', slots:
    [1, 2].flatMap(period => [1, 2, 3].map(dayOfWeek => ({ dayOfWeek, period, preference: 1 }))),
  }])
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click()
  await expect(dialog(page).locator('.pref-cell.prefer')).toHaveCount(6)
  expect(state.errors).toEqual([])
})

test('reverse drag applies avoid to mixed preferences and preserves cells outside the rectangle', async ({ page }) => {
  const state = await setup(page); await ready(page)
  await cell(page, '周二', 3, '无偏好').click()
  await cell(page, '周五', 1, '无偏好').click()
  await dialog(page).getByRole('button', { name: '多选', exact: true }).click()
  await dragCells(page, [4, 4], [2, 3])
  await expect(batchDialog(page)).toContainText('已选 6 个时段')
  await batchDialog(page).getByRole('button', { name: '避开', exact: true }).click()
  await expect(dialog(page).locator('.pref-cell.forbid')).toHaveCount(6)
  await expect(cell(page, '周二', 3, '避开')).toBeVisible()
  await expect(cell(page, '周四', 4, '避开')).toBeVisible()
  await expect(cell(page, '周五', 1, '尽量安排')).toBeVisible()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
  expect(state.saves[0]?.slots.filter(slot => slot.preference === -1)).toHaveLength(6)
  expect(state.saves[0]?.slots).toContainEqual({ dayOfWeek: 5, period: 1, preference: 1 })
  expect(state.errors).toEqual([])
})

test('cancel and Escape discard only the selection; switching teachers clears multi-select mode', async ({ page }) => {
  const state = await setup(page); await ready(page)
  await dialog(page).getByRole('button', { name: '多选', exact: true }).click()
  await dragCells(page, [1, 1], [2, 2])
  await batchDialog(page).getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(0)
  await expect(dialog(page).getByRole('button', { name: '保存偏好', exact: true })).toBeDisabled()
  const start = cell(page, '周二', 2, '无偏好')
  await start.hover(); await page.mouse.down()
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(1)
  await page.keyboard.press('Escape'); await page.mouse.up()
  await expect(dialog(page)).toBeVisible()
  await expect(batchDialog(page)).toBeHidden()
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(0)
  await dragCells(page, [1, 1], [2, 2])
  await page.keyboard.press('Escape')
  await expect(batchDialog(page)).toBeHidden()
  await expect(dialog(page).getByRole('button', { name: '保存偏好', exact: true })).toBeDisabled()
  await chooseTeacher(page, '教师乙'); await ready(page)
  await expect(dialog(page).getByRole('button', { name: '多选', exact: true })).toHaveAttribute('aria-pressed', 'false')
  await cell(page, '周一', 1, '无偏好').click()
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  expect(state.saves).toEqual([])
  expect(state.errors).toEqual([])
})

test('dragging near the bottom scrolls to include the last configured period', async ({ page }) => {
  const state = await setup(page, { periods: 18 }); await ready(page)
  await dialog(page).getByRole('button', { name: '多选', exact: true }).click()
  const start = cell(page, '周一', 1, '无偏好')
  await start.hover()
  const a = await boundsOf(start), bounds = await boundsOf(dialog(page).locator('.preference-grid-wrap'))
  expect(bounds.y + bounds.height).toBeLessThanOrEqual(page.viewportSize()?.height ?? 720)
  await page.mouse.down()
  await page.mouse.move(a.x + a.width / 2, bounds.y + bounds.height - 5, { steps: 8 })
  await expect(dialog(page).locator('.pref-cell.is-selected[data-period="18"]')).toHaveCount(1)
  await page.mouse.up()
  await expect(batchDialog(page)).toContainText('已选 18 个时段')
  await batchDialog(page).getByRole('button', { name: '避开', exact: true }).click()
  await expect(dialog(page).locator('.pref-cell.forbid')).toHaveCount(18)
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
  expect(state.saves[0]?.slots).toEqual(Array.from({ length: 18 }, (_, index) => ({ dayOfWeek: 1, period: index + 1, preference: -1 })))
  expect(state.errors).toEqual([])
})

test('pointer cancellation and keyboard choice leave multi-select usable', async ({ page }) => {
  const state = await setup(page); await ready(page)
  await dialog(page).getByRole('button', { name: '多选', exact: true }).click()
  const start = cell(page, '周一', 1, '无偏好')
  await start.hover(); await page.mouse.down()
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(1)
  await dialog(page).locator('.preference-grid').dispatchEvent('pointercancel', { pointerId: 1 })
  await page.mouse.up()
  await expect(batchDialog(page)).toBeHidden()
  await expect(dialog(page).locator('.pref-cell.is-selected')).toHaveCount(0)
  await start.focus(); await page.keyboard.press('Enter')
  await expect(batchDialog(page)).toContainText('已选 1 个时段')
  await batchDialog(page).getByRole('button', { name: '尽量安排', exact: true }).click()
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  await dialog(page).getByRole('button', { name: '退出多选', exact: true }).click()
  await cell(page, '周一', 1, '尽量安排').click()
  await expect(cell(page, '周一', 1, '避开')).toBeVisible()
  expect(state.saves).toEqual([])
  expect(state.errors).toEqual([])
})

test('three states save to exact teacher and semester, close/reopen and refresh restore', async ({ page }) => {
  const state = await setup(page)
  await ready(page)
  await cell(page, '周一', 1, '无偏好').click()
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  await cell(page, '周二', 2, '无偏好').click()
  await cell(page, '周二', 2, '尽量安排').click()
  await expect(cell(page, '周二', 2, '避开')).toBeVisible()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
  expect(state.saves).toHaveLength(1)
  expect(state.saves[0]).toEqual({ semester, teacherId: 11, version: 'version-11', slots: [
    { dayOfWeek: 1, period: 1, preference: 1 }, { dayOfWeek: 2, period: 2, preference: -1 },
  ] })
  await dialog(page).getByRole('button', { name: '关闭', exact: true }).click()
  await page.getByRole('button', { name: '设置教师偏好', exact: true }).click()
  await expect(cell(page, '周二', 2, '避开')).toBeVisible()
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await open(page)
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  await expect(cell(page, '周二', 2, '避开')).toBeVisible()
  expect(state.errors).toEqual([])
})

test('teacher switching isolates data and unsaved changes require an explicit decision', async ({ page }) => {
  const state = await setup(page); await ready(page)
  await cell(page, '周一', 1, '无偏好').click()
  await chooseTeacher(page, '教师乙')
  await expect(page.getByText('尚有未保存的教师偏好，是否放弃这些修改？')).toBeVisible()
  await page.getByRole('button', { name: '继续编辑', exact: true }).click()
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  await expect(dialog(page).locator('.el-select__selected-item').filter({ hasText: '教师甲' })).toBeVisible()
  await chooseTeacher(page, '教师乙')
  await page.getByRole('button', { name: '放弃修改', exact: true }).click()
  await ready(page)
  await expect(dialog(page).locator('.el-select__selected-item').filter({ hasText: '教师乙' })).toBeVisible()
  await cell(page, '周三', 3, '无偏好').click()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师乙 的教师偏好', { exact: true })).toBeVisible()
  await chooseTeacher(page, '教师甲'); await ready(page)
  expect(state.persisted.get(11)?.slots).toEqual([])
  expect(state.saves[0]?.teacherId).toBe(12)
})

test('business rejection preserves edits and never displays local success', async ({ page }) => {
  const state = await setup(page); await ready(page); state.saveCode = 4002
  await cell(page, '周一', 1, '无偏好').click()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(dialog(page).getByRole('alert')).toContainText('偏好已变化，请重新加载')
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  await expect(dialog(page)).toContainText('有未保存的修改')
  await expect(page.getByText(/已保存.*教师偏好|本地模式/)).toHaveCount(0)
  state.saveCode = 0
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
})

test('network failure preserves edits; close cancellation and retry work', async ({ page }) => {
  const state = await setup(page); await ready(page); state.saveAbort = true
  await cell(page, '周一', 1, '无偏好').click()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(dialog(page).getByRole('alert')).toBeVisible()
  await expect(cell(page, '周一', 1, '尽量安排')).toBeVisible()
  await dialog(page).getByRole('button', { name: '关闭', exact: true }).click()
  await page.getByRole('button', { name: '继续编辑', exact: true }).click()
  await expect(dialog(page)).toBeVisible()
  state.saveAbort = false
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
})

test('red can be cleared back to neutral and persisted as removal', async ({ page }) => {
  const state = await setup(page); await ready(page)
  for (let step = 0; step < 3; step++) await dialog(page).locator('.pref-cell').first().click()
  await expect(cell(page, '周一', 1, '无偏好')).toBeVisible()
  await expect(dialog(page).getByRole('button', { name: '保存偏好', exact: true })).toBeDisabled()
  const initial = state.persisted.get(11)
  if (!initial) throw new Error('Missing fixture')
  initial.slots = [{ dayOfWeek: 1, period: 1, preference: -1 }]
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click()
  await cell(page, '周一', 1, '避开').click()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
  expect(state.saves[0]?.slots).toEqual([])
})

test('load failure blocks editing and retry loads actual settings', async ({ page }) => {
  const state = await setup(page); await ready(page); state.getCode = 5000
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click()
  await expect(dialog(page).getByRole('alert')).toContainText('偏好读取失败')
  await expect(dialog(page).getByRole('button', { name: '保存偏好', exact: true })).toBeDisabled()
  await expect(dialog(page).locator('.pref-cell')).toHaveCount(0)
  state.getCode = 0
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click(); await ready(page)
})

test('ordinary user has readable settings and no save authority', async ({ page }) => {
  const state = await setup(page, { role: 'USER' }); await ready(page)
  await expect(dialog(page).getByRole('button', { name: '多选', exact: true })).toBeDisabled()
  await expect(cell(page, '周一', 1, '无偏好')).toBeDisabled()
  await expect(dialog(page).getByRole('button', { name: '保存偏好', exact: true })).toHaveCount(0)
  expect(state.saves).toEqual([])
})

test('historical settings stay read only even for admin', async ({ page }) => {
  await setup(page, { writable: false }); await ready(page)
  await expect(dialog(page).getByRole('button', { name: '多选', exact: true })).toBeDisabled()
  await expect(dialog(page)).toContainText('历史学期的教师偏好仅供查看')
  await expect(cell(page, '周一', 1, '无偏好')).toBeDisabled()
})

test('empty teacher roster is explicit and does not allow saving', async ({ page }) => {
  await setup(page, { empty: true })
  await expect(dialog(page)).toContainText('该学期暂无可设置偏好的教师')
  await expect(dialog(page).getByRole('button', { name: '保存偏好', exact: true })).toBeDisabled()
})

test('configured eighteen periods and keyboard cycling work', async ({ page }) => {
  await setup(page, { periods: 18 }); await ready(page)
  await expect(dialog(page).locator('.pref-cell')).toHaveCount(90)
  const last = cell(page, '周五', 18, '无偏好')
  await last.focus(); await page.keyboard.press('Enter')
  await expect(cell(page, '周五', 18, '尽量安排')).toBeVisible()
  await page.keyboard.press('Space')
  await expect(cell(page, '周五', 18, '避开')).toBeVisible()
})

test('incomplete or cross-semester responses cannot populate an editable grid', async ({ page }) => {
  const state = await setup(page); await ready(page)
  state.malformed = true
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click()
  await expect(dialog(page).getByRole('alert')).toContainText('教师偏好数据不完整或范围已变化')
  await expect(dialog(page).locator('.pref-cell')).toHaveCount(0)
  state.malformed = false; state.wrongScope = true
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click()
  await expect(dialog(page).getByRole('alert')).toContainText('教师偏好数据不完整或范围已变化')
  state.wrongScope = false
  await dialog(page).getByRole('button', { name: '重新加载', exact: true }).click(); await ready(page)
  expect(state.errors).toEqual([])
})

test('a delayed teacher load after closing cannot refill a different teacher', async ({ page }) => {
  const state = await setup(page); await ready(page); state.slowTeacher = 12
  await chooseTeacher(page, '教师乙')
  await expect(dialog(page).getByRole('status')).toContainText('正在加载')
  await dialog(page).getByRole('button', { name: '关闭', exact: true }).click()
  await expect(dialog(page)).toBeHidden()
  state.slowTeacher = 0
  await page.getByRole('button', { name: '设置教师偏好', exact: true }).click(); await ready(page)
  await chooseTeacher(page, '教师甲'); await ready(page)
  await cell(page, '周一', 1, '无偏好').click()
  await dialog(page).getByRole('button', { name: '保存偏好', exact: true }).click()
  await expect(page.getByText('已保存 教师甲 的教师偏好', { exact: true })).toBeVisible()
  expect(state.saves[0]?.teacherId).toBe(11)
  expect(state.errors).toEqual([])
})
