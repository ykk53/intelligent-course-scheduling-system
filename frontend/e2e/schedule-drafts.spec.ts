import { fulfillSemesterFixture } from './semester-fixture'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import type { Placement } from '../src/types/domain'
import type { ScheduleDraftDetail } from '../src/api/services/schedule.service'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const original: Placement[] = [{ id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 }]
const alternative: Placement[] = [{ id: 2, courseId: 1, className: '甲班', day: '周二', startUnit: 5, span: 2 }]
const empty = (slot: number): ScheduleDraftDetail => ({ slot, name: null, version: 0, updatedAt: null, courseCount: 0, valid: true, invalidReason: null, placements: [], rules })
const draft = (slot = 1, placements = alternative): ScheduleDraftDetail => ({ ...empty(slot), id: 100 + slot, name: '备选安排', version: 1, updatedAt: '2026-10-25T10:30:00', courseCount: 1, placements })

async function setup(page: Page, initial = [draft(), empty(2), empty(3)], role = 'ADMIN') {
  let saved = structuredClone(original)
  const slots = structuredClone(initial)
  const writes: { path: string; body: Record<string, unknown> }[] = []
  const failures = { list: false, detail: false, save: false, commit: false, delete: false }
  let nextId = 1000
  await page.addInitScript(() => { localStorage.setItem('icss_access_token', 'draft-tests'); localStorage.setItem('schedule-semester-selection', '2025-2026-2') })
  await page.route('**/api/**', async route => {
    if (new URL(route.request().url()).pathname === '/api/semesters') return fulfillSemesterFixture(route)
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    let data: unknown = null
    if (path === '/api/schedules/drafts/participation-preview') {
      await route.fulfill({ json: { code: 0, message: 'success', data: { version: 'participation-fixture', courses: [] } } }); return
    }
    let code = 0
    let message = 'success'
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: [role] }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/courses') data = { records: [{ id: 1, name: '数学', teacher: '教师甲', classGroup: '甲班', duration: 32, lessonCount: 2 }], total: 1, page: 1, pageSize: 1000 }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'test-binding' }
    if (path === '/api/schedules') data = { placements: saved, rules }
    if (path === '/api/schedules/drafts') {
      if (failures.list) { code = 4002; message = '方案列表暂不可用' }
      else data = slots
    }
    if (/\/drafts\/\d+$/.test(path)) {
      const slot = Number(path.split('/').at(-1))
      if (route.request().method() === 'GET') {
        if (failures.detail) { code = 4002; message = '教学任务已更新，此方案已失效' }
        else data = slots[slot - 1]
      } else if (route.request().method() === 'DELETE') {
        const query = new URL(route.request().url()).searchParams
        writes.push({ path, body: { delete: true, draftId: Number(query.get('draftId')), expectedVersion: Number(query.get('expectedVersion')) } })
        if (failures.delete) { code = 4002; message = '删除方案失败，请重试' }
        else {
          slots.splice(slot - 1, 1); slots.push(empty(3))
          slots.forEach((row, index) => { row.slot = index + 1 })
          data = slots
        }
      } else {
        const body = route.request().postDataJSON(); writes.push({ path, body })
        if (failures.save) { code = 4002; message = '方案已被更新，请刷新列表后重新确认覆盖' }
        else {
          slots[slot - 1] = { ...draft(slot, body.placements), id: slots[slot - 1]?.id ?? ++nextId, name: body.name, version: (slots[slot - 1]?.version || 0) + 1 }
          data = slots[slot - 1]
        }
      }
    }
    if (path === '/api/schedules/save') {
      const body = route.request().postDataJSON(); writes.push({ path, body })
      if (failures.commit) { code = 4002; message = '保存失败，请重试' }
      else { saved = body.placements; data = { scheduleId: 'saved' } }
    }
    if (path === '/api/schedules/run') { writes.push({ path, body: route.request().postDataJSON() }); data = { taskId: '1' } }
    await route.fulfill({ json: { code, message, data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return { writes, failures, slots, saved: () => saved }
}
async function open(page: Page, mode: 'save' | 'apply') {
  if (mode === 'save') {
    await page.locator('.toolbar .el-dropdown__caret-button').click()
    await page.getByRole('menuitem', { name: '保存到方案', exact: true }).click()
  } else await page.getByRole('button', { name: '方案草稿', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '方案草稿', exact: true })
  await expect(dialog.locator('.el-table__body tbody tr')).toHaveCount(3)
  return dialog
}
async function apply(page: Page) {
  const dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '应用', exact: true }).first().click()
  await expect(page.locator('.draft-pending')).toContainText('尚未保存')
}

test('opening the assistant frees toolbar space for the draft button', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 850 })
  await page.emulateMedia({ reducedMotion: 'no-preference' })
  const state = await setup(page)
  const hint = page.getByText('双击课程回池，启动时保留已排课程', { exact: true })
  const draftButton = page.getByRole('button', { name: '方案草稿', exact: true })
  const clearButton = page.getByRole('button', { name: '清空所排课程', exact: true })

  await expect(hint).toBeVisible()
  await hint.evaluate(element => {
    element.addEventListener('transitionrun', event => {
      if (event.propertyName !== 'opacity') return
      const text = new Range()
      text.selectNodeContents(element)
      element.setAttribute('data-fade-lines', String(text.getClientRects().length))
    })
  })
  await page.locator('.sidebar-toggle-edge').click()
  await expect(hint).toHaveAttribute('data-fade-lines', '1')
  await expect(page.locator('.agent-sidebar')).toHaveCSS('width', '380px')
  await expect(hint).toBeHidden()
  await expect(hint).toHaveCSS('opacity', '0')
  const buttonRowOffset = async () => {
    const [draftTop, clearTop] = await Promise.all([
      draftButton.evaluate(button => button.getBoundingClientRect().top),
      clearButton.evaluate(button => button.getBoundingClientRect().top),
    ])
    return Math.abs(draftTop - clearTop)
  }
  await expect.poll(buttonRowOffset).toBeLessThan(2)

  await apply(page)
  await expect(page.locator('.draft-pending')).toBeVisible()
  await expect(hint).toBeHidden()
  await expect.poll(buttonRowOffset).toBeLessThan(2)

  await hint.evaluate(element => element.removeAttribute('data-fade-lines'))
  await page.getByRole('button', { name: '收起面板', exact: true }).click()
  await expect(hint).toHaveAttribute('data-fade-lines', '1')
  await expect(hint).toBeVisible()
  await expect(hint).toHaveCSS('opacity', '1')
  expect(state.writes).toEqual([])
})

