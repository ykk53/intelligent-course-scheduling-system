import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import { semesterFixture } from './semester-fixture'

async function setup(page: Page, options: { failLoad?: boolean; failWrite?: boolean; staleStorage?: boolean } = {}) {
  page.on('pageerror', error => console.log('Semester page error:', error.message))
  page.on('console', message => { if (message.type() === 'error') console.log('Semester console error:', message.text()) })
  page.on('requestfailed', request => console.log('Failed:', request.url(), request.failure()?.errorText))
  const fixture = semesterFixture()
  fixture.semesters[0]!.name = '2024-2025学年第2学期'
  fixture.semesters[2]!.name = '2025-2026学年第2学期'
  const requests: Array<{ path: string; method: string; body: unknown }> = []
  let failedLoad = options.failLoad === true
  await page.addInitScript(stale => {
    localStorage.setItem('icss_access_token', 'semester-browser-token')
    localStorage.setItem('schedule-semester-selection', stale ? 'deleted-term' : '2025-2026-2')
  }, options.staleStorage === true)
  await page.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    let data: unknown = null
    if (url.pathname === '/api/auth/me') data = { userId: 1, username: 'ordinary-user', roles: ['USER'] }
    else if (url.pathname === '/api/system/settings') data = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 0 }
    else if (url.pathname.startsWith('/api/semesters')) {
      if (request.method() === 'GET' && failedLoad) { failedLoad = false; await route.fulfill({ json: { code: 5002, message: '测试学期加载失败', data: null } }); return }
      if (request.method() !== 'GET') {
        requests.push({ path: url.pathname, method: request.method(), body: request.postDataJSON() })
        if (options.failWrite) { await route.fulfill({ json: { code: 4002, message: '学期设置已变化，请重新加载后重试', data: null } }); return }
        const id = Number(url.pathname.split('/')[3])
        if (request.method() === 'POST') {
          const payload = request.postDataJSON()
          fixture.semesters.push({ id: 4, code: `${payload.startYear}-${payload.endYear}-${payload.term}`, name: `${payload.startYear}-${payload.endYear} 学年第${payload.term===1?'一':'二'}学期`, startDate: `${payload.startYear}-09-01`, endDate: `${payload.endYear}-01-31`, hidden: false, needsSchedule: false, hasSavedSchedule: false })
        } else if (url.pathname.endsWith('/visibility')) fixture.semesters.find(s => s.id===id)!.hidden = request.postDataJSON().hidden
        else if (request.method() === 'DELETE') fixture.semesters = fixture.semesters.filter(s => s.id!==id)
        fixture.version++
      }
      data = fixture
    } else if (url.pathname === '/api/courses') data = { records: [], total: 0, page: 1, pageSize: 1000 }
    else if (url.pathname === '/api/reports/history/classes') data = { semesterCode: url.searchParams.get('semesterCode'), classGroups: [] }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  return { fixture, requests }
}
async function settings(page: Page) {
  await page.goto('/settings'); await page.getByRole('button', { name: '学期设置', exact: true }).click()
  await expect(page.locator('.semester-list')).toBeVisible()
}
test('semester navigation sits between rules and assistant, ordinary users can add semesters', async ({ page }) => {
  const { requests, fixture } = await setup(page); await settings(page)
  await expect(page.locator('.current-semester')).toContainText('2025-2026 学年第二学期')
  await expect(page.getByRole('row').filter({ hasText: '2024-2025 学年第二学期' })).toBeVisible()
  await expect(page.locator('.semester-list')).not.toContainText('第2学期')
  await expect(page.locator('.settings-nav .nav-item')).toHaveText(['排课规则', '学期设置', '排课助手设置', '关于'])
  await page.getByRole('button', { name: '新增学期', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增学期', exact: true })
  await expect(dialog.getByRole('spinbutton')).toHaveCount(2)
  await expect(dialog.getByText('开始日期', { exact: true })).toHaveCount(0)
  await expect(dialog.getByText('结束日期', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('columnheader', { name: '起止日期', exact: true })).toHaveCount(0)
  await dialog.getByRole('spinbutton', { name: '起始学年' }).fill('2028'); await dialog.getByRole('spinbutton', { name: '起始学年' }).press('Tab')
  await expect(dialog.getByRole('spinbutton', { name: '结束学年' })).toHaveValue('2029')
  await dialog.getByRole('spinbutton', { name: '结束学年' }).fill('2030'); await dialog.getByRole('spinbutton', { name: '结束学年' }).press('Tab')
  await dialog.getByRole('button', { name: '新增', exact: true }).click()
  await expect(dialog).not.toBeVisible()
  await expect(page.getByRole('row').filter({ hasText: '2028-2030' })).toBeVisible()
  expect(requests[0]?.body).not.toHaveProperty('startDate')
  expect(requests[0]?.body).not.toHaveProperty('endDate')
  expect(requests[0]).toMatchObject({ path: '/api/semesters', body: { startYear: 2028, endYear: 2030, term: 1, expectedVersion: 0 } })
  await expect(page.locator('.el-table__body tr').first()).toContainText('2028-2030 学年第一学期')
  // Server order and dates deliberately differ from academic-year order.
  fixture.semesters.push({ id: 50, code: '2028-2030-2', name: '2028-2030 学年第二学期', startDate: '2020-02-01', endDate: '2020-07-31', hidden: true, needsSchedule: false, hasSavedSchedule: false })
  for (let year = 2000; year <= 2019; year++) fixture.semesters.unshift({ id: 100 + year, code: `${year}-${year+1}-1`, name: `${year}-${year+1} 学年第一学期`, startDate: `${year}-09-01`, endDate: `${year+1}-01-31`, hidden: false, needsSchedule: false, hasSavedSchedule: false })
  await page.getByRole('button', { name: '刷新', exact: true }).click()
  const rows = page.locator('.el-table__body tr')
  await expect(rows).toHaveCount(25)
  await expect(rows.nth(0)).toContainText('2028-2030 学年第二学期')
  await expect(rows.nth(1)).toContainText('2028-2030 学年第一学期')
  await expect(rows.nth(2)).toContainText('2025-2026 学年第二学期')
  await expect(rows.nth(3)).toContainText('2025-2026 学年第一学期')
  const viewport = page.locator('.semester-table .el-scrollbar__wrap')
  await expect.poll(() => viewport.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
  const headerTop = await page.locator('.el-table__header-wrapper').evaluate(el => el.getBoundingClientRect().top)
  await rows.last().getByRole('button', { name: '隐藏', exact: true }).scrollIntoViewIfNeeded()
  await expect.poll(() => viewport.evaluate(el => el.scrollTop)).toBeGreaterThan(0)
  await expect(rows.last()).toContainText('2000-2001 学年第一学期')
  await expect(page.locator('.semester-table .el-scrollbar__bar.is-vertical')).toBeVisible()
  expect(await page.locator('.el-table__header-wrapper').evaluate(el => el.getBoundingClientRect().top)).toBeCloseTo(headerTop, 0)
  await page.screenshot({ path: '../.codex/local-acceptance/semester-list-overflow.png', fullPage: true, animations: 'disabled' })
  await page.setViewportSize({ width: 1440, height: 768 })
  await expect.poll(() => page.locator('.semester-table').evaluate(el => el.getBoundingClientRect().bottom <= window.innerHeight - 20)).toBe(true)

})
test('failed initial load has visible retry and never falls back to a hardcoded list', async ({ page }) => {
  await setup(page, { failLoad: true }); await page.goto('/import')
  await expect(page.getByText('测试学期加载失败', { exact: true })).toBeVisible()
  await expect(page.locator('.semester-select').getByRole('combobox')).toBeDisabled()
  await page.getByRole('button', { name: '重新加载学期', exact: true }).click()
  await expect(page.locator('.import-page')).toBeVisible()
  await expect(page.locator('.semester-select')).toContainText('2025-2026 学年第二学期')
})
test('hiding a history semester immediately removes it from homepage options and can be restored', async ({ page }) => {
  await setup(page); await settings(page)
  const row = page.getByRole('row').filter({ hasText: '2025-2026 学年第一学期' })
  await row.getByRole('button', { name: '隐藏', exact: true }).click()
  await expect(row).toContainText('已隐藏')
  await page.locator('.nav-back').click(); await page.goto('/import'); await page.locator('.semester-select').click()
  await expect(page.getByRole('option').filter({ hasText: '2025-2026 学年第一学期' })).toHaveCount(0)
  await page.keyboard.press('Escape'); await settings(page)
  await row.getByRole('button', { name: '显示', exact: true }).click()
  await expect(row).toContainText('历史学期')
})
test('failed mutations preserve the list and expose server version conflict', async ({ page }) => {
  await setup(page, { failWrite: true }); await settings(page)
  const row = page.getByRole('row').filter({ hasText: '2025-2026 学年第一学期' })
  await row.getByRole('button', { name: '隐藏', exact: true }).click()
  await expect(page.getByText('学期设置已变化，请重新加载后重试', { exact: true })).toBeVisible()
  await expect(row).toContainText('历史学期')
  await expect(row.getByRole('button', { name: '隐藏', exact: true })).toBeEnabled()
})
test('delete cancellation sends no request and current semester actions remain disabled', async ({ page }) => {
  const { requests } = await setup(page); await settings(page)
  const current = page.getByRole('row').filter({ hasText: '2025-2026 学年第二学期' })
  await expect(current.getByRole('button', { name: '隐藏', exact: true })).toBeDisabled()
  await expect(current.getByRole('button', { name: '删除', exact: true })).toBeDisabled()
  const row = page.getByRole('row').filter({ hasText: '2025-2026 学年第一学期' })
  await row.getByRole('button', { name: '删除', exact: true }).click()
  await page.getByRole('dialog', { name: '删除历史学期', exact: true }).getByRole('button', { name: '取消', exact: true }).click()
  expect(requests).toHaveLength(0); await expect(row).toBeVisible()
})
test('a deleted local selection falls back to the server current semester', async ({ page }) => {
  await setup(page, { staleStorage: true }); await page.goto('/import')
  await expect(page.locator('.semester-select')).toContainText('2025-2026 学年第二学期')
  await expect.poll(() => page.evaluate(() => localStorage.getItem('schedule-semester-selection'))).toBe('2025-2026-2')
})
