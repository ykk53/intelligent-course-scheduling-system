import { test, expect, type Page } from '@playwright/test'
import { fulfillSemesterFixture } from './semester-fixture'
import { FIX_IMPORTED_POSITION, PRESERVE_IMPORTED_POSITION } from '../src/utils/schedulePriority'
import type { PreparePayload } from '../src/api/services/requirements.service'

const semester = '2025-2026-2'
const rules = { periodCounts: { morning: 5, afternoon: 4, evening: 3 }, allowCourseOverlap: true, allowCrossPeriod: false, version: 0 }
async function setup(page: Page, supported = true, remembered: boolean | 'fixed' = false, fixedSupported = supported) {
  const writes: { path: string; body: unknown }[] = []
  await page.addInitScript(({ semester, remembered }) => {
    localStorage.setItem('icss_access_token', 'priority-test')
    localStorage.setItem('schedule-semester-selection', semester)
    if (remembered) localStorage.setItem(`schedule-settings:test:${semester}`, JSON.stringify({ priority: remembered === 'fixed' ? 'IMPORTED_POSITION_FIXED' : 'IMPORTED_POSITION_FIRST' }))
  }, { semester, remembered })
  await page.route('**/api/**', async route => {
    const request = route.request(), path = new URL(request.url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    if (request.method() !== 'GET') writes.push({ path, body: request.postDataJSON() })
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/courses') data = { records: [{ id: 1, name: '测试课程', teacher: '甲', classGroup: '验收班', duration: 32, lessonCount: 2, weeks: '1-16' }], total: 1, page: 1, pageSize: 1000 }
    if (path === '/api/schedules') data = { placements: [], rules, supportedConstraints: [...(supported ? [PRESERVE_IMPORTED_POSITION] : []), ...(fixedSupported ? [FIX_IMPORTED_POSITION] : [])] }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'binding-test' }
    if (path === '/api/schedules/drafts/participation-preview') data = { version: 'participation-test', courses: [] }
    if (path === '/api/schedules/run') data = { taskId: '101' }
    if (path === '/api/schedules/tasks/101') data = { status: 'failed', errorMessage: 'fixture completed' }
    if (path === '/api/schedules/requirements/prepare') {
      const body = request.postDataJSON() as PreparePayload
      data = { preparationId: 'priority-prep', revision: 1, status: 'READY', expiresAt: '2030-01-01T12:00:00',
        snapshot: { sourceText: body.run.specialRequirements, run: body.run, baseline: body.baseline, rules: [], relaxations: [],
          coverage: [], candidates: [], compiled: { rules: [] }, issues: [], timeRules: rules, policyVersion: 'imported-position-first-requirements-v4', inputFingerprint: 'fixture' } }
    }
    return route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  return writes
}
const radios = (page: Page) => page.getByRole('radiogroup', { name: '排课策略', exact: true })

test('strategy sits below the existing checkboxes and defaults to overlap first', async ({ page }) => {
  await setup(page)
  await expect(radios(page).getByRole('radio', { name: '优先减少重合', exact: true })).toBeChecked()
  await expect(page.locator('.priority-setting-row').locator('xpath=preceding-sibling::*[1]')).toHaveClass('el-checkbox-group constraint-group')
  await expect(page.locator('.constraint-group').getByRole('checkbox')).toHaveCount(5)
  await expect(page.locator('.priority-setting-hint')).toContainText('随后减少重合')
})

test('selection survives refresh and the ordinary run carries it exactly once', async ({ page }) => {
  const writes = await setup(page)
  await radios(page).getByText(PRESERVE_IMPORTED_POSITION, { exact: true }).click()
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(radios(page).getByRole('radio', { name: PRESERVE_IMPORTED_POSITION, exact: true })).toBeChecked()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => writes.find(w => w.path === '/api/schedules/run')).toBeTruthy()
  expect(writes.find(w => w.path === '/api/schedules/run')?.body).toMatchObject({ constraints: [PRESERVE_IMPORTED_POSITION] })
})

test('switching back sends the original default policy', async ({ page }) => {
  const writes = await setup(page)
  await radios(page).getByText(PRESERVE_IMPORTED_POSITION, { exact: true }).click()
  await radios(page).getByText('优先减少重合', { exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => writes.find(w => w.path === '/api/schedules/run')).toBeTruthy()
  expect(writes.find(w => w.path === '/api/schedules/run')?.body).toMatchObject({ constraints: [] })
})

test('special requirement preparation carries the selection and explains its actual order', async ({ page }) => {
  const writes = await setup(page)
  await radios(page).getByText(PRESERVE_IMPORTED_POSITION, { exact: true }).click()
  await page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午').fill('尽量避开周五下午')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '确认本次排课要求', exact: true })).toContainText('先尽量保持任务表已排课位置，再减少课程重合')
  expect(writes.find(w => w.path === '/api/schedules/requirements/prepare')?.body).toMatchObject({ run: { constraints: [PRESERVE_IMPORTED_POSITION] } })
  expect(writes.some(w => w.path === '/api/schedules/run')).toBe(false)
})

test('older backend shows its real default even if preserve was remembered', async ({ page }) => {
  await setup(page, false, true)
  await expect(radios(page).getByRole('radio', { name: '优先减少重合', exact: true })).toBeChecked()
  await expect(radios(page).getByRole('radio', { name: PRESERVE_IMPORTED_POSITION, exact: true })).toBeDisabled()
  await expect(page.locator('.priority-setting-hint')).toContainText('更新后端后可切换')
})

test('radio group supports keyboard selection and wraps within a narrow panel', async ({ page }) => {
  await setup(page)
  const first = radios(page).getByRole('radio', { name: '优先减少重合', exact: true })
  await first.focus(); await first.press('ArrowRight')
  await expect(radios(page).getByRole('radio', { name: PRESERVE_IMPORTED_POSITION, exact: true })).toBeChecked()
  await page.setViewportSize({ width: 800, height: 1100 })
  const bounds = await page.locator('.priority-setting-row').boundingBox()
  const control = await radios(page).boundingBox()
  expect(control && bounds && control.x + control.width <= bounds.x + bounds.width + 1).toBeTruthy()
})

test('hard fixed mode survives reload and sends only its own policy flag', async ({ page }) => {
  const writes = await setup(page)
  await radios(page).getByText(PRESERVE_IMPORTED_POSITION, { exact: true }).click()
  await radios(page).getByText(FIX_IMPORTED_POSITION, { exact: true }).click()
  await expect(radios(page).getByRole('radio', { name: PRESERVE_IMPORTED_POSITION, exact: true })).not.toBeChecked()
  await expect(page.locator('.priority-setting-hint')).toContainText('硬约束')
  await page.reload(); await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(radios(page).getByRole('radio', { name: FIX_IMPORTED_POSITION, exact: true })).toBeChecked()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => writes.find(w => w.path === '/api/schedules/run')).toBeTruthy()
  expect(writes.find(w => w.path === '/api/schedules/run')?.body).toMatchObject({ constraints: [FIX_IMPORTED_POSITION] })
})

test('two-mode backend disables only the new level and does not claim it is active', async ({ page }) => {
  const writes = await setup(page, true, 'fixed', false)
  await expect(radios(page).getByRole('radio', { name: FIX_IMPORTED_POSITION, exact: true })).toBeDisabled()
  await expect(radios(page).getByRole('radio', { name: PRESERVE_IMPORTED_POSITION, exact: true })).toBeEnabled()
  await expect(radios(page).getByRole('radio', { name: '优先减少重合', exact: true })).toBeChecked()
  await expect(page.locator('.priority-setting-hint')).toContainText('尚不支持')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => writes.find(w => w.path === '/api/schedules/run')).toBeTruthy()
  expect(writes.find(w => w.path === '/api/schedules/run')?.body).toMatchObject({ constraints: [] })
})

test('hard mode is frozen into special requirement preparation and explained as mandatory', async ({ page }) => {
  const writes = await setup(page)
  await radios(page).getByText(FIX_IMPORTED_POSITION, { exact: true }).click()
  await page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午').fill('尽量避开周五下午')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '确认本次排课要求', exact: true })).toContainText('作为硬约束')
  expect(writes.find(w => w.path === '/api/schedules/requirements/prepare')?.body).toMatchObject({ run: { constraints: [FIX_IMPORTED_POSITION] } })
})

test('switching away from hard mode removes its mandatory flag', async ({ page }) => {
  const writes = await setup(page)
  await radios(page).getByText(FIX_IMPORTED_POSITION, { exact: true }).click()
  await radios(page).getByText(PRESERVE_IMPORTED_POSITION, { exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect.poll(() => writes.find(w => w.path === '/api/schedules/run')).toBeTruthy()
  expect(writes.find(w => w.path === '/api/schedules/run')?.body).toMatchObject({ constraints: [PRESERVE_IMPORTED_POSITION] })
})
