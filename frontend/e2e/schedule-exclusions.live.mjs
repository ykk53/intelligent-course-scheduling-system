import { chromium } from 'playwright'
import { expect } from '@playwright/test'
import path from 'node:path'

const api = process.env.ICSS_EXCLUSION_API
const token = process.env.ICSS_EXCLUSION_TOKEN
const first = Number(process.env.ICSS_EXCLUSION_FIRST)
const report = process.env.ICSS_EXCLUSION_REPORT
if (!api || !token || !first || !report) throw new Error('Missing live acceptance configuration')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
  await page.addInitScript(value => {
    localStorage.setItem('icss_access_token', value)
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  }, token)
  // Forward every API request to the isolated real server. No synthetic responses.
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) { await route.continue(); return }
    const response = await route.fetch({ url: api + url.pathname + url.search })
    await route.fulfill({ response })
  })
  const apiGet = async endpoint => {
    const response = await page.request.get(api + '/api' + endpoint, { headers: { Authorization: 'Bearer ' + token } })
    const body = await response.json(); expect(body.code).toBe(0); return body.data
  }
  const settings = () => page.getByRole('dialog', { name: '排课设置', exact: true })
  const open = async () => {
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await settings().locator('.setting-section').filter({ hasText: '5. 不参与排课的课程' }).getByRole('button', { name: '查看课程', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '不参与排课的课程', exact: true })
    await expect(dialog.getByText('EX001 · 排除验收课程1', { exact: false })).toBeVisible()
    return dialog
  }
  const move = async (dialog, text, exclude = true) => {
    await dialog.locator('.el-transfer-panel').nth(exclude ? 0 : 1).locator('.el-transfer-panel__item').filter({ hasText: text }).click()
    await dialog.getByRole('button', { name: exclude ? '排除课程' : '恢复排课', exact: true }).click()
  }
  const save = async dialog => {
    await dialog.getByRole('button', { name: '保存排除设置', exact: true }).click()
    await expect(dialog).not.toBeVisible()
    await expect(page.getByText('排除课程已保存', { exact: true }).last()).toBeVisible()
  }
  await page.goto('http://localhost:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  let dialog = await open()
  await move(dialog, 'EX001')
  await page.screenshot({ path: path.join(report, 'live-transfer.png'), fullPage: true })
  await save(dialog)
  await expect(settings().getByText('已排除 2 门课', { exact: true })).toBeVisible()
  await settings().getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.left .course-card').filter({ hasText: '排除验收课程1' })).toHaveCount(0)
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.left .course-card').filter({ hasText: '排除验收课程1' })).toHaveCount(0)
  dialog = await open(); await move(dialog, 'EX001', false); await save(dialog)
  await settings().getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.left .course-card').filter({ hasText: '排除验收课程1' })).toHaveCount(1)
  const transfer = await page.evaluateHandle(courseId => {
    const data = new DataTransfer(); data.setData('payload', JSON.stringify({ courseId, placementId: null })); return data
  }, first)
  await page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').nth(1).dispatchEvent('drop', { dataTransfer: transfer })
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  expect((await apiGet('/schedules?semester=2025-2026-2')).placements).toHaveLength(2)
  dialog = await open(); await move(dialog, 'EX001'); await save(dialog)
  expect((await apiGet('/schedules?semester=2025-2026-2')).placements).toHaveLength(0)
  await settings().getByRole('button', { name: '返回', exact: true }).click()
  dialog = await open(); await move(dialog, 'EX001', false); await save(dialog)
  await settings().getByRole('button', { name: '返回', exact: true }).click()
  dialog = await open(); await move(dialog, 'EX002'); await dialog.getByRole('button', { name: '取消', exact: true }).click()
  const rows = (await apiGet('/schedules/exclusions?semester=2025-2026-2')).courses
  expect(rows.filter(row => row.excluded)).toHaveLength(1)
  await page.screenshot({ path: path.join(report, 'live-settings.png'), fullPage: true })
  console.log('PASS: real MySQL/HTTP/Edge exclusion, refresh, restore, combined-class placement removal, cancellation and course codes')
} finally { await browser.close() }
