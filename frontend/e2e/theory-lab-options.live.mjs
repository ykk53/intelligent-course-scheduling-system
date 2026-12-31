import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import process from 'node:process'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_LIVE_API
const token = process.env.ICSS_LIVE_TOKEN
const semester = process.env.ICSS_LIVE_SEMESTER
const out = process.env.ICSS_LIVE_REPORT
assert(api && token && semester && out && !api.includes(':8080/'))
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
page.setDefaultTimeout(15000)
const errors = []
page.on('pageerror', error => errors.push(error.message))
async function read() {
  const response = await fetch(`${api}/schedules/theory-lab-bindings?semester=${semester}`, { headers: { Authorization: `Bearer ${token}` } })
  const body = await response.json(); assert.equal(body.code, 0); return body.data
}
async function open() {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
  await expect(dialog.getByRole('button', { name: '保存绑定', exact: true })).toBeEnabled()
  return dialog
}
try {
  await page.addInitScript(({ token, semester }) => {
    localStorage.setItem('icss_access_token', token); localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester })
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const response = await route.fetch({ url: api + url.pathname.substring(4) + url.search })
    await route.fulfill({ response })
  })
  await page.goto('http://127.0.0.1:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  const initial = await read()
  assert.equal(initial.courses.filter(pair => pair.bound).length, 2)
  assert.equal(initial.courses.find(pair => pair.courseName === '超长课').forcedSeparate, true)
  for (let round = 1; round <= 3; round++) {
    let dialog = await open()
    const pair = (await read()).courses.find(pair => pair.courseName === '配比课')
    // Restore the consecutive side, verify the checkbox is hidden, then move apart.
    if (!pair.bound) {
      await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').filter({ hasText: '配比课' }).click()
      await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
    }
    await dialog.getByRole('button', { name: `设置 配比课 ${pair.theoryCourseId}`, exact: true }).click()
    let option = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
    await expect(option.getByRole('checkbox', { name: '不排在同天', exact: true })).toHaveCount(0)
    await option.getByRole('spinbutton', { name: '理论节数', exact: true }).fill('3')
    await option.getByRole('button', { name: '应用', exact: true }).click()
    await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
    await expect(dialog).not.toBeVisible()
    await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
    await expect(page.locator('.left .course-card').filter({ hasText: '配比课' })).toContainText('节数：4')
    dialog = await open()
    await dialog.locator('.el-transfer-panel').first().locator('.el-transfer-panel__item').filter({ hasText: '配比课' }).click()
    await dialog.getByRole('button', { name: '分开排课', exact: true }).click()
    await dialog.getByRole('button', { name: `设置 配比课 ${pair.theoryCourseId}`, exact: true }).click()
    option = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
    await option.getByRole('spinbutton', { name: '理论节数', exact: true }).fill('2')
    await option.getByText('不排在同天', { exact: true }).click()
    await expect(option.getByRole('checkbox', { name: '不排在同天', exact: true })).toBeChecked()
    await option.getByRole('button', { name: '应用', exact: true }).click()
    await dialog.locator('.el-transfer-panel').last().locator('.el-transfer-panel__item').filter({ hasText: '超长课' }).click()
    await dialog.getByRole('button', { name: '默认连排', exact: true }).click()
    await expect(page.getByText(/课程“超长课”超过当前最大时段 .*无法移到默认连排/)).toBeVisible()
    await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
    await expect(dialog).not.toBeVisible()
    const persisted = (await read()).courses.find(item => item.theoryCourseId === pair.theoryCourseId)
    assert.equal(persisted.theoryUnits, 2); assert.equal(persisted.labUnits, 2); assert.equal(persisted.differentDay, true); assert.equal(persisted.bound, false)
    await page.reload()
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await expect(page.locator('.left .course-card').filter({ hasText: '配比课' })).toHaveCount(2)
    dialog = await open()
    await expect(dialog.locator('.el-transfer-panel').last()).toContainText('不排在同天')
    await page.screenshot({ path: path.join(out, `options-live-round-${round}.png`), fullPage: true, animations: 'disabled' })
    await dialog.getByRole('button', { name: '取消', exact: true }).click()
    await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  }
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(out, 'browser-live.json'), JSON.stringify({ rounds: 3, errors, persistence: true, forcedSeparate: true, totalPreserved: true }, null, 2))
} finally { await browser.close() }
