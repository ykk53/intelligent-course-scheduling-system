import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const report = process.env.ICSS_ROUND1_REPORT
const token = process.env.ICSS_ROUND1_TOKEN
assert(report && token)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
const errors = [], blocked = [], scenarios = [], failures = []
const traceChecks = []
page.on('pageerror', error => errors.push(error.message))
page.on('requestfailed', request => failures.push({ method: request.method(), path: new URL(request.url()).pathname, error: request.failure()?.errorText }))
await page.addInitScript(accessToken => { localStorage.setItem('icss_access_token', accessToken) }, token)
await page.route('**/api/**', async route => {
  const request = route.request(), pathname = new URL(request.url()).pathname
  if (!['GET', 'OPTIONS'].includes(request.method()) && !['/api/agent/chat', '/api/agent/conversation/reset', '/api/agent/actions/cancel'].includes(pathname)) {
    blocked.push(`${request.method()} ${pathname}`)
    await route.abort(); return
  }
  await route.continue()
})
const ask = async prompt => {
  const input = page.locator('.assistant-footer textarea')
  await expect(page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true })).toBeEnabled({ timeout: 15000 })
  await input.fill(prompt)
  await expect(input).toHaveValue(prompt)
  const response = page.waitForResponse(r => new URL(r.url()).pathname === '/api/agent/chat', { timeout: 65000 })
  await page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true }).click()
  const body = await (await response).json()
  assert.equal(body.code, 0, JSON.stringify(body))
  assert(body.data?.answer?.length)
  assert(!body.data.pendingAction)
  if (process.env.ICSS_ROUND3_DIAGNOSTICS === 'true') {
    assert(body.data.traceId, 'installed third-round runtime must return a trace id')
    const diagnostic = await (await fetch(`http://127.0.0.1:8080/api/agent/traces/${body.data.traceId}`, { headers: { Authorization: `Bearer ${token}` } })).json()
    assert.equal(diagnostic.code, 0)
    assert.equal(diagnostic.data.traceId, body.data.traceId)
    traceChecks.push(diagnostic.data)
  }
  await page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true }).waitFor({ state: 'visible' })
  scenarios.push({ prompt, answer: body.data.answer.slice(0, 300), passed: true })
  return body.data
}
try {
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page.getByRole('button', { name: '新建会话', exact: true })).toBeEnabled({ timeout: 15000 })
  await page.locator('.sidebar-toggle-edge').click()
  await ask('你好')
  assert((await ask('先不要开始排课，告诉我你能做什么')).answer.length)
  assert((await ask('取消刚才的操作')).answer.includes('取消'))
  assert((await ask('帮我换教室')).answer.includes('暂不支持'))
  const answer = await ask('不用换教室，只查一下软工241的课表')
  assert(!answer.answer.includes('暂不支持调整教室'))
  assert(!answer.answer.includes('只查一下软工241'), 'query prefix must not become part of the class name')
  const semester = answer.stateUpdate?.semester_code
  assert(semester, 'trusted runtime must expose selected semester')
  const planResponse = await fetch(`http://127.0.0.1:8080/api/schedules/plan?semester=${encodeURIComponent(semester)}`, { headers: { Authorization: `Bearer ${token}` } })
  const plan = await planResponse.json()
  assert.equal(plan.code, 0)
  const fixture = plan.data.placements.find(item => /^[\p{Script=Han}·]{2,6}$/u.test(item.teacherName ?? '') && item.className && item.courseName)
  assert(fixture, 'an actual published teacher/class is required')
  const teacher = await ask(`麻烦瞧瞧${fixture.teacherName}这位老师一周的授课安排`)
  assert.equal(teacher.routing.source, 'semantic_model')
  assert.equal(teacher.stateUpdate.task.slots.teacher_name, fixture.teacherName)
  assert(teacher.answer.includes(fixture.courseName), 'teacher response must include the published course')
  const followup = await ask('那他礼拜四有安排吗')
  assert.equal(followup.stateUpdate.task.slots.teacher_name, fixture.teacherName)
  assert.equal(followup.stateUpdate.task.slots.day, 4)
  assert.equal(followup.stateUpdate.task.phase, 'completed')
  const actual = plan.data.placements.filter(item => item.teacherName?.includes(fixture.teacherName) && item.dayOfWeek === 4)
  if (actual.length) for (const item of actual) assert(followup.answer.includes(item.courseName), 'weekday answer must use published facts')
  else assert(followup.answer.includes('没有课') || followup.answer.includes('没课'))
  const switched = await ask(`接着完整列出${fixture.className}一周的授课清单`)
  assert.equal(switched.stateUpdate.task.intent, 'class_schedule')
  assert.equal(switched.stateUpdate.task.slots.class_name, fixture.className)
  assert.equal(switched.stateUpdate.task.slots.teacher_name, '')
  assert.equal(switched.stateUpdate.task.slots.day, null)
  assert(switched.answer.includes(fixture.courseName), 'class response must include the published course')
  await page.reload()
  await page.locator('.assistant-sidebar, .agent-sidebar').first().waitFor()
  await expect(page.getByRole('button', { name: '新建会话', exact: true })).toBeEnabled({ timeout: 15000 })
  await expect(page.locator('.assistant-msg')).toHaveCount(16, { timeout: 15000 })
  scenarios.push({ scenario: 'refresh preserves complete current conversation', passed: true })
  await page.screenshot({ path: path.join(report, 'installed-agent.png'), fullPage: true })
  assert.deepEqual(errors, [])
  assert.deepEqual(blocked, [])
  await fs.writeFile(path.join(report, 'local-browser-results.json'), JSON.stringify({ scenarios, pageErrors: errors, blockedBusinessWrites: blocked, traceChecks }, null, 2))
  console.log(`${scenarios.length} installed-runtime scenarios passed; no business writes or page errors`)
} catch (error) {
  await page.screenshot({ path: path.join(report, 'installed-agent-failure.png'), fullPage: true })
  await fs.writeFile(path.join(report, 'local-browser-failure.json'), JSON.stringify({ error: String(error), pageErrors: errors, blockedBusinessWrites: blocked, requestFailures: failures, scenarios }, null, 2))
  throw error
} finally { await browser.close() }
