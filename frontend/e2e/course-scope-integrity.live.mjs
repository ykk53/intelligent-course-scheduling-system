import { createRequire } from 'node:module'
import path from 'node:path'
import fs from 'node:fs'

const root = process.env.ICSS_FIX_ROOT, report = process.env.ICSS_FIX_REPORT
const token = process.env.ICSS_FIX_TOKEN, port = Number(process.env.ICSS_SCOPE_PORT)
const semester = process.env.ICSS_SCOPE_SEMESTER
if (!root || !report || !token || !port || port === 8080) throw new Error('An isolated backend is required')
const require = createRequire(path.join(root, 'Intelligent Course Scheduling System fontend/package.json'))
const { chromium, expect } = require('@playwright/test')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const errors = [], writes = []
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
  page.on('pageerror', e => errors.push(e.message))
  await page.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (!['GET', 'HEAD', 'OPTIONS'].includes(request.method())) {
      writes.push({ method: request.method(), path: url.pathname, isolatedPort: port })
      if (request.method() !== 'POST' || url.pathname !== '/api/courses/import') return route.abort()
    }
    // Preserve Chromium's multipart file stream; postDataBuffer omits uploaded file bytes.
    await route.continue({ url: `http://127.0.0.1:${port}${url.pathname}${url.search}`,
      headers: { ...request.headers(), authorization: `Bearer ${token}` } })
  })
  await page.addInitScript(value => {
    localStorage.setItem('icss_access_token', value.token)
    localStorage.setItem('schedule-semester-selection', value.semester)
  }, { token, semester })
  await page.goto('http://localhost:5173/import')
  await expect(page.getByText('已解析 1007 门课程', { exact: true })).toBeVisible({ timeout: 30000 })
  await page.locator('input[type="file"]').setInputFiles(path.join(report, 'browser-import.xlsx'))
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  await expect(page.getByText('已解析 1009 门课程', { exact: true })).toBeVisible({ timeout: 90000 })
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 30000 })
  for (const keyword of ['教育', '见习', '教育见习']) {
    await page.getByRole('textbox', { name: '搜索待排课程' }).fill(keyword)
    await expect(page.locator('.left .course-card')).toHaveCount(3)
  }
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.locator('.setting-section').filter({ hasText: '5. 不参与排课的课程' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '不参与排课的课程', exact: true })
  const left = dialog.locator('.el-transfer-panel').first()
  await expect(dialog.getByRole('alert')).toHaveCount(0)
  await expect(left.locator('.el-transfer-panel__item')).toHaveCount(1009)
  for (const keyword of ['教育', '见习', '教育见习']) {
    await left.getByPlaceholder('搜索课程代码、名称、教学班或教师').fill(keyword)
    await expect(left.locator('.el-transfer-panel__item:visible')).toHaveCount(3)
  }
  for (const row of await left.locator('.el-transfer-panel__item:visible').all()) {
    await expect(row.getByRole('checkbox')).toBeEnabled()
    await row.click()
  }
  await dialog.getByRole('button', { name: '排除课程', exact: true }).click()
  const right = dialog.locator('.el-transfer-panel').nth(1)
  await expect(right.locator('.el-transfer-panel__item')).toHaveCount(3)
  await page.screenshot({ path: path.join(report, 'isolated-import-1009.png'), fullPage: true })
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  expect(writes).toHaveLength(1)
  expect(errors).toEqual([])
  const result = { passed: true, port, actualImportsThroughBrowser: 1, courseCount: 1009,
    matchingEducationCourses: 3, keywords: ['教育', '见习', '教育见习'], writes, pageErrors: errors }
  fs.writeFileSync(path.join(report, 'isolated-browser.json'), JSON.stringify(result, null, 2))
  console.log(JSON.stringify(result))
} finally { await browser.close() }
