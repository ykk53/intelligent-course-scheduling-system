import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import http from 'node:http'
import { chromium, expect } from '@playwright/test'

const { PUBLIC_TEST_API: api, PUBLIC_TEST_TOKEN: token, PUBLIC_TEST_SEMESTER: semester, PUBLIC_TEST_OUT: out,
  PRIORITY_MODE: mode } = process.env
assert(api && token && semester && out && ['overlap', 'preserve', 'fixed'].includes(mode))
assert.equal(new URL(api).hostname, '127.0.0.1'); assert.notEqual(new URL(api).port, '8080')
const dist = path.resolve(process.env.PRIORITY_DIST || 'dist-selectable-priority')
const choice = mode === 'fixed' ? '不改动已排专业课' : '优先保留已排专业课'
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost')
    const prefix = ['/api', '/icss-api', '/icsstest-api'].find(value => url.pathname.startsWith(value + '/'))
    if (prefix) {
      const chunks = []; for await (const chunk of req) chunks.push(chunk)
      const headers = { ...req.headers }; delete headers.host; delete headers['content-length']
      const response = await fetch(api + req.url.slice(prefix.length), { method: req.method, headers,
        body: ['GET', 'HEAD'].includes(req.method) ? undefined : Buffer.concat(chunks) })
      res.writeHead(response.status, { 'content-type': response.headers.get('content-type') || 'application/json' })
      res.end(Buffer.from(await response.arrayBuffer())); return
    }
    const requested = path.resolve(dist, '.' + decodeURIComponent(url.pathname))
    assert(requested === dist || requested.startsWith(dist + path.sep))
    const file = await fs.stat(requested).then(s => s.isFile() ? requested : path.join(dist, 'index.html')).catch(() => path.join(dist, 'index.html'))
    res.writeHead(200, { 'content-type': { '.js': 'text/javascript', '.css': 'text/css', '.html': 'text/html' }[path.extname(file)] || 'application/octet-stream' })
    res.end(await fs.readFile(file))
  } catch (error) { res.writeHead(500); res.end(String(error)) }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const origin = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1500, height: 1100 } }), errors = []
page.setDefaultTimeout(15000)
page.on('pageerror', error => errors.push(error.message))
try {
  await page.addInitScript(({ token, semester }) => {
    localStorage.setItem('icss_access_token', token); localStorage.setItem('schedule-semester-selection', semester)
  }, { token, semester })
  await page.goto(origin + '/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  const group = () => page.getByRole('radiogroup', { name: '排课策略', exact: true })
  await expect(group().getByRole('radio', { name: '优先减少重合', exact: true })).toBeChecked()
  if (mode !== 'overlap') await group().getByText(choice, { exact: true }).click()
  await page.reload()
  await page.goto(origin + '/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(group().getByRole('radio', { name: mode !== 'overlap' ? choice : '优先减少重合', exact: true })).toBeChecked()
  await page.locator('.setting-section').filter({ has: page.getByText('2. 约束条件', { exact: true }) }).screenshot({ path: path.join(out, `priority-${mode}.png`) })
  const response = page.waitForResponse(r => new URL(r.url()).pathname.endsWith('/schedules/run') && r.request().method() === 'POST')
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  const run = await response, payload = run.request().postDataJSON(), body = await run.json()
  assert.deepEqual(payload.constraints, mode !== 'overlap' ? [choice] : [])
  assert.equal(body.code, 0, body.message)
  const task = body.data.taskId; let status
  const deadline = Date.now() + 160000
  while (Date.now() < deadline) {
    const result = await fetch(`${api}/schedules/tasks/${task}`, { headers: { authorization: `Bearer ${token}` } }).then(r => r.json())
    assert.equal(result.code, 0, result.message); status = result.data
    if (!['pending', 'running'].includes(status.status)) break
    await new Promise(resolve => setTimeout(resolve, 400))
  }
  assert.equal(status.status, mode === 'preserve' ? 'needs_review' : 'completed')
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(out, `browser-${mode}.json`), JSON.stringify({ passed: true, mode, taskId: task, payload, status, errors }, null, 2))
  console.log(JSON.stringify({ passed: true, mode, taskId: task, status: status.status }))
} catch (error) {
  await page.screenshot({ path: path.join(out, `browser-${mode}-failure.png`), fullPage: true })
  await fs.writeFile(path.join(out, `browser-${mode}-failure.json`), JSON.stringify({ url: page.url(), errors, text: (await page.locator('body').innerText()).slice(0,3000) }, null, 2))
  throw error
} finally { await browser.close(); await new Promise(resolve => server.close(resolve)) }
