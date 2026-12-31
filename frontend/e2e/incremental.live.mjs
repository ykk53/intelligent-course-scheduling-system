// Launched by IncrementalScheduleLiveTest with a disposable semester and a short-lived test token.
import assert from 'node:assert/strict'
import process from 'node:process'
import { chromium } from '@playwright/test'

const api = process.env.ICSS_LIVE_API
const token = process.env.ICSS_LIVE_TOKEN
const semester = process.env.ICSS_LIVE_SEMESTER
const courseId = Number(process.env.ICSS_LIVE_COURSE)
const courseName = process.env.ICSS_LIVE_COURSE_NAME
assert(api && token && semester && courseId && courseName, 'Missing disposable acceptance fixture')
const browser = await chromium.launch({ channel: process.env.PLAYWRIGHT_CHROMIUM_CHANNEL || 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
page.setDefaultTimeout(15000)
const errors = []
page.on('pageerror', error => errors.push(error.message))
async function read(path) {
  const response = await fetch(api + path, { headers: { Authorization: `Bearer ${token}` } })
  const body = await response.json()
  assert.equal(body.code, 0, body.message)
  return body.data
}
async function selectClass(name) {
  await page.locator('.toolbar .el-select').click()
  await page.getByRole('option', { name, exact: true }).click()
}
async function start(heavyClassPriority) {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '排课设置' })
  const checkbox = dialog.getByRole('checkbox', { name: '优先排课多的班级', exact: true })
  if (await checkbox.isChecked() !== heavyClassPriority) {
    await dialog.getByText('优先排课多的班级', { exact: true }).click()
  }
  assert.equal(await checkbox.isChecked(), heavyClassPriority)
  if (heavyClassPriority) await dialog.screenshot({ path: 'test-results/heavy-class-priority-live.png' })
  const response = page.waitForResponse(response => new URL(response.url()).pathname === '/api/schedules/run')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  const runResponse = await response
  assert.deepEqual(runResponse.request().postDataJSON().constraints, heavyClassPriority ? ['优先排课多的班级'] : [])
  const result = await runResponse.json()
  assert.equal(result.code, 0, result.message)
  await page.getByRole('heading', { name: '排课完成', exact: true }).waitFor()
  await page.getByRole('button', { name: '查看课表', exact: true }).click()
  await page.getByRole('heading', { name: '排课完成', exact: true }).waitFor({ state: 'hidden' })
  return read(`/api/schedules/tasks/${result.data.taskId}`)
}
try {
  await page.addInitScript(value => localStorage.setItem('icss_access_token', value), token)
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    const response = await route.fetch({ url: api + url.pathname + url.search })
    await route.fulfill({ response })
  })
  await page.goto('http://localhost:5173/')
  await page.getByRole('heading', { name: '智能排课系统', exact: true }).waitFor()
  await page.evaluate(value => localStorage.setItem('schedule-semester-selection', value), semester)
  await page.getByRole('heading', { name: '智能排课系统', exact: true }).click()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await page.locator('.schedule-table tbody > tr').first().waitFor()
  await page.waitForFunction(() => document.querySelector('.workbench')?.getAttribute('aria-busy') === 'false')
  await page.locator('.left').getByText(courseName, { exact: true }).waitFor()
  const practice = (await read(`/api/courses?semester=${semester}&page=1&pageSize=1000`)).records
    .find(course => course.name === '专业实习')
  assert(practice && practice.weeklyScheduled === false, 'Practice remains in course details with weekly exclusion')
  assert.equal(await page.locator('.workbench').getByText('专业实习', { exact: true }).count(), 0)
  const transfer = await page.evaluateHandle(id => {
    const data = new DataTransfer()
    data.setData('payload', JSON.stringify({ courseId: id, placementId: null, fromClassName: null }))
    return data
  }, courseId)
  await page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').first()
    .dispatchEvent('drop', { dataTransfer: transfer })
  await page.locator('.middle').getByText(courseName, { exact: true }).waitFor()
  await selectClass('B')
  await page.locator('.middle').getByText(courseName, { exact: true }).waitFor()
  const first = await start(true)
  const fixed = first.placements.filter(item => item.courseId === courseId)
  assert.equal(fixed.length, 2)
  assert.deepEqual(fixed.map(item => item.className).sort(), ['A', 'B'])
  assert(fixed.every(item => item.day === '周一' && item.startUnit === 1 && item.span === 2))
  assert.equal(first.rules.version, 731)
  await page.screenshot({ path: 'test-results/incremental-real-backend.png', fullPage: true })
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  const full = await start(false)
  assert.deepEqual(full.rules, await read('/api/system/settings'))
  assert.equal((await read(`/api/schedules?semester=${semester}`)).placements.length, 0)
  assert.equal(full.placements.length, 3)
  assert(full.placements.every(item => item.courseId !== practice.id))
  assert.deepEqual(errors, [])
  console.log('PASS: real browser + HTTP + MySQL + Timefold; heavy class priority on/off, shared cards, pinned solve, clear then full solve')
} catch (error) {
  await page.screenshot({ path: 'test-results/incremental-real-backend-failure.png', fullPage: true })
  console.error('UI:', (await page.locator('body').innerText()).slice(0,3000))
  console.error('Page errors:', errors)
  throw error
} finally {
  await browser.close()
}
