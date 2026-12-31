import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const token = process.env.ICSS_PARTICIPATION_TOKEN, report = process.env.ICSS_PARTICIPATION_REPORT
assert(token && report)
const headers = { Authorization: `Bearer ${token}` }, semester = '2025-2026-2'
async function api(resource) {
  const response = await fetch('http://127.0.0.1:8080/api' + resource, { headers })
  const result = await response.json(); assert.equal(result.code, 0, result.message); return result.data
}
const resources = [`/schedules/drafts?semester=${semester}`, `/schedules/exclusions?semester=${semester}`, `/schedules?semester=${semester}`]
const before = await Promise.all(resources.map(api))
assert(before[0][0].valid && before[0][1].valid)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const writes = [], previews = [], errors = [], results = []
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1050 } })
  page.on('pageerror', e => errors.push(e.message))
  await page.addInitScript(value => { localStorage.setItem('icss_access_token', value); localStorage.setItem('schedule-semester-selection', '2025-2026-2') }, token)
  await page.route('**/api/**', async route => {
    const request = route.request(), pathname = new URL(request.url()).pathname
    if (!pathname.startsWith('/api/')) return route.continue()
    if (request.method() !== 'GET') {
      if (request.method() === 'POST' && pathname === '/api/schedules/drafts/participation-preview') previews.push(pathname)
      else { writes.push(pathname); await route.abort('blockedbyclient'); return }
    }
    await route.continue()
  })
  await page.goto('http://127.0.0.1:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  for (const index of [0, 1]) {
    const replacing = await page.locator('.draft-pending').isVisible()
    await page.getByRole('button', { name: '方案草稿', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '方案草稿', exact: true })
    await expect(dialog.getByRole('button', { name: '应用', exact: true }).nth(index)).toBeEnabled()
    if (index === 0) await page.screenshot({ path: path.join(report, 'local-enabled-drafts.png'), animations: 'disabled' })
    await dialog.getByRole('button', { name: '应用', exact: true }).nth(index).click()
    const replace = page.getByRole('dialog', { name: '应用方案', exact: true })
    if (replacing) {
      await expect(replace).toBeVisible()
      await replace.getByRole('button', { name: '应用并替换', exact: true }).click()
    }
    await expect(dialog).not.toBeVisible()
    await expect(page.locator('.draft-pending')).toContainText('待恢复参与排课')
    await page.getByRole('button', { name: '保存修改', exact: true }).click()
    const confirmation = page.getByRole('dialog', { name: '恢复课程参与排课', exact: true })
    await expect(confirmation).toContainText('GIS开发大赛实训')
    await page.screenshot({ path: path.join(report, `local-scheme-${index + 1}-confirmation.png`), animations: 'disabled' })
    await confirmation.getByRole('button', { name: '取消', exact: true }).click()
    results.push({ slot: index + 1, enabled: true, applied: true, confirmationListsAffectedCourses: true, cancelledWithoutSaving: true })
  }
  assert.deepEqual(await Promise.all(resources.map(api)), before)
  assert.deepEqual(writes, []); assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'local-readonly-browser-result.json'), JSON.stringify({ passed: true, results,
    writeRequests: writes, readOnlyPreviewRequests: previews.length, pageErrors: errors, serverStateUnchanged: true }, null, 2))
} finally { await browser.close() }
