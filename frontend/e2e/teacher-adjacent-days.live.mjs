import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import process from 'node:process'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_LIVE_API
const token = process.env.ICSS_LIVE_TOKEN
const semester = process.env.ICSS_LIVE_SEMESTER
const out = process.env.ICSS_LIVE_REPORT
const ui = process.env.ICSS_LIVE_UI || 'http://127.0.0.1:5173'
assert(api && token && semester && out && !api.includes(':8080/'))
const option = '同教师不同课程尽量相邻天'
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
page.setDefaultTimeout(15000)
const errors = []
const runs = []
const rounds = []
page.on('pageerror', error => errors.push(error.message))
async function call(method, route, body) {
  const response = await fetch(api + route, { method, headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
    body: body === undefined ? undefined : JSON.stringify(body) })
  const result = await response.json()
  assert.equal(result.code, 0, result.message)
  return result.data
}
async function enter() {
  await page.goto(`${ui}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
}
try {
  await page.addInitScript(({ token, semester }) => {
    localStorage.setItem('icss_access_token', token)
    localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester })
  await page.route(url => url.pathname.startsWith('/api/') || url.pathname.startsWith('/icss-api/'), async route => {
    const url = new URL(route.request().url())
    const prefix = url.pathname.startsWith('/icss-api/') ? '/icss-api' : '/api'
    const endpoint = url.pathname.substring(prefix.length)
    if (endpoint === '/schedules/run') runs.push(route.request().postDataJSON())
    const response = await route.fetch({ url: api + endpoint + url.search })
    await route.fulfill({ response })
  })
  const catalog = await call('GET', `/courses?semester=${semester}&pageSize=1000`)
  const first = catalog.records.find(c => (c.name || c.courseName) === '相邻课程甲')
  const second = catalog.records.find(c => (c.name || c.courseName) === '相邻课程乙')
  assert(first && second)
  const pinned = { courseId: first.id, className: first.classGroup, day: '周一', startUnit: 1, span: 2 }
  for (let round = 1; round <= 3; round++) {
    await call('POST', '/schedules/save', { semester, placements: [pinned] })
    await enter()
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    let dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
    const checkbox = dialog.getByRole('checkbox', { name: option, exact: true })
    if (round === 1) await expect(checkbox).not.toBeChecked()
    if (!await checkbox.isChecked()) await dialog.getByText(option, { exact: true }).click()
    await dialog.getByRole('button', { name: '返回', exact: true }).click()
    await page.reload()
    await enter()
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    dialog = page.getByRole('dialog', { name: '排课设置', exact: true })
    await expect(dialog.getByRole('checkbox', { name: option, exact: true })).toBeChecked()
    await page.screenshot({ path: path.join(out, `settings-round-${round}.png`), fullPage: true, animations: 'disabled' })
    const launched = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/schedules/run'))
    await dialog.getByRole('button', { name: '启动智能排课', exact: true }).click()
    const receipt = await (await launched).json()
    assert.equal(receipt.code, 0, receipt.message)
    const taskId = receipt.data.taskId
    await expect(page.getByRole('heading', { name: '排课完成', exact: true })).toBeVisible({ timeout: 140000 })
    await page.getByRole('button', { name: '查看课表', exact: true }).click()
    const task = await call('GET', `/schedules/tasks/${taskId}`)
    assert.equal(task.status, 'completed')
    const actual = task.placements.find(p => p.courseId === pinned.courseId)
    assert(actual)
    for (const key of ['day', 'startUnit', 'span']) assert.equal(actual[key], pinned[key])
    const adjacent = task.placements.find(p => p.courseId === second.id)
    assert(adjacent)
    const weekdays = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']
    assert(Math.abs(weekdays.indexOf(actual.day) - weekdays.indexOf(adjacent.day)) <= 1,
      'the unconstrained daily fixture should place the second course on the same or adjacent day')
    assert.equal(task.placements.length, 4)
    assert(runs.at(-1).constraints.includes(option))
    await page.getByRole('button', { name: '保存修改', exact: true }).click()
    await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
    const saved = await call('GET', `/schedules?semester=${semester}`)
    assert.equal(saved.sourceTaskId, String(taskId))
    assert.equal(saved.placements.length, 4)
    rounds.push({ round, taskId, pinned: actual, adjacent, placements: task.placements })
    await fs.writeFile(path.join(out, 'browser-live.json'), JSON.stringify({ rounds, errors, runs }, null, 2))
  }
  assert.deepEqual(errors, [])
} catch (error) {
  await page.screenshot({ path: path.join(out, 'browser-failure.png'), fullPage: true, animations: 'disabled' })
  throw error
} finally {
  await fs.writeFile(path.join(out, 'browser-live.json'), JSON.stringify({ rounds, errors, runs }, null, 2))
  await browser.close()
}
