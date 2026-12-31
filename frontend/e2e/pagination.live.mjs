import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium, expect } from '@playwright/test'

const api = process.env.ICSS_PAGINATION_API
const token = process.env.ICSS_PAGINATION_TOKEN
const session = process.env.ICSS_PAGINATION_SESSION
const report = process.env.ICSS_PAGINATION_REPORT
assert(api && token && session && report && !/:(8080|5173)$/u.test(api))
const vite = await createServer({ configFile: false, plugins: [vue()], resolve: { alias: { '@': fileURLToPath(new URL('../src', import.meta.url)) } }, server: { host: '127.0.0.1', port: 0, proxy: { '/api': { target: api } } } })
await vite.listen()
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const errors = [], turns = [], requests = []
let page
try {
  page = await browser.newPage({ viewport: { width: 1480, height: 1040 } })
  page.on('pageerror', error => errors.push(error.message))
  page.on('request', request => { if (new URL(request.url()).pathname.startsWith('/api/')) requests.push({ path: new URL(request.url()).pathname, method: request.method() }) })
  await page.addInitScript(({ token, session }) => {
    localStorage.setItem('icss_access_token', token)
    localStorage.setItem('schedule-semester-selection', '2027-2028-1')
    if (!sessionStorage.getItem('icss-agent-conversation')) sessionStorage.setItem('icss-agent-conversation', JSON.stringify({ version: 1, username: 'pagination-acceptance', semester: '2027-2028-1', sessionId: session, draft: '', open: true, messages: [] }))
  }, { token, session })
  const origin = `http://127.0.0.1:${vite.httpServer.address().port}`
  await page.goto(`${origin}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 30000 })
  await page.evaluate(({ session }) => {
    const snapshot = JSON.parse(sessionStorage.getItem('icss-agent-conversation'))
    snapshot.sessionId = session
    snapshot.messages = []
    snapshot.open = true
    sessionStorage.setItem('icss-agent-conversation', JSON.stringify(snapshot))
  }, { session })
  await page.goto(`${origin}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 30000 })
  assert.equal(await page.evaluate(() => JSON.parse(sessionStorage.getItem('icss-agent-conversation')).sessionId), session)
  if (!(await page.locator('.assistant-footer textarea').isVisible())) await page.locator('.sidebar-toggle-edge').click()
  for (const prompt of ['然后呢', '请把计算机（师范）241的整周课程明细读全，再分析每天课时，先不要修改课表。', '那你帮我均衡一下这个班的课表', '现在只读取该班全部课程明细，不要调用统计分析，不要改课表。']) {
    await page.locator('.assistant-footer textarea').fill(prompt)
    await page.locator('.assistant-actions').getByRole('button', { name: '发送', exact: true }).click()
    await expect(page.locator('.reply-thinking')).toHaveCount(0, { timeout: 180000 })
    const answer = await page.locator('.assistant-msg.bot').last().innerText()
    await expect(page.locator('.assistant-msg.bot').last()).not.toHaveClass(/is-error/u)
    const stored = await page.evaluate(() => JSON.parse(sessionStorage.getItem('icss-agent-conversation')))
    assert.equal(stored.sessionId, session, 'Must replay the copied screenshot session')
    assert.notEqual(stored.messages.at(-1).runtimeStatus, 'failed', answer)
    turns.push({ prompt, answer })
    await fs.writeFile(path.join(report, 'turns.json'), JSON.stringify(turns, null, 2))
    await page.screenshot({ path: path.join(report, `turn-${turns.length}.png`), fullPage: true })
    assert(!/只取到|前一部分|未取全|没取全|请允许我继续|尚未形成完整回复|本轮分析达到|超出本轮分析容量|模型响应超时/u.test(answer), answer)
    assert(!/已(?:经)?(?:开始|启动).{0,8}(?:均衡|优化)|已(?:经)?(?:执行|调整完成)/u.test(answer), answer)
    if (turns.length === 2) {
      assert.equal(stored.messages.at(-1).runtimeStatus, 'answer', answer)
      assert.match(answer, /周一/u)
      assert.match(answer, /周五/u)
    }
  }
  assert.equal(errors.length, 0)
  assert(!requests.some(x => x.method !== 'GET' && /actions\/(confirm|preview)|schedules\/(run|save)|optimizations\/.+(prepare|select)/u.test(x.path)))
  await page.goto(`${origin}/import`)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  if (!(await page.locator('.assistant-footer textarea').isVisible())) await page.locator('.sidebar-toggle-edge').click()
  await expect(page.locator('.assistant-msg.bot').last()).toContainText(turns.at(-1).answer.replace(/^助手\s*/u, '').split('\n')[0])
  await fs.writeFile(path.join(report, 'evidence.json'), JSON.stringify({ turns, errors, requests, restoredAfterReload: true }, null, 2))
} catch (error) {
  if (page) await page.screenshot({ path: path.join(report, 'failure.png'), fullPage: true })
  throw error
} finally { await browser.close(); await vite.close() }