for (const mode of ['apply', 'save'] as const) {
  test(`${mode} draft modal covers the viewport while the page scrolls and resizes`, async ({ page }) => {
    await page.setViewportSize({ width: 1440, height: 768 })
    const state = await setup(page)
    const scroller = page.locator('.app-main')
    await scroller.evaluate(element => { element.scrollTop = 80 })
    const dialog = await open(page, mode)

    for (const size of [{ width: 1440, height: 768 }, { width: 1024, height: 640 }]) {
      await page.setViewportSize(size)
      await scroller.evaluate(element => { element.scrollTop = 160 })
      const coverage = await dialog.evaluate(element => {
        const overlay = element.closest('.el-overlay')
        if (!overlay) throw new Error('Draft modal has no overlay')
        const rect = overlay.getBoundingClientRect()
        return {
          x: rect.x, y: rect.y, width: rect.width, height: rect.height,
          corners: [[2, 2], [innerWidth - 3, 2], [2, innerHeight - 3], [innerWidth - 3, innerHeight - 3]]
            .map(([x, y]) => overlay.contains(document.elementFromPoint(x!, y!))),
        }
      })
      expect(coverage.x).toBe(0)
      expect(coverage.y).toBe(0)
      expect(coverage.width).toBe(size.width)
      expect(coverage.height).toBe(size.height)
      expect(coverage.corners).toEqual([true, true, true, true])
    }

    await dialog.getByRole('button', { name: '关闭', exact: true }).click()
    await expect(dialog).not.toBeVisible()
    await expect(page.locator('body')).not.toHaveClass(/el-popup-parent--hidden/)
    expect(state.writes).toHaveLength(0)
  })
}

