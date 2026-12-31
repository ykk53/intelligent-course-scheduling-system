// Real Edge + isolated Vite + isolated Java/MySQL. No API stubs or production writes.
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import net from 'node:net'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_OPTIMIZATION_API
const token = process.env.ICSS_OPTIMIZATION_TOKEN
const semester = process.env.ICSS_OPTIMIZATION_SEMESTER
const report = process.env.ICSS_OPTIMIZATION_REPORT
const mode = process.env.ICSS_OPTIMIZATION_BROWSER_MODE || 'native'
const conversational = mode !== 'native'
assert(api && token && semester && report)
assert(!/:(8080|5173)$/u.test(api), 'Use the disposable backend only')
await fs.mkdir(report, { recursive: true })
const probe = net.createServer()
await new Promise((resolve, reject) => probe.once('error', reject).listen(0, '127.0.0.1', resolve))
const port = probe.address().port
await new Promise((resolve, reject) => probe.close(error => error ? reject(error) : resolve()))
const vite = await createServer({ configFile: false, plugins: [vue()],
  resolve: { alias: { '@': fileURLToPath(new URL('../src', import.meta.url)) } },
  server: { host: '127.0.0.1', port, strictPort: true, proxy: { '/api': { target: api, changeOrigin: true } } } })
await vite.listen()
const address = vite.httpServer.address()
assert(address && typeof address !== 'string')
const origin = `http://127.0.0.1:${address.port}`
assert.notEqual(address.port, 5173)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const evidence = [], errors = [], requests = []
let page
async function request(endpoint, method = 'GET', body) {
  const r = await fetch(`${api}/api${endpoint}`, { method, headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' }, body: body === undefined ? undefined : JSON.stringify(body) })
  const result = await r.json(); assert.equal(result.code, 0, result.message); return result.data
}
async function chat(prompt) {
  await page.locator('.assistant-footer textarea').fill(prompt)
  await page.locator('.assistant-actions').getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.reply-thinking')).toHaveCount(0, { timeout: 180000 })
  return page.locator('.assistant-msg.bot').last().innerText()
}
async function current() {
  const session = await page.evaluate(() => JSON.parse(sessionStorage.getItem('icss-agent-conversation') || '{}').sessionId || '')
  return session ? request('/schedule/optimizations/current?sessionId=' + encodeURIComponent(session)) : null
}
async function verifyWidening(card, before) {
  const original = await current()
  assert.equal(original.status, 'NO_CANDIDATE')
  await expect(card).toContainText('最多移动 0 项')
  const revised = page.waitForResponse(r => r.url().endsWith('/revise'))
  await card.getByRole('button', { name:'改为最多移动 1 项，重新计算' }).click()
  assert.equal((await (await revised).json()).code, 0)
  await expect(card.getByRole('status')).toHaveText('待确认', { timeout: 40000 })
  const next = await current()
  assert.equal(next.preparationId, original.preparationId)
  assert.equal(next.revision, original.revision + 1)
  const requestWithoutId = ({ requestId, ...rest }) => rest
  assert.deepEqual(requestWithoutId(next.snapshot.request), { ...requestWithoutId(original.snapshot.request), maxMoves:1 })
  assert.deepEqual((await request('/schedules?semester='+semester)).placements, before.placements)
  assert.equal(errors.length, 0)
  await fs.writeFile(path.join(report,'evidence.json'), JSON.stringify({ scenario:'widen-move-limit', original: original.status,
    revised: next.status, samePreparation:true, onlyMoveLimitChanged:true, savedScheduleUnchanged:true, errors },null,2))
}
async function verifySelectedLesson(before) {
  const placed = page.locator('.placed').filter({ hasText: '甲课程' })
  await placed.click({ button: 'right' })
  await page.getByRole('dialog', { name: '教学任务详情' }).getByRole('button', { name: '问助手' }).click()
  await expect(page.locator('.assistant-footer .el-tag')).toContainText('周五')
  const response = page.waitForResponse(r => new URL(r.url()).pathname === '/api/agent/chat', { timeout: 140000 })
  await chat('这门能挪到白天吗？')
  const initial = await (await response).json()
  const options = initial.data?.choice?.options
  assert(options?.length, initial.data?.answer || initial.message)
  const first = options[0].moves[0]
  assert.equal(first.kind, '实验/实践')
  assert(first.start + first.span - 1 <= 8)
  await page.reload()
  const list = page.getByRole('list', { name: '可预览的调课备选' })
  await expect(list).toBeVisible()
  const preview = page.waitForResponse(r => new URL(r.url()).pathname === '/api/agent/chat', { timeout: 140000 })
  await list.getByRole('button', { name: '预览此方案' }).first().click()
  const prepared = await (await preview).json()
  assert(prepared.data?.pendingAction?.actionId, prepared.data?.answer || prepared.message)
  assert.deepEqual((await request('/schedules?semester=' + semester)).placements, before.placements)
  const writes = page.waitForResponse(r => new URL(r.url()).pathname === '/api/agent/actions/confirm')
  await page.getByRole('button', { name: '确认执行' }).click()
  const committed = await (await writes).json()
  assert.equal(committed.code, 0, committed.message)
  const after = await request('/schedules?semester=' + semester)
  const origin = before.placements.find(p => p.day === '周五' && p.startUnit === 10)
  const moved = after.placements.find(p => p.courseId === origin.courseId)
  assert.equal(moved.day, ['周一','周二','周三','周四','周五'][first.targetDay - 1])
  assert.equal(moved.startUnit, first.start)
  const stale = page.waitForResponse(r => new URL(r.url()).pathname === '/api/agent/chat', {timeout: 140000})
  await list.getByRole('button', {name:'预览此方案'}).first().click()
  const rejected = await (await stale).json()
  assert.notEqual(rejected.code, 0)
  assert.match(rejected.message,/这组选择已变化/u)
  assert.deepEqual((await request('/schedules?semester='+semester)).placements, after.placements)
  assert.equal(errors.length, 0)
  await fs.writeFile(path.join(report, 'evidence.json'), JSON.stringify({ scenario:'focused-lesson', staleRejected:true, origin, moved, first, refreshed:true,
    previewPreservedSchedule:true, confirmed:true, errors }, null, 2))
}
async function verifyInsertionSelection(card, before) {
  const broad = await chat('把计算机（师范）241 的待排课程补进课表')
  assert.match(broad, /24项待排教学任务/u)
  assert.match(broad, /本次最多选20项/u)
  assert.equal(await current(), null)
  await expect(card).toHaveCount(0)
  await page.screenshot({ path: path.join(report, 'over-limit.png'), fullPage: true })

  const bounded = await chat('先补三门')
  assert.match(bounded, /本次最多选3项/u)
  assert.equal(await current(), null)
  await expect(card).toHaveCount(0)
  await page.screenshot({ path: path.join(report, 'choose-tasks.png'), fullPage: true })

  const excessiveSelection = await chat('选《编译原理验收》《计算机网络验收》《数据库原理验收》《补入夹具课程10》。')
  assert.match(excessiveSelection, /超过本次补入上限.*最多选3项/u)
  assert.equal(await current(), null)
  await expect(card).toHaveCount(0)

  const picker = page.locator('.assistant-msg.bot').last().getByRole('group')
  for (const name of ['编译原理验收','计算机网络验收','数据库原理验收']) {
    await picker.getByRole('textbox').fill(name)
    await picker.getByRole('checkbox', { name: new RegExp(name, 'u') }).check()
  }
  await picker.getByRole('textbox').fill('')
  await expect(picker.getByRole('checkbox', { name: /补入夹具课程10/u })).toBeDisabled()
  const submitted = page.waitForResponse(r => new URL(r.url()).pathname === '/api/agent/chat' && r.request().method() === 'POST', { timeout: 150000 })
  await picker.getByRole('button', { name: '用这 3 项生成方案' }).click()
  const chatReply = await (await submitted).json()
  assert.equal(chatReply.code, 0, chatReply.message)
  const selection = chatReply.data.answer
  await expect(card.getByRole('status')).toHaveText('待确认', { timeout: 90000 })
  const view = await current()
  assert.equal(view.status, 'READY')
  assert.equal(view.snapshot.request.mode, 'INSERT')
  assert.equal(view.snapshot.request.className, '计算机（师范）241')
  assert.equal(view.snapshot.request.requestedCourseIds.length, 3)
  assert.equal(view.snapshot.candidates[0].inserted, 3)
  assert.deepEqual((await request('/schedules?semester=' + semester)).placements, before.placements)
  await page.screenshot({ path: path.join(report, 'selected-preview.png'), fullPage: true })
  await page.goto(origin + '/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(card.getByRole('status')).toHaveText('待确认')
  assert.equal(errors.length, 0, errors.join('\n'))
  await fs.writeFile(path.join(report, 'evidence.json'), JSON.stringify({
    broad, bounded, excessiveSelection, selection, requestedCourseIds: view.snapshot.request.requestedCourseIds,
    inserted: view.snapshot.candidates[0].inserted, refreshed: true, requests, errors
  }, null, 2))
}
try {
  page = await browser.newPage({ viewport: { width: 1480, height: 1060 } })
  page.setDefaultTimeout(25000)
  page.on('pageerror', e => errors.push(e.message))
  page.on('request', r => { if (new URL(r.url()).pathname.startsWith('/api/')) requests.push({ path: new URL(r.url()).pathname, method: r.method() }) })
  await page.addInitScript(({ token, semester, session }) => {
    if (session) {
      const payload = JSON.parse(atob(token.split('.')[1].replaceAll('-', '+').replaceAll('_', '/')))
      sessionStorage.setItem('icss-agent-conversation', JSON.stringify({ version:1, username: payload.username || 'optimization-acceptance',
        semester, sessionId:session, draft:'', open:false, messages:[] }))
    }
    localStorage.setItem('icss_access_token', token)
    localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester, session: mode === 'widen-limit' ? process.env.ICSS_OPTIMIZATION_FIXTURE_SESSION : undefined })
  await page.goto(`${origin}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 30000 })
  // Open the chat and verify that a conversation without an optimization has no task card.
  await page.locator('.sidebar-toggle-edge').click()
  const before = await request(`/schedules?semester=${semester}`)
  const entry = page.getByRole('button', { name: /^课表优化/u })
  const card = page.getByRole('region', { name: '对话中的课表优化任务' })
  await expect(entry).toHaveCount(0)
  if (mode !== 'widen-limit') await expect(card).toHaveCount(0)
  if (mode === 'widen-limit') await verifyWidening(card, before)
  else if (mode === 'insert-selection') await verifyInsertionSelection(card, before)
  else if (mode === 'selected-lesson') await verifySelectedLesson(before)
  else await verifyOptimization(before, entry, card)
} catch (error) {
  if (page) { await page.screenshot({ path: path.join(report, 'failure.png'), fullPage: true }); await fs.writeFile(path.join(report, 'failure.txt'), await page.locator('body').innerText()) }
  throw error
} finally { await browser.close(); await vite.close() }

async function verifyOptimization(before, entry, card) {
  const session = await page.evaluate(() => JSON.parse(sessionStorage.getItem('icss-agent-conversation') || '{}').sessionId || '')
  const sessionId = session || crypto.randomUUID()
  if (!conversational) {
    await page.evaluate(id => {
      const state = JSON.parse(sessionStorage.getItem('icss-agent-conversation'))
      sessionStorage.setItem('icss-agent-conversation', JSON.stringify({ ...state, sessionId: id }))
    }, sessionId)
    await page.goto(`${origin}/import`)
    await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
    await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  }
  const body = { sessionId, semesterCode: semester, mode: mode === 'insert' ? 'INSERT' : 'BALANCE', className: '甲班',
    requestedCourseIds: [], lockedCourseIds: [], requirementsText: '' }
  const prepare = (extra = {}) => request('/schedule/optimizations/prepare', 'POST', { ...body, ...extra, requestId: crypto.randomUUID() })
  let flashRevision
  if (conversational) {
    const attempts = []
    let prepared = false
    for (let attempt = 1; attempt <= 3; attempt++) {
      const text = await chat(mode === 'insert' ? '甲班的丙课程还在待排池，请调整已有课程给它找个位置，先给我方案，等我确认。' : '甲班已排课程有的天太满、有的天太空，帮我把每天的课时分配得更平均些。先给方案，等我确认。')
      const view = await current()
      attempts.push({ attempt, text, preparationCreated: !!view })
      await fs.writeFile(path.join(report, 'flash-attempts.json'), JSON.stringify(attempts, null, 2))
      if (view) { prepared = true; assert(!text.endsWith('这次尚未形成完整回复，未执行课表修改。'), 'Metadata exists but business response failed'); break }
      await page.screenshot({ path: path.join(report, `flash-attempt-${attempt}-failed.png`), fullPage: true })
      // Retry only after an independent native read proves no preparation was created.
      if (attempt < 3) await page.waitForTimeout(5000)
    }
    assert(prepared, 'Flash did not create an optimization preparation; original failures retained')
    await fs.writeFile(path.join(report, 'flash-answer.txt'), await page.locator('.assistant-body').innerText())
    assert(requests.some(r => r.path === '/api/agent/chat'))
    await expect.poll(async () => (await current())?.status, { timeout: 90000 }).not.toMatch(/^(QUEUED|RUNNING)$/u)
    const initial = await current()
    await fs.writeFile(path.join(report, 'initial-preparation.json'), JSON.stringify(initial, null, 2))
    assert.equal(initial.status, 'READY', initial.snapshot.searchConclusion)
    await expect(card.getByRole('status')).toHaveText('待确认')
    const explanation = await chat('解释一下这个优化方案会改变什么，先不要修改要求，也不要执行。')
    const explained = await current()
    assert.equal(explained.preparationId, initial.preparationId, 'Explanation must retain the active task')
    assert.equal(explained.revision, initial.revision, 'Explanation must retain the current revision')
    assert.equal(explained.status, 'READY')
    const revisionAnswer = await chat('请沿用刚才的任务，改动更少，不要安排晚上。先重新计算方案，不要执行。')
    flashRevision = await current()
    await fs.writeFile(path.join(report, 'flash-continuation.json'), JSON.stringify({ initial, explanation, explained, revisionAnswer, revised: flashRevision }, null, 2))
    assert.equal(flashRevision.preparationId, initial.preparationId, 'Revision must continue the existing task')
    assert.equal(flashRevision.revision, 2)
    assert.match(flashRevision.snapshot.request.requirementsText, /不要安排晚上/u)
    assert.deepEqual((await request(`/schedules?semester=${semester}`)).placements, before.placements, 'Conversation must never apply a candidate')
  }
  if (!conversational) {
    const initial = await prepare()
    await page.evaluate(() => window.dispatchEvent(new Event('optimization-updated')))
    await expect(card).toBeVisible({ timeout: 15000 })
    await expect(card.getByRole('status')).toHaveText('待确认', { timeout: 90000 })
    await request(`/schedule/optimizations/${initial.preparationId}/revise`, 'POST', { expectedRevision: initial.revision,
      request: { ...body, requestId: crypto.randomUUID(), lockedCourseIds: [before.placements[0].courseId] } })
    await page.evaluate(() => window.dispatchEvent(new Event('optimization-updated')))
  }
  await expect.poll(async () => { const view = await current(); return [view?.status, view?.revision] }, { timeout: 90000 }).toEqual(['READY', 2])
  await expect(card.getByRole('status')).toHaveText('待确认')
  await expect(entry).toHaveCount(0)
  await card.getByRole('button', { name: '查看方案', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: /^(课表均衡|课程补入|恢复课表)方案$/u })
  await expect(dialog).toBeVisible()
  await expect(dialog.getByRole('button', { name: '确认应用方案', exact: true })).toBeEnabled({ timeout: 90000 })
  const changes = dialog.getByRole('region', { name: '方案改动' })
  await expect(changes.getByRole('heading', { name: '确认后的改动' })).toBeVisible()
  if (mode === 'insert') {
    await expect(dialog.getByText('可排入 1 / 1 项', { exact: true })).toBeVisible()
    await expect(changes.locator('.optimization-changes').first()).toContainText('待排')
  }
  const pending = await request(`/schedules?semester=${semester}`)
  assert.deepEqual(pending.placements, before.placements, 'Preview must not save')
  await page.screenshot({ path: path.join(report, 'ready.png'), fullPage: true })
  const planDetails = dialog.locator('details').filter({ has: dialog.getByText('方案细节', { exact: true }) })
  await expect(planDetails).not.toHaveAttribute('open', '')
  await planDetails.locator('summary').click()
  await expect(planDetails.getByText(/第 2 版/u)).toBeVisible()
  await planDetails.locator('summary').click()
  await dialog.getByRole('button', { name: '确认应用方案', exact: true }).click()
  await expect(dialog.getByRole('status')).toHaveText('已应用', { timeout: 30000 })
  await expect(dialog.locator('.optimization-receipt')).toBeVisible()
  const after = await request(`/schedules?semester=${semester}`)
  assert.notEqual(after.sourceTaskId, before.sourceTaskId)
  assert.equal(after.placements.length, before.placements.length + (mode === 'insert' ? 1 : 0))
  if (conversational) assert(after.placements.every(p => p.startUnit + p.span - 1 <= 8), 'Confirmed hard no-evening requirement')
  else { const locked = after.placements.find(p => p.courseId === before.placements[0].courseId); assert.equal(locked.day, before.placements[0].day); assert.equal(locked.startUnit, before.placements[0].startUnit) }
  const receipt = await dialog.locator('.optimization-receipt').innerText()
  await page.screenshot({ path: path.join(report, 'applied.png'), fullPage: true })
  await dialog.getByRole('button', { name: '预览恢复优化前已保存课表', exact: true }).click()
  await expect(dialog.getByRole('button', { name: '确认恢复优化前已保存课表', exact: true })).toBeEnabled()
  assert.equal((await request(`/schedules?semester=${semester}`)).sourceTaskId, after.sourceTaskId, 'Undo preview cannot write')
  await dialog.getByRole('button', { name: '确认恢复优化前已保存课表', exact: true }).click()
  await expect(dialog.getByRole('status')).toHaveText('已应用', { timeout: 30000 })
  await expect(dialog.locator('.optimization-receipt')).toBeVisible()
  const restored = await request(`/schedules?semester=${semester}`)
  const positions = ps => ps.map(p => [p.courseId, p.className, p.day, p.startUnit, p.span]).sort()
  assert.deepEqual(positions(restored.placements), positions(before.placements))
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  if (mode === 'native') {
    async function moveVisibleCourse(dayIndex) {
      const transfer = await page.evaluateHandle(() => new DataTransfer())
      await page.locator('.placed').filter({ hasText: '甲课程' }).first().dispatchEvent('dragstart', { dataTransfer: transfer })
      await page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').nth(dayIndex).dispatchEvent('drop', { dataTransfer: transfer })
      await expect(page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').nth(dayIndex)).toContainText('甲课程')
    }
    await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
    await moveVisibleCourse(1)
    const saved = await request(`/schedules?semester=${semester}`)
    const workbench = { semester, rulesVersion: saved.rules.version, sourceTaskId: saved.sourceTaskId,
      placements: saved.placements.map(item => item.courseId === before.placements[0].courseId ? { ...item, day: '周二' } : item) }
    await prepare({ workbench })
    await page.evaluate(() => window.dispatchEvent(new Event('optimization-updated')))
    await expect(card.getByRole('status')).toHaveText('待确认', { timeout: 90000 })
    await card.getByRole('button', { name: '查看方案', exact: true }).click()
    await expect(dialog.getByRole('button', { name: '确认应用并保存', exact: true })).toBeEnabled({ timeout: 90000 })
    await expect(dialog.getByText(/确认时会一并保存工作台中的修改/u)).toBeVisible()
    await dialog.getByRole('button', { name: '关闭', exact: true }).click()
    await moveVisibleCourse(2)
    await card.getByRole('button', { name: '查看方案', exact: true }).click()
    await expect(dialog.getByText('工作台在计算后已改变。请根据当前工作台重新生成方案。', { exact: true })).toBeVisible()
    await expect(dialog.getByRole('button', { name: '确认应用并保存', exact: true })).toBeDisabled()
    await dialog.getByRole('button', { name: '取消本次优化', exact: true }).click()
    await expect(dialog.getByText(/本次优化已取消/u)).toBeVisible()
    assert.deepEqual(positions((await request(`/schedules?semester=${semester}`)).placements), positions(before.placements))
    await dialog.getByRole('button', { name: '关闭', exact: true }).click()
    await expect(page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').nth(2)).toContainText('甲课程')
    evidence.push({ scenario: 'cancel-preserves-unsaved-and-later-edit-disables-old-confirm', passed: true })
  }
  await page.goto(`${origin}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(card).toHaveCount(1)
  await expect(entry).toHaveCount(0)
  assert.equal(errors.length, 0, errors.join('\n'))
  evidence.push({ scenario: 'browser-revise-confirm-undo-refresh', mode, receipt, beforeCount: before.placements.length, restoredCount: restored.placements.length, pageErrors: errors.length, isolatedFrontendPort: address.port })
  await fs.writeFile(path.join(report, 'evidence.json'), JSON.stringify({ evidence, requests, errors }, null, 2))
}
