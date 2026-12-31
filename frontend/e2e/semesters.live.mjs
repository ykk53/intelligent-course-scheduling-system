import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const base = process.env.ICSS_SEMESTER_API, token = process.env.ICSS_SEMESTER_TOKEN
const userToken = process.env.ICSS_SEMESTER_USER_TOKEN, report = process.env.ICSS_SEMESTER_REPORT
assert(base && token && userToken && report)
const scenarios = [], errors = [], writes = []
async function api(resource, method = 'GET', body) {
  const result = await (await fetch(`${base}/api${resource}`, { method,
    headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: body ? JSON.stringify(body) : undefined })).json()
  assert.equal(result.code, 0, result.message); return result.data
}
let beforeA = await api('/schedules?semester=2030-2031-1')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1050 } })
  await context.addInitScript(value => { localStorage.setItem('icss_access_token', value); if (!localStorage.getItem('schedule-semester-selection')) localStorage.setItem('schedule-semester-selection', '2030-2031-1') }, token)
  await context.addInitScript(() => { window.print = () => { document.documentElement.dataset.printed = 'true' } })
  const page = await context.newPage(); page.on('pageerror', e => errors.push(e.message))
  await context.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (request.method() !== 'GET') writes.push({ path: url.pathname, body: request.postDataJSON() })
    await route.fulfill({ response: await route.fetch({ url: base + url.pathname + url.search }) })
  })
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page.getByText('隔离验收同名课程', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.placed-name')).toContainText('隔离验收同名课程')
  scenarios.push('bootstrap loads current semester and its saved schedule')

  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: '2031-2032' }).click()
  const leave = page.getByRole('dialog', { name: '提示', exact: true })
  await expect(leave).toContainText('当前排课修改尚未保存')
  await leave.getByLabel('Close this dialog').click()
  assert.equal(await page.evaluate(() => localStorage.getItem('schedule-semester-selection')), '2030-2031-1')
  assert.deepEqual(await api('/schedules?semester=2030-2031-1'), beforeA)
  scenarios.push('cancel switching retains original semester and unsaved changes')
  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: '2031-2032' }).click()
  await leave.getByRole('button', { name: '直接离开', exact: true }).click()
  await expect(page).toHaveURL(/history-export/)
  await expect(page.locator('.history-empty')).toBeVisible()
  await expect(page.locator('.paper')).toHaveCount(0)
  assert.deepEqual(await api('/schedules?semester=2030-2031-1'), beforeA)
  scenarios.push('discard switching clears previous course and timetable display')

  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: '2030-2031' }).click()
  await expect(page).toHaveURL(/import/)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.placed-name')).toContainText('隔离验收同名课程')
  scenarios.push('returning to current restores server data without carrying discarded state')
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: '2031-2032' }).click()
  await leave.getByRole('button', { name: '保存并离开', exact: true }).click()
  await expect(page).toHaveURL(/history-export/)
  assert.deepEqual((await api('/schedules?semester=2030-2031-1')).placements, [])
  await api('/schedules/save', 'POST', { semester: '2030-2031-1', placements: beforeA.placements, rulesVersion: beforeA.rules.version })
  beforeA = await api('/schedules?semester=2030-2031-1')
  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: '2030-2031' }).click()
  await expect(page).toHaveURL(/import/)
  scenarios.push('save and switch commits to the original semester and can be restored independently')


  await page.goto('http://127.0.0.1:5173/settings')
  await page.getByRole('button', { name: '学期设置', exact: true }).click()
  const currentRow = page.getByRole('row').filter({ hasText: '2030-2031 学年第一学期' })
  await expect(currentRow.getByRole('button', { name: '隐藏', exact: true })).toBeDisabled()
  await expect(currentRow.getByRole('button', { name: '删除', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: '新增学期', exact: true }).click()
  const create = page.getByRole('dialog', { name: '新增学期', exact: true })
  await create.getByRole('spinbutton', { name: '起始学年' }).fill('2032'); await create.getByRole('spinbutton', { name: '起始学年' }).press('Tab')
  await create.getByRole('spinbutton', { name: '结束学年' }).fill('2034'); await create.getByRole('spinbutton', { name: '结束学年' }).press('Tab')
  await expect(create.getByText('开始日期', { exact: true })).toHaveCount(0)
  await expect(create.getByText('结束日期', { exact: true })).toHaveCount(0)
  await create.getByRole('button', { name: '新增', exact: true }).click()
  await expect(create).not.toBeVisible()
  let row = page.getByRole('row').filter({ hasText: '2032-2034 学年第一学期' })
  await expect(row).toBeVisible()
  await page.screenshot({ path: path.join(report, 'semester-settings.png'), animations: 'disabled', fullPage: true })
  scenarios.push('settings navigation order, creation, independent years and current actions')

  await row.getByRole('button', { name: '隐藏', exact: true }).click()
  await expect(row).toContainText('已隐藏')
  await page.reload(); await page.getByRole('button', { name: '学期设置', exact: true }).click()
  row = page.getByRole('row').filter({ hasText: '2032-2034 学年第一学期' })
  await expect(row.getByRole('button', { name: '显示', exact: true })).toBeVisible()
  await row.getByRole('button', { name: '显示', exact: true }).click()
  scenarios.push('hide, persisted reload and restore visibility')

  await row.getByRole('button', { name: '设为当前', exact: true }).click()
  await page.getByRole('dialog', { name: '设置当前待排学期', exact: true }).getByRole('button', { name: '取消', exact: true }).click()
  assert.equal((await api('/semesters')).currentSemesterCode, '2030-2031-1')
  await row.getByRole('button', { name: '设为当前', exact: true }).click()
  await page.getByRole('dialog', { name: '设置当前待排学期', exact: true }).getByRole('button', { name: '确认设置', exact: true }).click()
  await expect(page.locator('.current-semester')).toContainText('2032-2034 学年第一学期')
  await page.locator('.nav-back').click()
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page).toHaveURL(/import/)
  await expect(page.locator('.semester-select')).toContainText('2032-2034')
  await expect(page.locator('.import-page')).not.toContainText('隔离验收同名课程')
  scenarios.push('cancel and confirm current semester update immediately synchronize homepage')

  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: '2030-2031' }).click()
  await expect(page).toHaveURL(/history-export/)
  await expect(page.locator('.paper')).toContainText('隔离验收同名课程')
  await page.screenshot({ path: path.join(report, 'archived-timetable.png'), fullPage: true, animations: 'disabled' })
  assert.deepEqual(await api('/schedules?semester=2030-2031-1'), beforeA)
  scenarios.push('former current saved timetable and original rules are available as history')
  await page.evaluate(() => {
    const open = window.open.bind(window)
    window.open = (...args) => {
      const popup = open(...args)
      if (popup) popup.print = () => { popup.document.documentElement.dataset.printed = 'true' }
      return popup
    }
  })
  const popupPromise = page.waitForEvent('popup')
  await page.getByRole('button', { name: '生成标准格式 PDF', exact: true }).click()
  const popup = await popupPromise
  await expect(popup.locator('.paper')).toContainText('2030-2031')
  await expect(popup.locator('.paper')).toContainText('隔离验收同名课程')
  await expect(popup.locator('html')).toHaveAttribute('data-printed', 'true', { timeout: 10000 })
  await popup.pdf({ path: path.join(report, 'archived-timetable.pdf'), landscape: true, format: 'A4', printBackground: true, preferCSSPageSize: true })
  await popup.close()
  scenarios.push('history export prints the selected semester and its saved data')


  await page.goto('http://127.0.0.1:5173/settings')
  await page.getByRole('button', { name: '学期设置', exact: true }).click()
  const old = page.getByRole('row').filter({ hasText: '2030-2031 学年第一学期' })
  await old.getByRole('button', { name: '设为当前', exact: true }).click()
  await page.getByRole('dialog', { name: '设置当前待排学期', exact: true }).getByRole('button', { name: '确认设置', exact: true }).click()
  row = page.getByRole('row').filter({ hasText: '2032-2034 学年第一学期' })
  await row.getByRole('button', { name: '删除', exact: true }).click()
  await page.getByRole('dialog', { name: '删除历史学期', exact: true }).getByRole('button', { name: '取消', exact: true }).click()
  await expect(row).toBeVisible()
  await row.getByRole('button', { name: '删除', exact: true }).click()
  await page.getByRole('dialog', { name: '删除历史学期', exact: true }).getByRole('button', { name: '确认删除', exact: true }).click()
  await expect(row).toHaveCount(0)
  scenarios.push('cancel and confirm deletion preserve current and original data')

  await page.evaluate(value => localStorage.setItem('icss_access_token', value), userToken)
  await page.reload(); await page.getByRole('button', { name: '学期设置', exact: true }).click()
  const ordinary = page.getByRole('row').filter({ hasText: '2031-2032 学年第一学期' })
  await ordinary.getByRole('button', { name: '隐藏', exact: true }).click()
  await expect(ordinary).toContainText('已隐藏')
  await ordinary.getByRole('button', { name: '显示', exact: true }).click()
  scenarios.push('ordinary signed-in users can manage semester settings')
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'live-browser-result.json'), JSON.stringify({ passed: true, scenarios, pageErrors: errors, writes: writes.length }, null, 2))
  console.log(JSON.stringify({ passed: true, scenarios: scenarios.length, pageErrors: errors.length }))
} catch (error) {
  await fs.writeFile(path.join(report, 'live-browser-failure.json'), JSON.stringify({ scenarios, error: String(error), errors }, null, 2))
  throw error
} finally { await browser.close() }
