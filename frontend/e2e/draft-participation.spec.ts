import { fulfillSemesterFixture } from './semester-fixture'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { Placement } from '../src/types/domain'
import type { ScheduleDraftDetail } from '../src/api/services/schedule.service'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const p = (id: number, day = '周二'): Placement => ({ id, courseId: id, className: '甲班', day, startUnit: id === 1 ? 1 : 5, span: 2 })
const empty = (slot: number): ScheduleDraftDetail => ({ slot, name: null, version: 0, updatedAt: null, courseCount: 0, valid: true, invalidReason: null, placements: [], rules })
const scheme = (slot: number, ids = [1, 2]): ScheduleDraftDetail => ({ ...empty(slot), id: 100 + slot, name: `方案备份${slot}`, version: 1,
  updatedAt: '2026-10-27T10:00:00', courseCount: ids.length, placements: ids.map(id => p(id)), participatingCourseIds: ids,
  bindings: { courses: [], version: 'bindings' } })

async function setup(page: Page, options: { multiple?: boolean; role?: string; sameNames?: boolean; combined?: boolean; bound?: boolean } = {}) {
  let version = 1
  let saved = [p(2, '周一')]
  const excluded = new Set(options.multiple ? [1, 2] : [1])
  const writes: { path: string; body: Record<string, unknown> }[] = []
  const errors: string[] = []
  const failures = { preview: false, save: false, draft: false, network: false }
  const slots = [scheme(1), scheme(2, [2]), empty(3)]
  const pair = { theoryCourseId: 1, labCourseId: 2, courseName: 'GIS开发大赛实训', teachingClass: '教学班1', teacher: '教师1',
    classGroup: '甲班', theoryUnits: 2, labUnits: 2, totalUnits: 4, automatic: false, bound: true }
  if (options.bound) slots[0]!.bindings = { courses: [pair], version: 'restored-bindings' }
  if (options.combined) slots[0]!.placements.push({ ...p(1), id: 11, className: '乙班' })
  const courses = () => [1, 2].map(id => ({ id, name: id === 1 || options.sameNames ? 'GIS开发大赛实训' : '数学', teacher: `教师${id}`,
    classGroup: id === 1 && options.combined ? '甲班;乙班' : '甲班', lessonCount: 2, duration: 32,
    courseCode: `GIS00${id}`, teachingClass: `教学班${id}`, weeklyScheduled: !excluded.has(id) }))
  const exclusionCourses = () => courses().map(c => ({ courseId: c.id, courseName: c.name, courseCode: c.courseCode,
    teacher: c.teacher, classGroup: c.classGroup, teachingClass: c.teachingClass, excluded: excluded.has(c.id), automatic: false }))
  page.on('pageerror', e => errors.push(e.message))
  await page.addInitScript(() => { localStorage.setItem('icss_access_token', 'participation-test'); localStorage.setItem('schedule-semester-selection', '2025-2026-2') })
  await page.route('**/api/**', async route => {
    if (new URL(route.request().url()).pathname === '/api/semesters') return fulfillSemesterFixture(route)
    const request = route.request(), pathname = new URL(request.url()).pathname
    if (!pathname.startsWith('/api/')) return route.continue()
    let data: unknown = null, code = 0, message = 'success'
    if (pathname === '/api/auth/me') data = { userId: 1, username: 'test', roles: [options.role || 'ADMIN'] }
    if (pathname === '/api/system/settings') data = rules
    if (pathname === '/api/courses') data = { records: courses(), total: 2, page: 1, pageSize: 1000 }
    if (pathname === '/api/schedules/theory-lab-bindings') data = { courses: options.bound && !excluded.has(1) ? [pair] : [], version: 'bindings' }
    if (pathname === '/api/schedules/exclusions') data = { version: String(version), courses: exclusionCourses() }
    if (pathname === '/api/schedules') data = { placements: saved, rules }
    if (pathname === '/api/schedules/drafts') data = slots
    if (pathname === '/api/schedules/drafts/participation-preview') {
      if (failures.network) { await route.abort('failed'); return }
      if (failures.preview) { code = 4002; message = '受影响课程加载失败，请重试' }
      else {
        const body = request.postDataJSON()
        const ids = new Set<number>([...(body.participatingCourseIds || []), ...body.placements.map((p: Placement) => p.courseId)])
        data = { version: String(version), courses: exclusionCourses().filter(c => ids.has(c.courseId) && c.excluded) }
      }
    }
    if (/\/drafts\/\d+$/.test(pathname)) {
      const slot = Number(pathname.split('/').at(-1))
      if (request.method() === 'GET') data = slots[slot - 1]
      else {
        const body = request.postDataJSON(); writes.push({ path: pathname, body })
        if (failures.draft) { code = 4002; message = '方案保存失败，请重试' }
        else if (body.exclusionsVersion !== String(version)) { code = 4002; message = '课程或不参与排课名单已变化，请重新确认受影响课程后保存' }
        else {
          for (const id of body.confirmedParticipationCourseIds || []) excluded.delete(id)
          version++
          slots[slot - 1] = { ...scheme(slot), placements: body.placements, participatingCourseIds: body.participatingCourseIds,
            name: body.name, version: (slots[slot - 1]?.version || 0) + 1 }
          data = slots[slot - 1]
        }
      }
    }
    if (pathname === '/api/schedules/save') {
      const body = request.postDataJSON(); writes.push({ path: pathname, body })
      if (failures.save) { code = 4002; message = '保存失败，请重试' }
      else if (body.exclusionsVersion !== String(version)) { code = 4002; message = '课程或不参与排课名单已变化，请重新确认受影响课程后保存' }
      else { for (const id of body.confirmedParticipationCourseIds || []) excluded.delete(id); version++; saved = body.placements; data = { scheduleId: 'saved' } }
    }
    await route.fulfill({ json: { code, message, data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return { writes, excluded, failures, slots, errors, saved: () => saved, changeExclusions: () => { excluded.add(2); version++ },
    restoreElsewhere: () => { excluded.delete(1); version++ } }
}
async function open(page: Page, mode: 'apply' | 'save' = 'apply') {
  if (mode === 'apply') await page.getByRole('button', { name: '方案草稿', exact: true }).click()
  else { await page.locator('.toolbar .el-dropdown__caret-button').click(); await page.getByRole('menuitem', { name: '保存到方案', exact: true }).click() }
  return page.getByRole('dialog', { name: '方案草稿', exact: true })
}
async function apply(page: Page, slot = 0) {
  const dialog = await open(page)
  await dialog.getByRole('button', { name: '应用', exact: true }).nth(slot).click()
  const replace = page.getByRole('dialog', { name: '应用方案', exact: true })
  await expect.poll(async () => await replace.isVisible() || !await dialog.isVisible()).toBe(true)
  if (await replace.isVisible()) await replace.getByRole('button', { name: '应用并替换', exact: true }).click()
  await expect(dialog).not.toBeVisible()
}
const confirmation = (page: Page) => page.getByRole('dialog', { name: '恢复课程参与排课', exact: true })
async function beginDraftSave(page: Page) {
  const dialog = await open(page, 'save')
  await dialog.getByRole('button', { name: '保存到此方案', exact: true }).nth(2).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await naming.getByRole('textbox').fill('恢复课程备份')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(confirmation(page)).toBeVisible()
  return dialog
}

test('applying restores course only in workbench and keeps server untouched', async ({ page }) => {
  const state = await setup(page); await apply(page)
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await expect(page.locator('.draft-pending')).toContainText('1 门课程待恢复参与排课')
  expect(state.excluded.has(1)).toBe(true); expect(state.writes).toHaveLength(0); expect(state.errors).toEqual([])
})
for (const action of ['取消', '关闭此对话框'] as const) test(`cancel restoration using ${action} leaves workbench and exclusions intact`, async ({ page }) => {
  const state = await setup(page); await apply(page)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page)).toContainText('GIS开发大赛实训')
  await confirmation(page).getByRole('button', { name: action, exact: true }).click()
  await expect(confirmation(page)).not.toBeVisible(); await expect(page.locator('.middle .placed')).toHaveCount(2)
  expect(state.writes).toHaveLength(0); expect(state.excluded.has(1)).toBe(true)
})
test('confirm restores listed courses and commits timetable, refresh preserves both', async ({ page }) => {
  const state = await setup(page); await apply(page)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  for (const value of ['GIS开发大赛实训', 'GIS001', '教学班1', '教师1']) await expect(confirmation(page)).toContainText(value)
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  expect(state.excluded.has(1)).toBe(false); expect(state.saved()).toHaveLength(2)
  expect(state.writes[0]?.body.confirmedParticipationCourseIds).toEqual([1])
  await page.reload(); await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click(); await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.middle .placed')).toHaveCount(2); expect(state.errors).toEqual([])
})
test('failed save preserves pending restoration and retry asks for confirmation again', async ({ page }) => {
  const state = await setup(page); await apply(page); state.failures.save = true
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.getByText('保存失败，请重试', { exact: true })).toBeVisible()
  expect(state.excluded.has(1)).toBe(true); await expect(page.locator('.draft-pending')).toBeVisible()
  state.failures.save = false; await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page)).toBeVisible()
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
})
test('preview failure blocks mutations and retry can load the list', async ({ page }) => {
  const state = await setup(page); await apply(page); state.failures.preview = true
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('受影响课程加载失败，请重试', { exact: true })).toBeVisible(); expect(state.writes).toHaveLength(0)
  state.failures.preview = false; await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page)).toBeVisible()
})
test('network failure preserves state without writes', async ({ page }) => {
  const state = await setup(page); await apply(page); state.failures.network = true
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.el-message--error')).toBeVisible(); expect(state.writes).toHaveLength(0); expect(state.excluded.has(1)).toBe(true)
})
test('concurrent list change rejects stale confirmation and next save shows fresh affected courses', async ({ page }) => {
  const state = await setup(page); await apply(page)
  await page.getByRole('button', { name: '保存修改', exact: true }).click(); await expect(confirmation(page)).toBeVisible()
  state.changeExclusions(); await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.getByText('课程或不参与排课名单已变化，请重新确认受影响课程后保存', { exact: true })).toBeVisible()
  expect(state.excluded.size).toBe(2)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page)).toContainText('共 2 门课程')
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0); expect(state.excluded.size).toBe(0)
})
test('cancel saving a draft keeps exclusion and draft slots unchanged', async ({ page }) => {
  const state = await setup(page); await apply(page); await beginDraftSave(page)
  await confirmation(page).getByRole('button', { name: '取消', exact: true }).click()
  expect(state.slots[2]?.name).toBeNull(); expect(state.writes).toHaveLength(0); expect(state.excluded.has(1)).toBe(true)
})
test('saving draft confirms scope but leaves saved timetable until explicit current save', async ({ page }) => {
  const state = await setup(page); await apply(page); const dialog = await beginDraftSave(page)
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(dialog.getByText('恢复课程备份', { exact: true })).toBeVisible()
  expect(state.excluded.has(1)).toBe(false); expect(state.saved()).toHaveLength(1)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(page.locator('.draft-pending')).not.toContainText('待恢复参与排课')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0); await expect(confirmation(page)).not.toBeVisible()
  expect(state.saved()).toHaveLength(2)
})
test('failed draft save preserves original exclusion and retry is possible', async ({ page }) => {
  const state = await setup(page); await apply(page); state.failures.draft = true; const dialog = await beginDraftSave(page)
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.getByText('方案保存失败，请重试', { exact: true })).toBeVisible()
  expect(state.excluded.has(1)).toBe(true); expect(state.slots[2]?.name).toBeNull()
  await expect(dialog).toBeVisible()
})
test('undo application restores previous placements and participation scope', async ({ page }) => {
  const state = await setup(page); await apply(page); await page.keyboard.press('Control+z')
  await expect(page.locator('.draft-pending')).toHaveCount(0); await expect(page.locator('.middle .placed')).toHaveCount(1)
  await expect(page.locator('.left .course-card')).toHaveCount(0); expect(state.writes).toHaveLength(0)
})
test('switching to another draft replaces temporary participation scope', async ({ page }) => {
  const state = await setup(page); await apply(page); await apply(page, 1)
  await expect(page.locator('.middle .placed')).toHaveCount(1)
  await expect(page.locator('.draft-pending')).not.toContainText('待恢复参与排课')
  expect(state.excluded.has(1)).toBe(true)
})
test('same course names remain separate teaching tasks in confirmation', async ({ page }) => {
  await setup(page, { multiple: true, sameNames: true }); await apply(page)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page).locator('.el-table__body tbody tr')).toHaveCount(2)
  await expect(confirmation(page)).toContainText('GIS001'); await expect(confirmation(page)).toContainText('GIS002')
})
test('combined classes are restored as one affected course', async ({ page }) => {
  await setup(page, { combined: true }); await apply(page)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page).locator('.el-table__body tbody tr')).toHaveCount(1)
})
test('USER may apply without persisting course settings', async ({ page }) => {
  const state = await setup(page, { role: 'USER' }); await apply(page)
  await expect(page.locator('.toolbar .el-dropdown__caret-button')).toBeDisabled()
  await expect(page.getByRole('button', { name: '保存修改', exact: true })).toBeDisabled()
  expect(state.writes).toHaveLength(0); expect(state.excluded.has(1)).toBe(true)
})
test('refresh discards provisional restoration before confirmation', async ({ page }) => {
  const state = await setup(page); await apply(page); await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.middle .placed')).toHaveCount(1); await expect(page.locator('.draft-pending')).toHaveCount(0)
  expect(state.excluded.has(1)).toBe(true); expect(state.writes).toHaveLength(0)
})
test('save and leave respects cancellation of restoration confirmation', async ({ page }) => {
  const state = await setup(page); await apply(page)
  await page.getByRole('button', { name: '上一步：导入数据', exact: true }).click()
  await page.getByRole('dialog', { name: '提示', exact: true }).getByRole('button', { name: '保存并离开', exact: true }).click()
  await confirmation(page).getByRole('button', { name: '取消', exact: true }).click()
  await expect(page).toHaveURL(/\/schedule$/); expect(state.writes).toHaveLength(0)
})
test('course restored by another user stays visible after saving without a restoration prompt', async ({ page }) => {
  const state = await setup(page); await apply(page); state.restoreElsewhere()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await expect(confirmation(page)).not.toBeVisible()
})
test('restored theory and lab remain a complete pool group after saving and clearing', async ({ page }) => {
  await setup(page, { bound: true }); await apply(page)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await expect(page.locator('.left .course-card')).toHaveCount(1)
})
test('moving restored course back to pool retains its participation setting for save', async ({ page }) => {
  const state = await setup(page); await apply(page)
  await page.locator('.middle .placed').filter({ hasText: 'GIS开发大赛实训' }).dblclick()
  await expect(page.locator('.left .course-card').filter({ hasText: 'GIS开发大赛实训' })).toHaveCount(1)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation(page)).toContainText('GIS开发大赛实训')
  await confirmation(page).getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0); expect(state.excluded.has(1)).toBe(false)
  expect(state.saved().map(item => item.courseId)).toEqual([2])
})
