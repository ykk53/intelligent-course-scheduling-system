// Launched by TheoryLabLiveAcceptanceTest against its disposable MySQL schema and HTTP server.
import assert from 'node:assert/strict'
import process from 'node:process'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_LIVE_API
const token = process.env.ICSS_LIVE_TOKEN
const semester = process.env.ICSS_LIVE_SEMESTER
const theoryId = Number(process.env.ICSS_THEORY_ID)
const labId = Number(process.env.ICSS_LAB_ID)
const optionalTheory = Number(process.env.ICSS_OPTIONAL_THEORY)
const optionalLab = Number(process.env.ICSS_OPTIONAL_LAB)
const report = process.env.ICSS_LIVE_REPORT || '../.codex/local-acceptance/theory-lab-20261025'
assert(api && token && semester && theoryId && labId && optionalTheory && optionalLab)
const browser = await chromium.launch({ channel: process.env.PLAYWRIGHT_CHROMIUM_CHANNEL || 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
page.setDefaultTimeout(20000)
const errors = []
page.on('pageerror', e => errors.push(e.message))
async function read(path) {
  const response = await fetch(api + path, { headers: { Authorization: `Bearer ${token}` } })
  const body = await response.json(); assert.equal(body.code, 0, body.message); return body.data
}
async function drop(courseId, period, day, placementId = null) {
  const transfer = await page.evaluateHandle(({ courseId, placementId }) => {
    const data = new DataTransfer(); data.setData('payload', JSON.stringify({ courseId, placementId })); return data
  }, { courseId, placementId })
  await page.locator('.schedule-table tbody > tr').nth(period - 1).locator('td.drop-cell').nth(day).dispatchEvent('drop', { dataTransfer: transfer })
}
try {
  await page.addInitScript(value => localStorage.setItem('icss_access_token', value), token)
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const response = await route.fetch({ url: api + url.pathname.substring(4) + url.search })
    await route.fulfill({ response })
  })
  await page.goto('http://127.0.0.1:5173/')
  await page.getByRole('heading', { name: '智能排课系统', exact: true }).waitFor()
  await page.evaluate(value => localStorage.setItem('schedule-semester-selection', value), semester)
  await page.getByRole('heading', { name: '智能排课系统', exact: true }).click()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.left .course-card')).toHaveCount(3)
  await expect(page.locator('.left .experimental-card')).toHaveCount(1)
  await expect(page.locator('.left .course-card').filter({ hasText: '验收GIS' })).toContainText('节数：3')
  await page.screenshot({ path: path.join(report, 'combined-pool.png'), fullPage: true, animations: 'disabled' })
  await drop(theoryId, 2, 1)
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await expect(page.locator('.middle .experimental-card')).toContainText('第 4–4 节')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  let saved = await read(`/schedules?semester=${semester}`)
  assert.equal(saved.placements.length, 4)
  assert(saved.placements.filter(p => p.courseId === theoryId).every(p => p.startUnit === 2 && p.day === '周二'))
  // Reload must recover the persisted source metadata, binding and both independent cards.
  await page.reload()
  // The existing workflow guard returns a refreshed workbench to the import step.
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  const movedLab = saved.placements.find(p => p.courseId === labId && p.className === '验收甲班')
  await drop(labId, 5, 3, movedLab.id)
  await expect(page.locator('.middle .experimental-card')).toContainText('第 5–5 节')
  await expect(page.locator('.middle .placed').filter({ hasText: '理论课' })).toContainText('第 2–3 节')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  saved = await read(`/schedules?semester=${semester}`)
  assert(saved.placements.filter(p => p.courseId === theoryId).every(p => p.startUnit === 2 && p.day === '周二'))
  assert(saved.placements.filter(p => p.courseId === labId).every(p => p.startUnit === 5 && p.day === '周四'))
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.middle .experimental-card')).toContainText('第 5–5 节')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(page.getByText('已设置 1 门课绑定', { exact: true })).toBeVisible()
  await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
  await expect(dialog.locator('.el-transfer-panel').first()).toContainText('验收遥感')
  await dialog.locator('.el-transfer-panel').first().locator('.el-transfer-panel__item').click()
  await dialog.getByRole('button', { name: '绑定课程', exact: true }).click()
  await page.screenshot({ path: path.join(report, 'real-transfer.png'), fullPage: true, animations: 'disabled' })
  await dialog.getByRole('button', { name: '保存绑定', exact: true }).click()
  await expect(page.getByText('已设置 2 门课绑定', { exact: true })).toBeVisible()
  const config = await read(`/schedules/theory-lab-bindings?semester=${semester}`)
  assert(config.courses.find(p => p.theoryCourseId === optionalTheory).bound)
  await page.getByRole('dialog', { name: '排课设置', exact: true }).getByRole('button', { name: '返回', exact: true }).click()
  await drop(optionalTheory, 5, 2)
  await expect(page.locator('.middle .placed')).toHaveCount(4)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  saved = await read(`/schedules?semester=${semester}`)
  assert.equal(saved.placements.length, 8)
  assert(saved.placements.filter(p => p.courseId === optionalLab).every(p => p.startUnit === 7 && p.day === '周三'))
  await page.screenshot({ path: path.join(report, 'manual-separated-cards.png'), fullPage: true, animations: 'disabled' })
  const optionalCard = page.locator('.middle .experimental-card').filter({ hasText: '验收遥感' })
  await optionalCard.dblclick()
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(page.locator('.middle .placed')).toHaveCount(4)
  // Even a fully manual, separated schedule must survive another automatic run unchanged.
  const beforeAuto = saved.placements.map(({ courseId, className, day, startUnit, span }) => ({ courseId, className, day, startUnit, span })).sort((a,b) => a.courseId-b.courseId || a.className.localeCompare(b.className))
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const started = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/schedules/run'))
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  const run = await (await started).json(); assert.equal(run.code, 0, run.message)
  let result
  const deadline = Date.now()+90000
  do {
    result = await read(`/schedules/tasks/${run.data.taskId}`)
    if (result.status === 'completed' || result.status === 'failed') break
    await new Promise(resolve => setTimeout(resolve,300))
  } while (Date.now()<deadline)
  assert.equal(result.status, 'completed', result.errorMessage)
  const afterAuto = result.placements.map(({ courseId, className, day, startUnit, span }) => ({ courseId, className, day, startUnit, span })).sort((a,b) => a.courseId-b.courseId || a.className.localeCompare(b.className))
  assert.deepEqual(afterAuto, beforeAuto)
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.locator('.middle .experimental-card').filter({ hasText: '验收GIS' }).dblclick()
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await expect(page.locator('.left .course-card').filter({ hasText: '验收GIS' })).toHaveCount(1)
  await expect(page.locator('.left .course-card').filter({ hasText: '验收GIS' })).toContainText('节数：3')
  await drop(theoryId, 1, 0)
  await expect(page.locator('.middle .placed')).toHaveCount(4)
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  const rebound = await read(`/schedules?semester=${semester}`)
  assert(rebound.placements.filter(p => p.courseId === theoryId).every(p => p.day === '周一' && p.startUnit === 1))
  assert(rebound.placements.filter(p => p.courseId === labId).every(p => p.day === '周一' && p.startUnit === 3))
  assert.deepEqual(errors, [])
  console.log('PASS: combined pool card and total units, separate yellow lab card, independent manual dragging and persisted refresh, shared classes, binding selection, automatic run preserves all manually separated positions, grouped return restores binding, removal and undo.')
} finally { await browser.close() }
