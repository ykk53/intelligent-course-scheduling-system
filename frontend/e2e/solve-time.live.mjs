import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
const api = process.env.ICSS_SOLVE_API, ui = process.env.ICSS_SOLVE_UI, token = process.env.ICSS_SOLVE_TOKEN
const out = process.env.ICSS_SOLVE_OUT, semester = process.env.ICSS_SOLVE_SEMESTER
assert(api && ui && token && out && semester)
assert.equal(new URL(api).hostname, '127.0.0.1')
assert.notEqual(new URL(api).port, '8080')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1700, height: 1100 } })
const errors = [], writes = []
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
await page.route('**/*', async route => {
  const request = route.request(), url = new URL(request.url())
  if (!url.pathname.startsWith('/api/')) return route.continue()
  if (request.method() === 'PUT') writes.push(url.pathname)
  await route.continue({ url: api + '/' + url.pathname.slice(5) + url.search,
    headers: { ...request.headers(), authorization: `Bearer ${token}` } })
})
try {
  await page.goto(ui + '/settings')
  const select = page.locator('.solve-time-controls .el-select')
  await expect(page.locator('.solve-time-controls .el-select')).toContainText('2 分钟（默认）')
  const row = page.locator('.solve-time-row')
  await expect(row.locator('xpath=preceding-sibling::*[1]')).toContainText('允许跨时间段排课')
  await select.click(); await page.getByRole('option', { name: '10 分钟', exact: true }).click()
  assert.equal(writes.length, 0)
  await page.reload(); await expect(page.locator('.solve-time-controls .el-select')).toContainText('2 分钟（默认）')
  await select.click(); await page.getByRole('option', { name: '自定义', exact: true }).click()
  const input = page.getByRole('spinbutton', { name: '自定义求解分钟数', exact: true })
  await input.fill('3'); await input.press('Tab')
  await page.getByRole('button', { name: '保存规则', exact: true }).click()
  await page.getByRole('button', { name: '我知道了', exact: true }).click()
  await page.reload(); await expect(input).toHaveValue('3')
  await page.screenshot({ path: path.join(out, 'settings-custom-3.png'), fullPage: true })
  await page.getByRole('button', { name: '恢复默认', exact: true }).click()
  await expect(page.locator('.solve-time-controls .el-select')).toContainText('2 分钟（默认）')
  await page.getByRole('button', { name: '取消修改', exact: true }).click()
  await expect(input).toHaveValue('3')
  await select.click(); await page.getByRole('option', { name: '5 分钟', exact: true }).click()
  await page.getByRole('button', { name: '保存规则', exact: true }).click()
  await page.getByRole('button', { name: '我知道了', exact: true }).click()
  await page.reload(); await expect(page.locator('.solve-time-controls .el-select')).toContainText('5 分钟')
  await page.screenshot({ path: path.join(out, 'settings-saved-5.png'), fullPage: true })
  assert.equal(writes.length, 2)
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(out, 'browser-live-result.json'), JSON.stringify({ passed: true, errors,
    savedMinutes: [3, 5], unsavedReloadRestoresSavedValue: true, cancelAndDefaults: true, writes }, null, 2))
} finally { await browser.close() }
