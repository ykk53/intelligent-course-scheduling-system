import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const base = process.env.ICSS_PARTICIPATION_API
const token = process.env.ICSS_PARTICIPATION_TOKEN
const report = process.env.ICSS_PARTICIPATION_REPORT
assert(base && token && report)
const semester = '2025-2026-2'
async function api(resource) {
  const response = await fetch(`${base}/api${resource}`, { headers: { Authorization: `Bearer ${token}` } })
  const result = await response.json(); assert.equal(result.code, 0, result.message); return result.data
}
const initialSchedule = await api(`/schedules?semester=${semester}`)
const initialExclusions = await api(`/schedules/exclusions?semester=${semester}`)
const affected = initialExclusions.courses.find(c => c.courseName === 'GIS开发大赛实训')
assert(affected.excluded)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const errors = [], writes = []
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1050 } })
  page.on('pageerror', e => errors.push(e.message))
  await page.addInitScript(value => { localStorage.setItem('icss_access_token', value); localStorage.setItem('schedule-semester-selection', '2025-2026-2') }, token)
  await page.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (request.method() !== 'GET' && !url.pathname.endsWith('/participation-preview')) writes.push(url.pathname)
    const response = await route.fetch({ url: base + url.pathname + url.search })
    await route.fulfill({ response })
  })
  await page.goto('http://127.0.0.1:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  async function apply() {
    await page.getByRole('button', { name: '方案草稿', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '方案草稿', exact: true })
    await dialog.getByRole('button', { name: '应用', exact: true }).first().click()
    await expect(dialog).not.toBeVisible()
    await expect(page.locator('.draft-pending')).toContainText('1 门课程待恢复参与排课')
  }
  const confirmation = page.getByRole('dialog', { name: '恢复课程参与排课', exact: true })
  await apply()
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(confirmation).toContainText('GIS开发大赛实训')
  await expect(confirmation).toContainText('RESTORE001')
  await page.screenshot({ path: path.join(report, 'live-restoration-confirmation.png'), animations: 'disabled' })
  await confirmation.getByRole('button', { name: '取消', exact: true }).click()
  assert.deepEqual(await api(`/schedules/exclusions?semester=${semester}`), initialExclusions)
  assert.deepEqual(await api(`/schedules?semester=${semester}`), initialSchedule)
  assert.deepEqual(writes, [])
  await page.keyboard.press('Control+z'); await expect(page.locator('.draft-pending')).toHaveCount(0)
  await apply()
  await page.locator('.toolbar .el-dropdown__caret-button').click()
  await page.getByRole('menuitem', { name: '保存到方案', exact: true }).click()
  const draftDialog = page.getByRole('dialog', { name: '方案草稿', exact: true })
  await draftDialog.getByRole('button', { name: '保存到此方案', exact: true }).nth(2).click()
  const naming = page.getByRole('dialog', { name: '命名方案', exact: true })
  await naming.getByRole('textbox').fill('真实参与恢复备份')
  await naming.getByRole('button', { name: '保存方案', exact: true }).click()
  await expect(confirmation).toBeVisible()
  await confirmation.getByRole('button', { name: '移出名单并保存', exact: true }).click()
  await expect(draftDialog.getByText('真实参与恢复备份', { exact: true })).toBeVisible()
  const restored = await api(`/schedules/exclusions?semester=${semester}`)
  assert.equal(restored.courses.find(c => c.courseId === affected.courseId).excluded, false)
  assert.deepEqual(await api(`/schedules?semester=${semester}`), initialSchedule)
  await draftDialog.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(page.locator('.draft-pending')).not.toContainText('待恢复参与排课')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.locator('.draft-pending')).toHaveCount(0)
  assert.equal((await api(`/schedules?semester=${semester}`)).placements.length, 3)
  await page.reload(); await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click(); await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.locator('.toolbar .el-select').click()
  await page.getByRole('option', { name: '恢复验收甲班', exact: true }).click()
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await page.screenshot({ path: path.join(report, 'live-saved-workbench.png'), fullPage: true, animations: 'disabled' })
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'live-browser-result.json'), JSON.stringify({ passed: true,
    scenarios: ['真实方案应用', '确认名单字段', '取消不写入', '撤销', '保存草稿并恢复名单', '当前课表保持', '保存修改', '刷新重入', '合班完整保留'],
    mutations: writes, pageErrors: errors }, null, 2))
} finally { await browser.close() }
