import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const token = process.env.ICSS_LOCAL_TOKEN, report = process.env.ICSS_LOCAL_REPORT
assert(token && report)
async function api(resource) {
  const result = await (await fetch(`http://127.0.0.1:8080/api${resource}`, { headers: { Authorization: `Bearer ${token}` } })).json()
  assert.equal(result.code, 0, result.message); return result.data
}
const settings = await api('/semesters')
for (const semester of settings.semesters) {
  const [start, end, term] = semester.code.split('-')
  semester.name = `${start}-${end} 学年第${term === '1' ? '一' : '二'}学期`
}
const current = settings.semesters.find(s => s.code === settings.currentSemesterCode)
assert(current)
const legacySemester = settings.semesters.find(s => s.code === '2025-2026-1')
assert(legacySemester && !legacySemester.hidden && !legacySemester.needsSchedule)
const initialCourses = await api(`/courses?semester=${current.code}&pageSize=1000`)
const initialSchedule = await api(`/schedules?semester=${current.code}`)
const writes = [], errors = []
const browser = await chromium.launch({ channel: 'msedge', headless: true })
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1050 } })
  await context.addInitScript(({ token, code }) => { localStorage.setItem('icss_access_token', token); localStorage.setItem('schedule-semester-selection', code) }, { token, code: current.code })
  const page = await context.newPage(); page.on('pageerror', e => errors.push(e.message))
  await context.route('**/api/**', route => {
    if (route.request().method() !== 'GET') { writes.push(new URL(route.request().url()).pathname); return route.abort('blockedbyclient') }
    return route.continue()
  })
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page.locator('.semester-select')).toContainText(current.name)
  await expect(page.locator('.import-page')).toBeVisible()
  await page.getByRole('button', { name: '设置', exact: true }).click()
  await page.getByRole('button', { name: '学期设置', exact: true }).click()
  await expect(page.locator('.settings-nav .nav-item')).toHaveText(['排课规则', '学期设置', '排课助手设置', '关于'])
  await expect(page.locator('.current-semester')).toContainText(current.name)
  const row = page.getByRole('row').filter({ hasText: current.name })
  await expect(row.getByRole('button', { name: '隐藏', exact: true })).toBeDisabled()
  await expect(row.getByRole('button', { name: '删除', exact: true })).toBeDisabled()
  await page.getByRole('button', { name: '新增学期', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新增学期', exact: true })
  await expect(dialog.getByRole('spinbutton', { name: '起始学年' })).toBeEnabled()
  await expect(dialog.getByRole('spinbutton', { name: '结束学年' })).toBeEnabled()
  await expect(dialog.getByText('开始日期', { exact: true })).toHaveCount(0)
  await expect(dialog.getByText('结束日期', { exact: true })).toHaveCount(0)
  await expect(page.getByRole('columnheader', { name: '起止日期', exact: true })).toHaveCount(0)
  await page.screenshot({ path: path.join(report, 'semester-year-inputs.png'), animations: 'disabled' })
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await page.screenshot({ path: path.join(report, 'local-semester-settings.png'), animations: 'disabled', fullPage: true })
  await page.locator('.nav-back').click()
  await expect(page.locator('.semester-select')).toContainText(current.name)
  await page.locator('.semester-select').click()
  await expect(page.getByRole('option')).toHaveCount(settings.semesters.filter(s => !s.hidden).length)
  await page.keyboard.press('Escape')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.screenshot({ path: path.join(report, 'local-workbench.png'), fullPage: true, animations: 'disabled' })
  await page.locator('.semester-select').click()
  await expect(page.getByRole('option').filter({ hasText: legacySemester.name })).toBeVisible()
  await page.getByRole('option').filter({ hasText: legacySemester.name }).click()
  await expect(page).toHaveURL(/history-export/)
  await expect(page.locator('.semester-select')).toContainText(legacySemester.name)
  await expect(page.getByRole('button', { name: '方案草稿', exact: true })).toHaveCount(0)
  await page.screenshot({ path: path.join(report, 'restored-2025-2026-1.png'), fullPage: true, animations: 'disabled' })
  await page.locator('.semester-select').click()
  await page.getByRole('option').filter({ hasText: current.name }).click()
  await expect(page).toHaveURL(/import/)
  assert.deepEqual(await api(`/schedules?semester=${current.code}`), initialSchedule)
  assert.deepEqual(await api(`/courses?semester=${current.code}&pageSize=1000`), initialCourses)
  assert.deepEqual(writes, []); assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'local-browser-result.json'), JSON.stringify({ passed: true, currentSemester: current.code, semesterCount: settings.semesters.length, courseCount: initialCourses.total, pageErrors: errors, writes, legacySemesterRestored: true }, null, 2))
  console.log(JSON.stringify({ passed: true, sourceApi: 8080, courseCount: initialCourses.total, writeRequests: 0, pageErrors: 0 }))
} finally { await browser.close() }
