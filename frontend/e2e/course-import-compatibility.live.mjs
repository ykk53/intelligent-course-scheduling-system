import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const base = process.env.ICSS_IMPORT_API
const token = process.env.ICSS_IMPORT_TOKEN
const report = process.env.ICSS_IMPORT_REPORT
const source = process.env.ICSS_IMPORT_SOURCE
const invalid = process.env.ICSS_IMPORT_INVALID
const semester = process.env.ICSS_IMPORT_SEMESTER
assert(base && token && report && source && invalid && semester)
const target = new URL(base)
assert.equal(target.hostname, '127.0.0.1')
assert.notEqual(target.port, '8080', 'write acceptance must use the disposable backend')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
const pageErrors = []
page.on('pageerror', error => pageErrors.push(error.message))
await page.addInitScript(value => {
  localStorage.setItem('icss_access_token', value.token)
  localStorage.setItem('schedule-semester-selection', value.semester)
}, { token, semester })
await page.route('**/api/**', async route => {
  const req = route.request(), url = new URL(req.url())
  if (!url.pathname.startsWith('/api/')) return route.continue()
  // Chromium's postDataBuffer omits uploaded file bytes; preserve the browser's original multipart stream.
  await route.continue({ url: base + url.pathname + url.search, headers: { ...req.headers(), authorization: `Bearer ${token}` } })
})
try {
  await page.goto('http://127.0.0.1:5173/import')
  const help = page.getByRole('button', { name: '查看导入字段要求', exact: true })
  await help.click()
  const bubble = page.getByRole('tooltip')
  await expect(bubble).toBeVisible()
  await expect(bubble).toHaveText('课程名称，课程代码，教学班组成，教学班，总学时（或课程总学时），教师姓名，周次，校区；可选分项：课程理论/实验/实践总学时')
  await expect(page.getByRole('dialog')).toHaveCount(0)
  await page.screenshot({ path: path.join(report, 'field-help.png'), fullPage: true, animations: 'disabled' })
  await page.getByRole('heading', { name: '数据预览', exact: true }).click()
  await expect(bubble).toBeHidden()
  const rounds = []
  for (let round = 1; round <= 2; round++) {
    await page.locator('input[type="file"]').setInputFiles(source)
    const imported = page.waitForResponse(response => new URL(response.url()).pathname === '/api/courses/import', { timeout: 45000 })
    await page.getByRole('button', { name: '解析并校验数据' }).click()
    const result = await (await imported).json()
    assert.equal(result.code, 0); assert.equal(result.data.successRows, 395)
    await expect(page.getByText('已解析 395 门课程', { exact: true })).toBeVisible({ timeout: 15000 })
    await expect(page.locator('.native-preview-table tbody tr')).toHaveCount(50)
    await expect(page.getByRole('button', { name: '下一步：智能排课' })).toBeEnabled()
    await page.reload()
    await expect(page.getByText('已解析 395 门课程', { exact: true })).toBeVisible()
    rounds.push({ round, importedTasks: 395, reloadPreserved: true })
  }
  await page.locator('input[type="file"]').setInputFiles(invalid)
  const rejected = page.waitForResponse(response => new URL(response.url()).pathname === '/api/courses/import')
  await page.getByRole('button', { name: '解析并校验数据' }).click()
  const rejection = await (await rejected).json(); assert.equal(rejection.code, 4002)
  await expect(page.getByText('缺少必要字段：教学班组成、总学时、课程代码、教学班；请按列名提供表头', { exact: true })).toBeVisible()
  await expect(page.getByText('已解析 395 门课程', { exact: true })).toBeVisible()
  await page.screenshot({ path: path.join(report, 'import-error-preserved.png'), fullPage: true, animations: 'disabled' })
  assert.deepEqual(pageErrors, [])
  await fs.writeFile(path.join(report, 'live-browser.json'), JSON.stringify({ passed: true, rounds, fieldHelpBubble: true, rejectedImportPreserved: true, pageErrors }, null, 2))
  console.log('Real browser: field help, 2 complete sample imports, reloads, and rejected import passed.')
} catch (error) {
  await page.screenshot({ path: path.join(report, 'live-browser-failure.png'), fullPage: true, animations: 'disabled' })
  throw error
} finally { await browser.close() }