test('three slots start unnamed and empty slots cannot be applied', async ({ page }) => {
  await setup(page, [empty(1), empty(2), empty(3)])
  const dialog = await open(page, 'apply')
  await expect(dialog.locator('.draft-name').filter({ hasText: /^空$/ })).toHaveCount(3)
  for (const button of await dialog.getByRole('button', { name: '应用', exact: true }).all()) await expect(button).toBeDisabled()
})
test('save captures unsaved empty workbench and requires a nonblank name', async ({ page }) => {
  const state = await setup(page)
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  const dialog = await open(page, 'save')
  await dialog.getByRole('button', { name: '保存到此方案', exact: true }).nth(1).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await expect(naming.getByRole('textbox')).toHaveValue('')
  await naming.getByRole('textbox').fill('   ')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(naming.getByText('请输入1–50字的方案名称', { exact: true })).toBeVisible()
  expect(state.writes).toHaveLength(0)
  await naming.getByRole('textbox').fill('空课表备份')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(dialog.getByText('空课表备份', { exact: true })).toBeVisible()
  expect(state.writes[0]?.body.placements).toEqual([])
  expect(state.writes.some(w => w.path.endsWith('/save'))).toBe(false)
  expect(state.saved()).toEqual(original)
})
test('occupied slot needs overwrite confirmation and naming cancellation never writes', async ({ page }) => {
  const state = await setup(page)
  const dialog = await open(page, 'save')
  const save = dialog.getByRole('button', { name: '保存到此方案', exact: true }).first()
  await save.click()
  await page.getByRole('dialog', { name: '覆盖方案', exact: true }).getByRole('button', { name: '取消', exact: true }).click()
  expect(state.writes).toHaveLength(0)
  await save.click()
  await page.getByRole('button', { name: '确认覆盖', exact: true }).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await expect(naming.getByRole('textbox')).toHaveValue('')
  await naming.getByRole('button', { name: '取消', exact: true }).click()
  expect(state.writes).toHaveLength(0)
  await save.click()
  await page.getByRole('button', { name: '确认覆盖', exact: true }).click()
  await naming.getByRole('textbox').fill('覆盖后的新名称')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(dialog.getByText('覆盖后的新名称', { exact: true })).toBeVisible()
  expect(state.writes[0]?.body.expectedVersion).toBe(1)
})
test('application stays unsaved until explicit commit and failed commit retains pending state', async ({ page }) => {
  const state = await setup(page)
  await apply(page)
  expect(state.writes).toHaveLength(0)
  expect(state.saved()).toEqual(original)
  state.failures.commit = true
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('保存失败，请重试', { exact: true })).toBeVisible()
  await expect(page.locator('.draft-pending')).toBeVisible()
  state.failures.commit = false
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  expect(state.saved().map(p => p.day)).toEqual(['周二'])
  expect(state.writes.at(-1)?.body.sourceDraftSlot).toBe(1)
  expect(state.writes.at(-1)?.body.sourceDraftVersion).toBe(1)
})
test('equal placements still need explicit save and solver cannot implicitly commit', async ({ page }) => {
  const state = await setup(page, [draft(1, original), empty(2), empty(3)])
  await apply(page)
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByText('当前应用的方案尚未保存，请先点击“保存修改”再启动排课', { exact: true })).toBeVisible()
  expect(state.writes).toHaveLength(0)
})
test('application cancellation preserves unsaved edits and undo restores original rules', async ({ page }) => {
  const custom = draft(); custom.rules = { ...rules, periodCounts: { morning: 6, afternoon: 6, evening: 6 } }
  await setup(page, [custom, empty(2), empty(3)])
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  const dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '应用', exact: true }).first().click()
  const confirm = page.getByRole('dialog', { name: '应用方案', exact: true })
  await confirm.getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await dialog.getByRole('button', { name: '应用', exact: true }).first().click()
  await confirm.getByRole('button', { name: '应用并替换', exact: true }).click()
  await expect(page.locator('.schedule-table tbody > tr')).toHaveCount(18)
  await page.keyboard.press('Control+z')
  await expect(page.locator('.schedule-table tbody > tr')).toHaveCount(12)
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  await expect(page.locator('.middle .placed')).toHaveCount(0)
})
test('failed application preserves workbench and invalid slots are disabled', async ({ page }) => {
  const invalid = draft(2); invalid.valid = false; invalid.invalidReason = '教学任务已更新'
  const state = await setup(page, [draft(), invalid, empty(3)])
  state.failures.detail = true
  const dialog = await open(page, 'apply')
  await expect(dialog.getByRole('button', { name: '应用', exact: true }).nth(1)).toBeDisabled()
  await dialog.getByRole('button', { name: '应用', exact: true }).first().click()
  await expect(page.getByText('教学任务已更新，此方案已失效', { exact: true })).toBeVisible()
  await expect(page.locator('.middle .placed')).toHaveCount(1)
  expect(state.writes).toHaveLength(0)
})
test('list failure offers retry without pretending slots are empty', async ({ page }) => {
  const state = await setup(page); state.failures.list = true
  await page.getByRole('button', { name: '方案草稿', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '方案草稿', exact: true })
  await expect(dialog.getByRole('alert')).toContainText('方案列表暂不可用')
  await expect(dialog.locator('.draft-name')).toHaveCount(0)
  state.failures.list = false
  await dialog.getByRole('button', { name: '重试', exact: true }).click()
  await expect(dialog.locator('.draft-name')).toHaveCount(3)
})
test('concurrent overwrite error refreshes list without success', async ({ page }) => {
  const state = await setup(page); state.failures.save = true
  const dialog = await open(page, 'save')
  await dialog.getByRole('button', { name: '保存到此方案', exact: true }).first().click()
  await page.getByRole('button', { name: '确认覆盖', exact: true }).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await naming.getByRole('textbox').fill('并发覆盖')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(page.getByText('方案已被更新，请刷新列表后重新确认覆盖', { exact: true })).toBeVisible()
  await expect(dialog.getByText('备选安排', { exact: true })).toBeVisible()
  expect(state.saved()).toEqual(original)
})
test('saving applied draft back into its slot advances source version for commit', async ({ page }) => {
  const state = await setup(page); await apply(page)
  const dialog = await open(page, 'save')
  await dialog.getByRole('button', { name: '保存到此方案', exact: true }).first().click()
  await page.getByRole('button', { name: '确认覆盖', exact: true }).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await naming.getByRole('textbox').fill('再次备份')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(dialog.getByText('再次备份', { exact: true })).toBeVisible()
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  expect(state.writes.at(-1)?.body.sourceDraftVersion).toBe(2)
})
test('browser refresh retains drafts while dropping uncommitted application', async ({ page }) => {
  const state = await setup(page); await apply(page)
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  await open(page, 'apply')
  expect(state.saved()).toEqual(original)
})
test('historical semester redirects to history with no draft controls or requests', async ({ page }) => {
  let draftRequests = 0
  await page.addInitScript(() => { localStorage.setItem('icss_access_token', 'history'); localStorage.setItem('schedule-semester-selection', '2025-2026-1') })
  await page.route('**/api/**', route => {
    if (new URL(route.request().url()).pathname === '/api/semesters') return fulfillSemesterFixture(route)
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path.includes('/drafts')) draftRequests++
    return route.fulfill({ json: { code: 0, data: path.endsWith('/me') ? { userId: 1, roles: ['ADMIN'], username: 'test' } : path.endsWith('/settings') ? rules : { classGroups: [], records: [], total: 0 } } })
  })
  await page.goto('/schedule')
  await expect(page).toHaveURL(/history-export/)
  await expect(page.getByRole('button', { name: '方案草稿', exact: true })).toHaveCount(0)
  expect(draftRequests).toBe(0)
})

