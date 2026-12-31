import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const api = process.env.ICSS_PREFERENCE_API
const token = process.env.ICSS_PREFERENCE_TOKEN
const semester = process.env.ICSS_PREFERENCE_SEMESTER
const teacher = process.env.ICSS_PREFERENCE_TEACHER
const report = process.env.ICSS_PREFERENCE_REPORT
assert(api?.startsWith('http://127.0.0.1:') && token && semester && teacher && report)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
const errors = [], rounds = []
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
await page.route('**/api/**', async route => {
  const url = new URL(route.request().url())
  if (!url.pathname.startsWith('/api/')) return route.continue()
  const response = await route.fetch({ url: `${api}${url.pathname}${url.search}`, timeout: 30000 })
  await route.fulfill({ response })
})
const dialog = page.getByRole('dialog', { name: '教师偏好设置', exact: true })
const cell = (day, period, state) => dialog.getByRole('button', { name: `${day}第${period}节：${state}`, exact: true })
async function enter() {
  await page.goto('http://127.0.0.1:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '设置教师偏好', exact: true }).click()
  await expect(dialog).toBeVisible()
  await expect(dialog.locator('.pref-cell').first()).toBeVisible()
  await dialog.locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: teacher, exact: true }).click()
  await expect(dialog.locator('.pref-cell').first()).toBeVisible()
}
try {
  for (let round = 1; round <= 3; round++) {
    await enter()
    // Each round uses a different day; previous rounds are also asserted after refresh.
    const day = ['周一', '周二', '周三'][round - 1]
    await cell(day, 1, '无偏好').click()
    await cell(day, 2, '无偏好').click()
    await cell(day, 2, '尽量安排').click()
    await dialog.getByRole('button', { name: '保存偏好', exact: true }).click()
    await expect(page.getByText(`已保存 ${teacher} 的教师偏好`, { exact: true })).toBeVisible()
    await expect(dialog.getByText('有未保存的修改', { exact: true })).toHaveCount(0)
    await page.screenshot({ path: path.join(report, `round-${round}-saved.png`), fullPage: true, animations: 'disabled' })
    await dialog.getByRole('button', { name: '关闭', exact: true }).click()
    await page.reload()
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await page.getByRole('button', { name: '设置教师偏好', exact: true }).click()
    await expect(cell(day, 1, '尽量安排')).toBeVisible()
    await expect(cell(day, 2, '避开')).toBeVisible()
    const response = await page.request.get(`${api}/api/teachers?semester=${semester}`, { headers: { Authorization: `Bearer ${token}` } })
    const list = (await response.json()).data
    const target = list.find(t => t.name === teacher)
    const saved = await page.request.get(`${api}/api/teachers/preference?semester=${semester}&teacherId=${target.id}`, { headers: { Authorization: `Bearer ${token}` } })
    const data = (await saved.json()).data
    assert.equal(data.slots.length, round * 2)
    assert(data.slots.some(s => s.dayOfWeek === round && s.period === 1 && s.preference === 1))
    assert(data.slots.some(s => s.dayOfWeek === round && s.period === 2 && s.preference === -1))
    rounds.push({ round, semester, teacherId: target.id, persistedSlotCount: data.slots.length, refreshRestored: true })
  }
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'browser-evidence.json'), JSON.stringify({ passed: true, rounds, pageErrors: errors }, null, 2))
} finally { await browser.close() }
