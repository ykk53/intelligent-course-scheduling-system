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
const errors = [], blocked = [], observations = [], writes = [], states = []
const allowedActions = new Set()
let droppedConfirmations = 0
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(accessToken => {
  localStorage.setItem('icss_access_token', accessToken)
  localStorage.setItem('schedule-semester-selection', '2038-2039-1')
}, token)
await page.route('**/api/**', async route => {
  const request = route.request(), url = new URL(request.url())
  if (!url.pathname.startsWith('/api/')) { await route.continue(); return }
  const actionRoute = ['/api/agent/actions/confirm', '/api/agent/actions/cancel'].includes(url.pathname)
  if (!['GET', 'OPTIONS'].includes(request.method()) && url.pathname !== '/api/agent/chat' && !actionRoute) {
    blocked.push(`${request.method()} ${url.pathname}`); await route.abort(); return
  }
  if (actionRoute && !allowedActions.has(request.postDataJSON()?.actionId)) {
    blocked.push(`unobserved action ${url.pathname}`); await route.abort(); return
  }
  try {
    const response = await route.fetch({ url: base + url.pathname + url.search,
      headers: { ...request.headers(), authorization: `Bearer ${token}` }, timeout: request.method() === 'GET' ? 15000 : 110000 })
    if (actionRoute) writes.push({ path: url.pathname, response: await response.json() })
    if (/^\/api\/agent\/actions\/[^/]+$/.test(url.pathname) && request.method() === 'GET') states.push(await response.json())
    // The isolated server commits; only its acknowledgement is lost to the browser.
    if (url.pathname === '/api/agent/actions/confirm' && droppedConfirmations === 0) {
      assert.equal(writes.at(-1).response.code, 0)
      droppedConfirmations += 1
      await route.abort('connectionfailed'); return
    }
    await route.fulfill({ response })
  } catch (error) { errors.push(`proxy:${error.name}`); await route.abort() }
})
const ask = async prompt => {
  const send = page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true })
  await expect(send).toBeEnabled({ timeout: 20000 })
  await page.locator('.assistant-footer textarea').fill(prompt)
  const waiting = page.waitForResponse(response => new URL(response.url()).pathname === '/api/agent/chat', { timeout: 115000 })
  await send.click()
  const result = await (await waiting).json()
  assert.equal(result.code, 0, JSON.stringify(result))
  if (result.data.pendingAction?.actionId) allowedActions.add(result.data.pendingAction.actionId)
  await expect(send).toBeEnabled({ timeout: 20000 })
  observations.push({ input: prompt, result: result.data })
  return result.data
}
try {
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page.getByRole('button', { name: '新建会话', exact: true })).toBeEnabled({ timeout: 20000 })
  await page.locator('.sidebar-toggle-edge').click()
  const prompt = '把方案3里验收241的算法课从周一第1–2节调到周二第1–2节，生成待确认预览，不要执行。'
  const first = await ask(prompt)
  assert.equal(first.runtimeStatus, 'proposal')
  assert(first.pendingAction?.actionId)
  await expect(page.locator('.confirm-actions')).toHaveCount(1)
  await page.reload()
  await expect(page.locator('.confirm-actions').getByRole('button', { name: '确认执行', exact: true })).toBeEnabled({ timeout: 20000 })
  assert(states.some(state => state.code === 0 && state.data.actionId === first.pendingAction.actionId && state.data.status === 'pending'))
  const explanation = await ask('解释刚才的预览，保持原待确认调整，不替换、不执行。')
  assert.equal(explanation.pendingAction?.actionId, first.pendingAction.actionId)
  await expect(page.locator('.confirm-actions')).toHaveCount(1)
  const cancelling = page.waitForResponse(response => new URL(response.url()).pathname === '/api/agent/actions/cancel')
  await page.locator('.confirm-actions').getByRole('button', { name: '取消', exact: true }).click()
  assert.equal((await (await cancelling).json()).code, 0)
  await expect(page.locator('.confirm-actions')).toHaveCount(0)
  const second = await ask(prompt)
  assert(second.pendingAction?.actionId && second.pendingAction.actionId !== first.pendingAction.actionId)
  await page.locator('.confirm-actions').getByRole('button', { name: '确认执行', exact: true }).click()
  await expect(page.locator('.assistant-confirm .action-state').last()).toHaveText('已执行', { timeout: 30000 })
  assert.equal(droppedConfirmations, 1)
  assert.equal(writes.filter(write => write.path.endsWith('/confirm')).length, 1)
  assert(states.some(state => state.code === 0 && state.data.actionId === second.pendingAction.actionId && state.data.status === 'applied'))
  await page.reload()
  await expect(page.locator('.assistant-confirm .action-state').last()).toHaveText('已执行', { timeout: 20000 })
  await expect(page.locator('.confirm-actions')).toHaveCount(0)
  assert.deepEqual(errors, []); assert.deepEqual(blocked, [])
  await page.screenshot({ path: path.join(report, 'browser-v3-actions.png'), fullPage: true })
  await fs.writeFile(path.join(report, 'browser-v3-actions-results.json'), JSON.stringify({ passed: true,
    scenarios: ['actual Flash proposal', 'refresh verifies server pending state', 'explanation preserves original card',
      'cancel without timetable write', 'new preview gets a new server ID', 'lost confirmation acknowledgement recovers via GET',
      'confirmation submitted once', 'refresh preserves confirmed state'], observations, writes, states, blocked, pageErrors: errors }, null, 2))
  console.log('8 real v3 action browser checks passed against isolated services')
} catch (error) {
  await page.screenshot({ path: path.join(report, 'browser-v3-actions-failure.png'), fullPage: true })
  await fs.writeFile(path.join(report, 'browser-v3-actions-failure.json'), JSON.stringify({ error: String(error), observations, writes, states, blocked, pageErrors: errors }, null, 2))
  throw error
} finally { await browser.close() }
