// Launched by CoursePoolLiveTest. Requests are forwarded to its real isolated HTTP server.
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_POOL_API
const token = process.env.ICSS_POOL_TOKEN
const report = process.env.ICSS_POOL_REPORT
assert(api && token && report, 'Missing live acceptance configuration')
await fs.mkdir(report, { recursive: true })
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const errors = []
const failedResponses = []
const scenarios = []
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
  page.setDefaultTimeout(20000)
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(value => {
    localStorage.setItem('icss_access_token', value)
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  }, token)
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) { await route.continue(); return }
    const response = await route.fetch({ url: api + url.pathname + url.search })
    const result = await response.json()
    if (result.code !== 0) failedResponses.push({ path: url.pathname, code: result.code, message: result.message })
    await route.fulfill({ response })
  })
  async function read(endpoint) {
    const response = await fetch(api + '/api' + endpoint, { headers: { Authorization: `Bearer ${token}` } })
    const body = await response.json(); assert.equal(body.code, 0, body.message); return body.data
  }
  async function enter() {
    await page.goto('http://127.0.0.1:5173/import')
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
    await page.locator('.toolbar .el-select').click()
    await page.getByRole('option', { name: '甲班', exact: true }).click()
  }
  async function save() {
    await page.getByRole('button', { name: '保存修改', exact: true }).click()
    await expect(page.getByText('排课修改已保存', { exact: true }).last()).toBeVisible()
  }
  async function add(name, code, combined = false) {
    await page.locator('.left').getByRole('button', { name: '新增课程', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '新增课程', exact: true })
    await dialog.getByRole('textbox', { name: '课程名称', exact: true }).fill(name)
    await dialog.getByRole('textbox', { name: '课程代码', exact: true }).fill(code)
    if (combined) {
      await dialog.locator('.el-select__wrapper').click()
      await page.getByRole('option', { name: '乙班', exact: true }).click()
      await page.keyboard.press('Escape')
    }
    await page.screenshot({ path: path.join(report, 'live-create-dialog.png'), fullPage: true, animations: 'disabled' })
    await dialog.getByRole('button', { name: '新增课程', exact: true }).click()
    await expect(dialog).not.toBeVisible()
    await expect(page.locator('.left .course-card').filter({ hasText: name })).toBeVisible()
    const result = await read('/courses?semester=2025-2026-2&pageSize=1000')
    const found = result.records.filter(course => course.name === name)
    assert.equal(found.length, 1)
    return found[0]
  }
  await enter()
  await expect(page.getByText('当前班级暂无待排课程', { exact: true })).toBeVisible()
  const original = await read('/schedules?semester=2025-2026-2')
  const course = await add('界面新增占位', 'UI001', true)
  assert.deepEqual(course.classGroups.sort(), ['乙班', '甲班'].sort())
  const search = page.getByRole('textbox', { name: '搜索待排课程' })
  await search.fill(' ui001 ')
  await expect(page.locator('.left .course-card')).toHaveCount(1)
  await expect(page.locator('.pool-count')).toContainText('匹配 1 / 待排 1')
  await search.fill('无匹配课程')
  await expect(page.getByText('未找到匹配课程', { exact: true })).toBeVisible()
  await search.fill('')
  scenarios.push('real create and keyword search, no-match recovery and combined-class metadata')
  const counts = original.rules.periodCounts
  const dayNames = ['周一', '周二', '周三', '周四', '周五']
  let target
  for (let day = 0; day < dayNames.length && !target; day++) {
    const starts = [1, counts.morning + 1, counts.morning + counts.afternoon + 1]
    for (const start of starts) {
      if (original.placements.every(p => p.day !== dayNames[day] || p.startUnit > start + 1 || p.startUnit + p.span - 1 < start)) {
        target = { day, start }; break
      }
    }
  }
  assert(target, 'A free two-period slot is required')
  const transfer = await page.evaluateHandle(courseId => {
    const data = new DataTransfer(); data.setData('payload', JSON.stringify({ courseId, placementId: null })); return data
  }, course.id)
  await page.locator('.schedule-table tbody > tr').nth(target.start - 1).locator('td.drop-cell').nth(target.day).dispatchEvent('drop', { dataTransfer: transfer })
  await transfer.dispose()
  await expect(page.locator('.middle .placed-name').filter({ hasText: course.name })).toBeVisible()
  await save()
  const saved = await read('/schedules?semester=2025-2026-2')
  assert.equal(saved.placements.length, original.placements.length + 2)
  const positions = saved.placements.filter(p => p.courseId === course.id)
  assert.equal(positions.length, 2)
  assert(positions.every(p => p.day === dayNames[target.day] && p.startUnit === target.start && p.span === 2))
  await page.screenshot({ path: path.join(report, 'live-saved-timetable.png'), fullPage: true, animations: 'disabled' })
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.middle .placed-name').filter({ hasText: course.name })).toBeVisible()
  scenarios.push('real combined-class drag, save and browser refresh restore all fixed positions')
  const pending = await add('界面自动待排', 'UI002')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible({ timeout: 140000 })
  await page.getByRole('button', { name: '查看课表', exact: true }).click()
  await save()
  const solved = await read('/schedules?semester=2025-2026-2')
  assert.equal(solved.placements.length, saved.placements.length + 1)
  assert(solved.placements.some(p => p.courseId === pending.id))
  for (const prior of saved.placements) assert(solved.placements.some(p => p.courseId === prior.courseId
    && p.className === prior.className && p.day === prior.day && p.startUnit === prior.startUnit && p.span === prior.span))
  scenarios.push('real automatic solve assigns the new pending course and preserves all previous positions')
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.getByText(course.name, { exact: true }).first()).toBeVisible()
  await expect(page.getByText(pending.name, { exact: true }).first()).toBeVisible()
  await page.screenshot({ path: path.join(report, 'live-export-preview.png'), fullPage: true, animations: 'disabled' })
  scenarios.push('generated timetable preview includes both newly created courses')
  assert.deepEqual(errors, []); assert.deepEqual(failedResponses, [])
  await fs.writeFile(path.join(report, 'live-browser-results.json'), JSON.stringify({ passed: true, scenarios, pageErrors: errors,
    failedResponses, originalPlacementCount: original.placements.length, finalPlacementCount: solved.placements.length }, null, 2))
  console.log(JSON.stringify({ passed: true, scenarios: scenarios.length, pageErrors: errors.length, failedResponses: failedResponses.length }))
} finally { await browser.close() }
