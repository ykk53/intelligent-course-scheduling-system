import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const token = process.env.ICSS_POOL_TOKEN
const report = process.env.ICSS_POOL_REPORT
assert(token && report)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const writes = [], errors = []
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(value => {
    localStorage.setItem('icss_access_token', value)
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  }, token)
  await page.route('**/api/**', async route => {
    if (route.request().method() !== 'GET') {
      writes.push(new URL(route.request().url()).pathname); await route.abort('blockedbyclient'); return
    }
    await route.continue()
  })
  const response = await fetch('http://127.0.0.1:8080/api/courses?semester=2025-2026-2&pageSize=1000', { headers: { Authorization: `Bearer ${token}` } })
  const result = await response.json(); assert.equal(result.code, 0); assert(result.data.records.length > 0)
  assert(result.data.records.every(course => Object.hasOwn(course, 'courseCode')))
  await page.goto('http://127.0.0.1:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  const count = await page.locator('.left .course-card').count()
  const search = page.getByRole('textbox', { name: '搜索待排课程' })
  await search.fill('不存在的只读验收关键词')
  if (count) await expect(page.getByText('未找到匹配课程', { exact: true })).toBeVisible()
  await search.fill(''); await expect(page.locator('.left .course-card')).toHaveCount(count)
  await page.locator('.left').getByRole('button', { name: '新增课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增课程', exact: true })
  await dialog.getByRole('textbox', { name: '课程名称', exact: true }).fill('只读验收，不提交')
  await expect(dialog.getByText('用途', { exact: true })).toHaveCount(0)
  await page.screenshot({ path: path.join(report, 'local-create-dialog.png'), fullPage: true, animations: 'disabled' })
  await dialog.getByRole('button', { name: '取消', exact: true }).click(); await expect(dialog).not.toBeVisible()
  await expect(page.locator('.left .course-card')).toHaveCount(count)
  await page.screenshot({ path: path.join(report, 'local-workbench.png'), fullPage: true, animations: 'disabled' })
  assert.deepEqual(writes, []); assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'local-readonly-browser-results.json'), JSON.stringify({ passed: true,
    courseCount: result.data.total, poolCardCount: count, writes, errors }, null, 2))
  console.log(JSON.stringify({ passed: true, courseCount: result.data.total, poolCardCount: count, writes: 0, errors: 0 }))
} finally { await browser.close() }
