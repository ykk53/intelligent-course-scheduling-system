import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const base = process.env.ICSS_EVAL_BASE_URL
const token = process.env.ICSS_EVAL_TOKEN
const report = process.env.ICSS_AGENT_REPORT
assert(base && token && report && new URL(base).hostname === '127.0.0.1' && new URL(base).port !== '8080')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
const errors = [], blocked = [], observations = [], network = [], consoleErrors = []
page.on('pageerror', error => errors.push(error.message))
page.on('console', message => { if (message.type() === 'error') consoleErrors.push(message.text()) })
page.on('requestfailed', request => network.push({ path: new URL(request.url()).pathname, failure: request.failure()?.errorText }))
await page.addInitScript(accessToken => {
  localStorage.setItem('icss_access_token', accessToken)
  localStorage.setItem('schedule-semester-selection', '2038-2039-1')
}, token)
await page.route('**/api/**', async route => {
  const request = route.request(), url = new URL(request.url())
  if (!url.pathname.startsWith('/api/')) { await route.continue(); return }
  if (!['GET', 'OPTIONS'].includes(request.method()) && url.pathname !== '/api/agent/chat' && !/^\/api\/agent\/requests\/[0-9a-f-]{36}\/cancel$/.test(url.pathname)) {
    blocked.push(`${request.method()} ${url.pathname}`)
    await route.abort(); return
  }
  try {
    const response = await route.fetch({ url: base + url.pathname + url.search,
      headers: { ...request.headers(), authorization: `Bearer ${token}` }, timeout: request.method() === 'GET' ? 15000 : 110000 })
    network.push({ path: url.pathname, status: response.status() })
    await route.fulfill({ response })
  } catch (error) {
    network.push({ path: url.pathname, failure: error.name })
    await route.abort()
  }
})
const ask = async prompt => {
  const send = page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true })
  await expect(send).toBeEnabled({ timeout: 20000 })
  await page.locator('.assistant-footer textarea').fill(prompt)
  const waiting = page.waitForResponse(response => new URL(response.url()).pathname === '/api/agent/chat', { timeout: 115000 })
  await send.click()
  const result = await (await waiting).json()
  assert.equal(result.code, 0, JSON.stringify(result))
  assert.equal(result.data.routing.engine, 'agent-runtime-v3')
  assert(!result.data.pendingAction)
  await expect(send).toBeEnabled({ timeout: 15000 })
  observations.push({ input: prompt, result: result.data })
  return result.data
}
try {
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page.getByRole('button', { name: '新建会话', exact: true })).toBeEnabled({ timeout: 20000 })
  await page.locator('.sidebar-toggle-edge').click()
  const analysis = await ask('评价一下验收241的已保存课表，说明优点和问题')
  assert.equal(analysis.runtimeStatus, 'answer')
  assert(analysis.evidence.some(item => item.kind === 'analyze_timetable'))
  await expect(page.locator('.assistant-msg').last().locator('summary')).toContainText('数据来源')
  await page.locator('.assistant-msg').last().locator('summary').click()
  await expect(page.locator('.assistant-msg').last().locator('details')).toContainText('已保存课表分析')
  await expect(page.locator('.assistant-msg').last().locator('.engine-hint')).toHaveCount(0)
  await page.reload()
  await expect(page.locator('.assistant-msg')).toHaveCount(2, { timeout: 20000 })
  await expect(page.locator('.assistant-msg').last().locator('summary')).toContainText('数据来源')
  const followup = await ask('那周三有没有安排？')
  assert.equal(followup.runtimeStatus, 'answer')
  assert(followup.evidence.some(item => ['read_timetable', 'analyze_timetable'].includes(item.kind)))
  await expect(page.locator('.assistant-msg')).toHaveCount(4)
  const rules = await ask('已保存课表实际允许跨时段吗，有哪些课程被排除？请查系统设置，不引用学校政策。')
  assert(rules.evidence.some(item => item.kind === 'read_rules_and_exclusions'))
  await page.locator('.assistant-msg').last().locator('summary').click()
  await expect(page.locator('.assistant-msg').last().locator('details')).toContainText('系统规则与排除名单')
  // Real stop control: keep the long model read isolated from every business write.
  const send = page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true })
  await page.locator('.assistant-footer textarea').fill('详细分析验收241的周课表，逐日比较课块数、课时数、空档和周五负载，说明数据范围')
  await send.click()
  const stop = page.getByRole('button', { name: '停止本轮', exact: true })
  await expect(stop).toBeEnabled({ timeout: 15000 })
  const stopping = page.waitForResponse(response => /\/api\/agent\/requests\/[0-9a-f-]{36}\/cancel$/.test(new URL(response.url()).pathname))
  await stop.click()
  const cancelled = await (await stopping).json()
  assert.equal(cancelled.code, 0)
  assert.equal(cancelled.data.status, 'cancelled')
  await expect(page.locator('.assistant-msg').last()).toContainText('本轮已停止。')
  await expect(send).toBeEnabled()
  await page.reload()
  await expect(page.locator('.assistant-msg').last()).toContainText('本轮已停止。')
  assert.deepEqual(errors, [])
  assert.deepEqual(blocked, [])
  await page.screenshot({ path: path.join(report, 'browser-v3.png'), fullPage: true })
  await fs.writeFile(path.join(report, 'browser-v3-results.json'), JSON.stringify({ passed: true,
    scenarios: ['real model analysis', 'scoped source labels', 'hide internal framework labels', 'refresh restores evidence', 'followup rereads business facts', 'server confirmed stop', 'refresh preserves stopped status', 'actual rules source label'],
    observations, pageErrors: errors, blockedBusinessWrites: blocked }, null, 2))
  console.log('8 v3 browser checks passed against isolated services')
} catch (error) {
  await page.screenshot({ path: path.join(report, 'browser-v3-failure.png'), fullPage: true })
  await fs.writeFile(path.join(report, 'browser-v3-failure.json'), JSON.stringify({ error: String(error), observations, pageErrors: errors, consoleErrors, network, blockedBusinessWrites: blocked }, null, 2))
  throw error
} finally { await browser.close() }