test('dirty semester switch asks once and cancellation restores the pending semester', async ({ page }) => {
  const state = await setup(page)
  await apply(page)
  await page.locator('.el-select').first().click()
  await page.getByRole('option').filter({ hasText: '2025-2026 学年第一学期' }).click()
  await expect(page.getByRole('button', { name: '直接离开', exact: true })).toHaveCount(1)
  const confirmation = page.getByRole('dialog', { name: '提示', exact: true })
  await confirmation.getByRole('button', { name: '关闭此对话框', exact: true }).click()
  await expect(page).toHaveURL(/\/schedule$/)
  await expect(page.locator('.el-select').first()).toContainText('2025-2026 学年第二学期')
  expect(await page.evaluate(() => localStorage.getItem('schedule-semester-selection'))).toBe('2025-2026-2')
  await expect(page.locator('.draft-pending')).toBeVisible()
  expect(state.writes).toHaveLength(0)
  await page.locator('.el-select').first().click()
  await page.getByRole('option').filter({ hasText: '2025-2026 学年第一学期' }).click()
  await expect(page.getByRole('button', { name: '直接离开', exact: true })).toHaveCount(1)
  await page.getByRole('button', { name: '直接离开', exact: true }).click()
  await expect(page).toHaveURL(/history-export/)
  expect(state.writes).toHaveLength(0)
})

test('save and leave commits to the original pending semester after the selector changes', async ({ page }) => {
  const state = await setup(page)
  await apply(page)
  await page.locator('.el-select').first().click()
  await page.getByRole('option').filter({ hasText: '2025-2026 学年第一学期' }).click()
  await page.getByRole('button', { name: '保存并离开', exact: true }).click()
  await expect(page).toHaveURL(/history-export/)
  expect(state.writes).toHaveLength(1)
  expect(state.writes[0]?.path).toBe('/api/schedules/save')
  expect(state.writes[0]?.body.semester).toBe('2025-2026-2')
})

