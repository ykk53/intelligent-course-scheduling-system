import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import process from 'node:process'
import { chromium, expect } from '@playwright/test'

const { ICSS_LIVE_API: api, ICSS_LIVE_TOKEN: token, ICSS_LIVE_SEMESTER: semester,
  ICSS_LIVE_REPORT: out, ICSS_LIVE_UI: ui } = process.env
assert(api && token && semester && out && ui && !api.includes(':8080/'))
// The live test must not race a production rebuild and exercise an older bundle.
const source = await fs.stat(new URL('../src/views/ScheduleWorkbench.vue', import.meta.url))
const buildDeadline = Date.now() + 120000
while (true) {
  const bundle = await fs.stat(new URL('../dist/index.html', import.meta.url)).catch(() => null)
  if (bundle && bundle.mtimeMs >= source.mtimeMs) break
  assert(Date.now() < buildDeadline, 'production bundle is older than the tested source')
  await new Promise(resolve => setTimeout(resolve, 500))
}
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
page.setDefaultTimeout(20000)
const errors = [], writes = [], rounds = []
page.on('pageerror', error => errors.push(error.message))
async function call(route) {
  const response = await fetch(api + route, { headers: { Authorization: `Bearer ${token}` } })
  const result = await response.json()
  assert.equal(result.code, 0, result.message)
  return result.data
}
async function enter() {
  await page.goto(`${ui}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
}
async function launch() {
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible({ timeout: 60000 })
  await expect(page.locator('.candidate-overlaps')).toContainText('候选甲')
  await expect(page.getByText(/全学期仍有 2 个重合课节/)).toBeVisible()
}
try {
  await fs.mkdir(out, { recursive: true })
  await page.addInitScript(({ token, semester }) => {
    localStorage.setItem('icss_access_token', token)
    localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester })
  await page.route(url => url.pathname.startsWith('/api/') || url.pathname.startsWith('/icss-api/'), async route => {
    const url = new URL(route.request().url())
    const prefix = url.pathname.startsWith('/icss-api/') ? '/icss-api' : '/api'
    const endpoint = url.pathname.substring(prefix.length)
    if (route.request().method() !== 'GET') writes.push({ endpoint, body: route.request().postDataJSON() })
    const response = await route.fetch({ url: api + endpoint + url.search })
    await route.fulfill({ response })
  })
  for (let round = 1; round <= 3; round++) {
    await enter()
    const initial = await call(`/schedules?semester=${semester}`)
    const start = writes.length
    await launch()
    await page.waitForTimeout(1600)
    await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible()
    const card = await page.locator('.scheduling-card').boundingBox()
    assert(card && card.y >= 0 && card.y + card.height <= 1001, 'candidate controls must fit the visible viewport')
    await expect(page.getByRole('button', { name: '继续求解', exact: true })).toHaveCount(0)
    for (const name of ['不保留此方案', '采用此方案']) {
      const button = await page.getByRole('button', { name, exact: true }).boundingBox()
      assert(button && button.y >= 0 && button.y + button.height <= 1001, `${name} must be visible without scrolling the timetable`)
    }
    const launched = writes.slice(start).filter(w => w.endpoint === '/schedules/run')
    assert.equal(launched.length, 1)
    assert.equal(writes.slice(start).filter(w => w.endpoint === '/schedules/save').length, 1)
    const retained = await call(`/schedules?semester=${semester}`)
    assert.deepEqual(retained.placements.map(p => [p.courseId, p.day, p.startUnit, p.span]),
      initial.placements.map(p => [p.courseId, p.day, p.startUnit, p.span]))
    assert.equal(retained.sourceTaskId, initial.sourceTaskId)
    await page.screenshot({ path: path.join(out, `candidate-round-${round}.png`), fullPage: true, animations: 'disabled' })
    if (round === 1) {
      await page.getByRole('button', { name: '不保留此方案', exact: true }).click()
      await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
    } else if (round === 2) {
      await page.getByRole('button', { name: '采用此方案', exact: true }).click()
      assert.equal(writes.slice(start).filter(w => w.endpoint === '/schedules/save').length, 1)
      const response = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/schedules/save'))
      await page.getByRole('button', { name: '保存修改', exact: true }).click()
      assert.equal((await (await response).json()).code, 0)
      await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
      const adopted = await call(`/schedules?semester=${semester}`)
      assert(adopted.sourceTaskId && adopted.sourceTaskId !== initial.sourceTaskId)
      await enter()
      await expect(page.locator('.middle .overlap-part').first()).toBeVisible()
    } else {
      await expect(page.locator('.scheduling-actions button')).toHaveCount(2)
      assert.equal(writes.slice(start).filter(w => w.endpoint === '/schedules/run').length, 1)
      await page.getByRole('button', { name: '不保留此方案', exact: true }).click()
    }
    rounds.push({ round, action: ['keep', 'adopt-save-refresh', 'connected-actions-only'][round - 1], writes: writes.slice(start) })
    await fs.writeFile(path.join(out, 'browser-live.json'), JSON.stringify({ rounds, errors }, null, 2))
  }
  assert.deepEqual(errors, [])
} catch (error) {
  await page.screenshot({ path: path.join(out, 'browser-failure.png'), fullPage: true, animations: 'disabled' })
  throw error
} finally {
  await fs.writeFile(path.join(out, 'browser-live.json'), JSON.stringify({ rounds, errors }, null, 2))
  await browser.close()
}
