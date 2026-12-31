import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const api = process.env.ICSS_REQUIREMENTS_API, token = process.env.ICSS_REQUIREMENTS_TOKEN
const semester = process.env.ICSS_REQUIREMENTS_SEMESTER, report = process.env.ICSS_REQUIREMENTS_REPORT
assert(api?.startsWith('http://127.0.0.1:') && token && semester && report)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
page.setDefaultTimeout(15000)
const errors = [], rows = [], starts = []
const requests = []
let dropNextResponse = false
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
await page.route('**/api/**', async route => {
  const url = new URL(route.request().url())
  if (!url.pathname.startsWith('/api/')) return route.continue()
  const response = await route.fetch({ url: `${api}${url.pathname}${url.search}`, timeout: 100000 })
  if (route.request().method() !== 'GET') {
    const result = await response.json()
    requests.push({ method: route.request().method(), path: url.pathname, code: result.code, message: result.message })
  }
  if (url.pathname === '/api/schedules/run' && route.request().method() === 'POST') {
    const result = await response.json()
    if (result.code === 0) {
      starts.push({ request: route.request().postDataJSON(), taskId: result.data.taskId })
      if (dropNextResponse) { dropNextResponse = false; return route.abort('failed') }
    }
  }
  await route.fulfill({ response })
})
const dialog = page.getByRole('dialog', { name: '确认本次排课要求', exact: true })
const next = page.getByRole('button', { name: '下一步：智能排课', exact: true })
async function enter() {
  await page.goto('http://127.0.0.1:5173/import')
  await next.click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
}
async function response(method, suffix, body) {
  const result = await page.request.fetch(`${api}/api${suffix}`, { method, headers: { Authorization: `Bearer ${token}` }, data: body })
  return result.json()
}
async function refreshPreparation() {
  await page.reload()
  await Promise.race([dialog.waitFor({ state: 'visible', timeout: 20000 }), next.waitFor({ state: 'visible', timeout: 20000 })])
  if (await next.isVisible()) await next.click()
  await expect(dialog).toBeVisible()
  await expect(dialog.getByText('正在处理，请稍候…')).toHaveCount(0)
}
try {
  for (let round = 1; round <= 3; round++) {
    for (const [priority, label, day] of [['REGULAR', '一般偏好', '周五'], ['SPECIAL', '本次优先', '周四'], ['MUST', '必须满足', '周四']]) {
      await enter()
      await page.getByRole('button', { name: '排课设置', exact: true }).click()
      await page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午').fill('避开周五下午')
      const prepared = page.waitForResponse(r => new URL(r.url()).pathname === '/api/schedules/requirements/prepare')
      await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
      const result = await (await prepared).json(); assert.equal(result.code, 0, JSON.stringify(result))
      const prep = result.data; assert.equal(prep.status, 'READY'); assert.equal(prep.snapshot.rules[0].priorityOrigin, 'SERVER_DEFAULT')
      await expect(dialog).toContainText('清单版本 1')
      const savedBefore = await response('GET', `/schedules?semester=${semester}`)
      assert.equal(savedBefore.code, 0); assert.equal(savedBefore.data.placements.length, 0)
      let revision = 1
      if (priority !== 'SPECIAL') {
        await dialog.locator('.requirement-fields label').last().locator('.el-select__wrapper').click()
        await page.getByRole('option', { name: label, exact: true }).click()
        await dialog.getByRole('button', { name: '校验并更新清单', exact: true }).click()
        await expect(dialog).toContainText('清单版本 2', { timeout: 20000 })
        const changed = await response('GET', `/schedules/requirements/${prep.preparationId}`); assert.equal(changed.code, 0, JSON.stringify(changed)); revision = changed.data.revision
        assert.equal(changed.data.snapshot.rules[0].priorityClass, priority)
        const stale = await response('POST', '/schedules/run', { semester, preparationId: prep.preparationId, revision: 1, requestId: crypto.randomUUID() })
        assert.equal(stale.code, 4002)
      }
      await refreshPreparation()
      await expect(dialog).toContainText(`清单版本 ${revision}`)
      const recovered = await response('GET', `/schedules/requirements/${prep.preparationId}`)
      assert.equal(recovered.data.snapshot.rules[0].priorityClass, priority)
      if (round === 1) await page.screenshot({ path: path.join(report, `edge-confirmation-${priority}.png`), fullPage: true, animations: 'disabled' })
      dropNextResponse = round === 2 && priority === 'SPECIAL'
      await dialog.getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
      await expect(dialog).toBeHidden({ timeout: 30000 })
      const consumed = await response('GET', `/schedules/requirements/${prep.preparationId}`)
      assert.equal(consumed.data.status, 'CONSUMED'); assert.equal(consumed.data.confirmedRevision, revision)
      const task = consumed.data.taskId
      await expect.poll(async () => {
        const result = await response('GET', `/schedules/tasks/${task}`)
        assert.equal(result.code, 0)
        return result.data.status
      }, { timeout: 140000 }).toBe('completed')
      await expect(page.locator('.scheduling-overlay')).toBeHidden({ timeout: 15000 })
      await expect(page.getByRole('button', { name: '实时诊断与冲突面板', exact: true })).toHaveAttribute('aria-expanded', 'false')
      await expect(page.getByRole('region', { name: '本次要求满足报告' })).toHaveCount(0)
      const solved = await response('GET', `/schedules/tasks/${task}`)
      assert.equal(solved.data.status, 'completed', JSON.stringify(solved))
      assert.equal(solved.data.placements.length, 2)
      assert(solved.data.placements.every(p => p.day === day && p.startUnit === 5 && p.span === 2))
      const nativeReport = await response('GET', `/schedules/requirements/tasks/${task}/report`)
      assert.equal(nativeReport.code, 0); assert.equal(nativeReport.data.entries.length, 1)
      assert.equal(nativeReport.data.entries[0].priorityClass, priority)
      assert.equal(nativeReport.data.entries[0].status, priority === 'REGULAR' ? 'UNSATISFIED' : 'SATISFIED')
      assert.equal(starts.filter(s => s.taskId === task).length, 1)
      rows.push({ round, priority, taskId: task, revision, positions: solved.data.placements, nativeReport: nativeReport.data,
        refreshRestored: true, lostResponseRecovered: round === 2 && priority === 'SPECIAL' })
      console.log(JSON.stringify({ round, priority, taskId: task, passed: true }))
      await page.locator('.diagnosis-collapse').scrollIntoViewIfNeeded()
      await page.getByRole('button', { name: '实时诊断与冲突面板', exact: true }).click()
      await expect(page.locator('.diagnosis-panel').getByRole('region', { name: '本次要求满足报告' })).toContainText(`任务 ${task}`)
      await page.screenshot({ path: path.join(report, `edge-round-${round}-${priority}.png`), fullPage: true, animations: 'disabled' })
    }
  }
  await enter(); await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午').fill('仅第3周的周五下午不排课')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(dialog).toContainText('清单版本 1', { timeout: 100000 })
  await expect(dialog.getByRole('button', { name: '确认全部要求并启动', exact: true })).toBeDisabled()
  await dialog.getByRole('button', { name: '取消，保留工作台', exact: true }).click()
  assert.equal(starts.length, 9); assert.deepEqual(errors, [])
  await fs.writeFile(path.join(report, 'edge-evidence.json'), JSON.stringify({ passed: true, rounds: rows, starts, requests, pageErrors: errors, unsupportedBlocked: true }, null, 2))
} catch (error) {
  await page.screenshot({ path: path.join(report, 'edge-failure.png'), fullPage: true, animations: 'disabled' })
  await fs.writeFile(path.join(report, 'edge-failure.json'), JSON.stringify({ error: String(error), rounds: rows, starts, requests, pageErrors: errors, visibleText: await page.locator('body').innerText() }, null, 2))
  throw error
} finally { await browser.close() }