const threeDrafts = () => [1, 2, 3].map(slot => ({ ...draft(slot), name: `草稿${slot}` }))

test('delete button follows apply and deleting the middle moves the third into the second', async ({ page }) => {
  const state = await setup(page, threeDrafts())
  const dialog = await open(page, 'apply')
  const rows = dialog.locator('.el-table__body tbody tr')
  await expect(rows.first().getByRole('button')).toHaveText(['应用', '删除'])
  await rows.nth(1).getByRole('button', { name: '删除', exact: true }).click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿1', '草稿3', '空'])
  await expect(rows.nth(2).getByRole('button', { name: '删除', exact: true })).toBeDisabled()
  await expect(rows.nth(2).getByRole('button', { name: '应用', exact: true })).toBeDisabled()
  expect(state.writes[0]?.body.draftId).toBe(102)
  expect(state.slots[1]?.id).toBe(103)
  expect(state.saved()).toEqual(original)
})

test('delete first and last then repeatedly delete until all three slots are empty', async ({ page }) => {
  await setup(page, threeDrafts())
  const dialog = await open(page, 'apply')
  const buttons = dialog.getByRole('button', { name: '删除', exact: true })
  await buttons.first().click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿2', '草稿3', '空'])
  await buttons.nth(1).click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿2', '空', '空'])
  await buttons.first().click()
  await expect(dialog.locator('.draft-name')).toHaveText(['空', '空', '空'])
})

test('deleted slot can be saved again with a new name and identity', async ({ page }) => {
  const state = await setup(page, threeDrafts())
  let dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '删除', exact: true }).nth(2).click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿1', '草稿2', '空'])
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  dialog = await open(page, 'save')
  await dialog.getByRole('button', { name: '保存到此方案', exact: true }).nth(2).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await naming.getByRole('textbox').fill('新第三方案')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(dialog.getByText('新第三方案', { exact: true })).toBeVisible()
  expect(state.slots[2]?.id).not.toBe(103)
})

test('deleting the applied source keeps workbench pending and allows explicit save by identity', async ({ page }) => {
  const state = await setup(page, threeDrafts())
  await apply(page)
  const dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '删除', exact: true }).first().click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿2', '草稿3', '空'])
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(page.locator('.draft-pending')).toContainText('草稿1')
  await expect(page.locator('.middle .placed')).toHaveCount(1)
  expect(state.saved()).toEqual(original)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  expect(state.writes.at(-1)?.body.sourceDraftId).toBe(101)
  expect(state.saved().map(p => p.day)).toEqual(['周二'])
})

test('deleting an earlier draft remaps an applied later draft and undo retains its source', async ({ page }) => {
  const state = await setup(page, threeDrafts())
  let dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '应用', exact: true }).nth(2).click()
  await expect(page.locator('.draft-pending')).toContainText('草稿3')
  dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '删除', exact: true }).first().click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿2', '草稿3', '空'])
  await dialog.getByRole('button', { name: '应用', exact: true }).first().click()
  await page.getByRole('button', { name: '应用并替换', exact: true }).click()
  await expect(page.locator('.draft-pending')).toContainText('草稿2')
  await page.keyboard.press('Control+z')
  await expect(page.locator('.draft-pending')).toContainText('草稿3')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  expect(state.writes.at(-1)?.body.sourceDraftId).toBe(103)
  expect(state.writes.at(-1)?.body.sourceDraftSlot).toBe(2)
})

test('delete failure preserves the list and retry works', async ({ page }) => {
  const state = await setup(page, threeDrafts())
  state.failures.delete = true
  const dialog = await open(page, 'apply')
  await dialog.getByRole('button', { name: '删除', exact: true }).nth(1).click()
  await expect(page.getByText('删除方案失败，请重试', { exact: true })).toBeVisible()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿1', '草稿2', '草稿3'])
  expect(state.saved()).toEqual(original)
  state.failures.delete = false
  await dialog.getByRole('button', { name: '删除', exact: true }).nth(1).click()
  await expect(dialog.locator('.draft-name')).toHaveText(['草稿1', '草稿3', '空'])
})

test('ordinary user can view drafts but cannot delete them', async ({ page }) => {
  const state = await setup(page, threeDrafts(), 'USER')
  const dialog = await open(page, 'apply')
  for (const button of await dialog.getByRole('button', { name: '删除', exact: true }).all()) await expect(button).toBeDisabled()
  expect(state.writes).toHaveLength(0)
})
