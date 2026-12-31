import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const token = process.env.ICSS_LOCAL_TOKEN, report = process.env.ICSS_LOCAL_REPORT
assert(token && report, 'Local acceptance requires an authenticated session and report directory')
await fs.mkdir(report, { recursive: true })
async function api(resource) {
  const result = await (await fetch(`http://127.0.0.1:8080/api${resource}`, { headers: { Authorization: `Bearer ${token}` } })).json()
  assert.equal(result.code, 0, result.message); return result.data
}
const semesters = await api('/semesters')
const semester = semesters.currentSemesterCode
const beforeCourses = await api(`/courses?semester=${semester}&pageSize=1000`)
const beforeSchedule = await api(`/schedules?semester=${semester}`)
const browser = await chromium.launch({ channel: 'msedge', headless: true, ignoreDefaultArgs: ['--hide-scrollbars'] })
const errors = [], blockedWrites = [], chats = [], resets = []
try {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } })
  await context.addInitScript(({ token, semester }) => {
    localStorage.setItem('icss_access_token', token)
    localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester })
  const page = await context.newPage()
  page.on('pageerror', e => errors.push(e.message))
  await context.route('**/api/**', route => {
    const request = route.request(), resource = new URL(request.url()).pathname
    if (!resource.startsWith('/api/')) return route.continue()
    if (request.method() === 'GET') return route.continue()
    if (resource === '/api/agent/chat') { chats.push(request.postDataJSON()); return route.continue() }
    if (resource === '/api/agent/conversation/reset') { resets.push(request.postDataJSON()); return route.continue() }
    blockedWrites.push(resource); return route.abort('blockedbyclient')
  })
  await page.goto('http://127.0.0.1:5173/import')
  const newSession = page.getByRole('button', { name: '新建会话', exact: true })
  await expect(newSession).toBeEnabled()
  await page.locator('.sidebar-toggle-edge').click()
  const input = page.locator('.assistant-footer textarea')
  const send = page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true })
  async function ask(prompt) {
    await input.fill(prompt); await send.click(); await expect(send).toBeEnabled({ timeout: 20000 })
    await expect(page.locator('.assistant-msg.is-error')).toHaveCount(0)
    await expect(page.locator('.assistant-msg.bot').last()).toContainText('教室由教务后续分配')
  }
  await ask('可以帮我调整教室吗？')
  await ask('教室由谁安排？')
  await ask('我能在这里更换教室吗？')
  await expect(page.locator('.assistant-msg')).toHaveCount(6)
  await input.fill('刷新后保留的输入草稿')
  await page.screenshot({ path: path.join(report, 'local-multi-round.png'), animations: 'disabled' })
  await page.reload()
  await expect(page.locator('.agent-sidebar')).toHaveClass(/is-open/)
  await expect(page.locator('.assistant-msg')).toHaveCount(6)
  await expect(input).toHaveValue('刷新后保留的输入草稿')
  await ask('刷新后继续询问教室安排')
  assert(chats.every(chat => chat.sessionId === chats[0].sessionId))
  for (let i = 0; i < 4; i++) await ask(`第${i + 1}次查询教室调整方式`)
  await page.setViewportSize({ width: 1366, height: 768 })
  const history = page.getByRole('log', { name: '本轮聊天记录' })
  assert(await history.evaluate(el => el.scrollHeight > el.clientHeight))
  assert(await history.evaluate(el => el.offsetWidth - el.clientWidth >= 6), 'The chat scrollbar must stay visible')
  await history.evaluate(el => { el.scrollTop = 0 })
  await expect(page.locator('.assistant-msg').first()).toBeInViewport()
  await expect(send).toBeInViewport()
  await page.screenshot({ path: path.join(report, 'local-scroll-history-768.png'), animations: 'disabled' })
  await newSession.click()
  const dialog = page.getByRole('dialog', { name: '新建会话', exact: true })
  await expect(dialog).toContainText('删除当前会话的全部历史记录')
  await page.screenshot({ path: path.join(report, 'local-new-session-confirm.png'), animations: 'disabled' })
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  assert.equal(resets.length, 0)
  await expect(page.locator('.assistant-msg')).toHaveCount(16)
  await newSession.click(); await dialog.getByRole('button', { name: '确认新建' }).click()
  await expect(page.locator('.assistant-msg')).toHaveCount(0)
  assert.equal(resets.length, 1)
  await page.reload(); await expect(newSession).toBeEnabled()
  await expect(page.locator('.assistant-msg')).toHaveCount(0)
  await ask('新会话的教室调整说明')
  assert.notEqual(chats.at(-1).sessionId, chats[0].sessionId)
  await page.screenshot({ path: path.join(report, 'local-new-session.png'), animations: 'disabled' })
  assert.deepEqual(await api(`/courses?semester=${semester}&pageSize=1000`), beforeCourses)
  assert.deepEqual(await api(`/schedules?semester=${semester}`), beforeSchedule)
  assert.deepEqual(errors, []); assert.deepEqual(blockedWrites, [])
  const result = { passed: true, browser: 'Microsoft Edge', backendPort: 8080, semester,
    courseCount: beforeCourses.total, chatRequests: chats.length, resetRequests: resets.length,
    scenarios: ['multi-round', 'refresh-history-and-draft', 'reuse-session-after-refresh', 'internal-scroll-768', 'cancel-new-session', 'confirm-new-session', 'refresh-after-reset', 'new-session-isolation'],
    originalCoursesAndScheduleUnchanged: true, blockedWrites, pageErrors: errors }
  await fs.writeFile(path.join(report, 'local-browser-result.json'), JSON.stringify(result, null, 2))
  console.log(JSON.stringify(result))
} finally { await browser.close() }
