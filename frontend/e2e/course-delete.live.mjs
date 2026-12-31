// Launched by CourseDeletionLiveTest. Every /api request goes to its isolated database server.
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_DELETE_API
const token = process.env.ICSS_DELETE_TOKEN
const semester = process.env.ICSS_DELETE_SEMESTER
const report = process.env.ICSS_DELETE_REPORT
assert(api && token && semester && report, 'Missing isolated acceptance configuration')
assert(!/:(8080|5173)$/u.test(api), 'Writes must target the isolated HTTP server')
await fs.mkdir(report, { recursive: true })
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const evidence = []
const errors = []
try {
  const page = await browser.newPage({ viewport: { width: 1536, height: 1080 } })
  page.setDefaultTimeout(20000)
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(({ token, semester }) => {
    localStorage.setItem('icss_access_token', token)
    localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester })
  let deletionRequests = 0
  await page.route('**/api/**', async route => {
    const url = new URL(route.request().url())
    if (!url.pathname.startsWith('/api/')) return route.continue()
    if (url.pathname === '/api/courses/delete') deletionRequests++
    const response = await route.fetch({ url: api + url.pathname + url.search })
    await route.fulfill({ response })
  })
  async function request(endpoint, method = 'GET', body) {
    const response = await fetch(api + '/api' + endpoint, { method,
      headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body) })
    const result = await response.json()
    assert.equal(result.code, 0, result.message)
    return result.data
  }
  async function create(name) {
    return request('/courses', 'POST', { semesterCode: semester, name, teacher: name + '教师',
      classGroup: '验收甲班;验收乙班', duration: 32, weeks: '1-16', lessonCount: 2, requestId: crypto.randomUUID() })
  }
  async function enter() {
    await page.goto('http://127.0.0.1:5173/import')
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    try { await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 15000 }) }
    catch (error) {
      await fs.writeFile(path.join(report, 'navigation-failure.json'), JSON.stringify({ url: page.url(), text: await page.locator('body').innerText(), errors }, null, 2))
      await page.screenshot({ path: path.join(report, 'navigation-failure.png'), fullPage: true })
      throw error
    }
  }
  async function drop(id, start, day = 0) {
    const transfer = await page.evaluateHandle(courseId => {
      const dt = new DataTransfer(); dt.setData('payload', JSON.stringify({ courseId, placementId: null })); return dt
    }, id)
    await page.locator('.schedule-table tbody > tr').nth(start - 1).locator('td.drop-cell').nth(day)
      .dispatchEvent('drop', { dataTransfer: transfer })
    await transfer.dispose()
  }
  const detail = page.getByRole('dialog', { name: '教学任务详情', exact: true })
  const confirm = page.getByRole('dialog', { name: '确认删除课程', exact: true })
  for (let round = 0; round < 3; round++) {
    const course = await create(`界面删除第${round + 1}轮`)
    const keep = await create(`界面保留第${round + 1}轮`)
    const position = id => ({ courseId: id, className: '验收甲班', day: '周一', startUnit: id === course.id ? 1 : 3, span: 2 })
    if (round === 1) await request('/schedules/save', 'POST', { semester, placements: [position(course.id), position(keep.id)] })
    else await request('/schedules/save', 'POST', { semester, placements: [] })
    await enter()
    if (round === 0) {
      await drop(course.id, 1)
      await drop(keep.id, 3)
    }
    const placed = round < 2
    const card = page.locator(placed ? '.middle .placed' : '.left .course-card').filter({ hasText: course.name })
    await expect(card).toBeVisible()
    await card.click({ button: 'right' })
    await detail.getByRole('button', { name: '删除课程', exact: true }).click()
    await expect(confirm).toBeVisible()
    await expect(confirm).toContainText('验收甲班;验收乙班')
    await expect(confirm.getByRole('button', { name: '取消', exact: true })).toBeFocused()
    const before = deletionRequests
    await confirm.getByRole('button', { name: '取消', exact: true }).click()
    await expect(confirm).toBeHidden()
    assert.equal(deletionRequests, before)
    assert((await request(`/courses?semester=${semester}&pageSize=1000`)).records.some(c => c.id === course.id))
    await detail.getByRole('button', { name: '删除课程', exact: true }).click()
    await expect(confirm).toBeVisible()
    if (round === 1) {
      await request('/schedules/save', 'POST', { semester, placements: [position(course.id), position(keep.id)] })
      await confirm.getByRole('button', { name: '确认删除', exact: true }).click()
      await expect(confirm).toBeHidden()
      await expect(detail).toBeVisible()
      await expect(page.getByText('课程或课表已变化，请重新打开删除确认', { exact: true })).toBeVisible()
      assert((await request(`/courses?semester=${semester}&pageSize=1000`)).records.some(c => c.id === course.id))
      await detail.getByRole('button', { name: '删除课程', exact: true }).click()
      await expect(confirm).toBeVisible()
    }
    await page.screenshot({ path: path.join(report, `round-${round + 1}-confirmation.png`), fullPage: true, animations: 'disabled' })
    await confirm.getByRole('button', { name: '确认删除', exact: true }).click()
    await expect(detail).toBeHidden()
    await expect(page.getByText('课程已删除，相关排课数据已同步清理', { exact: true })).toBeVisible()
    await expect(page.locator('.course-card, .placed').filter({ hasText: course.name })).toHaveCount(0)
    if (round === 0) {
      await expect(page.locator('.middle .placed').filter({ hasText: keep.name })).toBeVisible()
      await page.keyboard.press('Control+z')
      await page.keyboard.press('Control+z')
      await expect(page.locator('.course-card, .placed').filter({ hasText: course.name })).toHaveCount(0)
    }
    const current = await request(`/schedules?semester=${semester}`)
    assert(!current.placements.some(p => p.courseId === course.id))
    if (round === 1) assert(current.placements.some(p => p.courseId === keep.id))
    await page.reload()
    // The existing shell can return a direct /schedule reload to the import step while stores bootstrap.
    const next = page.getByRole('button', { name: '下一步：智能排课', exact: true })
    await Promise.race([page.locator('.workbench[aria-busy="false"]').waitFor({ state: 'visible' }), next.waitFor({ state: 'visible' })])
    if (await next.isVisible()) await next.click()
    await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 15000 })
    await expect(page.locator('.course-card, .placed').filter({ hasText: course.name })).toHaveCount(0)
    const courses = await request(`/courses?semester=${semester}&pageSize=1000`)
    assert(!courses.records.some(c => c.id === course.id))
    assert(courses.records.some(c => c.id === keep.id))
    await page.screenshot({ path: path.join(report, `round-${round + 1}-after-refresh.png`), fullPage: true, animations: 'disabled' })
    evidence.push({ round: round + 1, scenario: ['unsaved placements/undo/keep other edits', 'saved combined-class/stale confirmation/retry', 'pool deletion/refresh'][round], passed: true })
  }
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'browser-evidence.json'), JSON.stringify({ passed: true, evidence, errors, deletionRequests }, null, 2))
} finally { await browser.close() }
