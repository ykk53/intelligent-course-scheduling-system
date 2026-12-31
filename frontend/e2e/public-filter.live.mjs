import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import http from 'node:http'
import { chromium, expect } from '@playwright/test'

const api = process.env.PUBLIC_TEST_API
const token = process.env.PUBLIC_TEST_TOKEN
const semester = process.env.PUBLIC_TEST_SEMESTER
const out = process.env.PUBLIC_TEST_OUT
assert.ok(api && token && semester && out)
const dist = path.resolve(process.env.PUBLIC_TEST_DIST || 'dist-public-filter')
const submittedFlags = []
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost')
    const prefix = ['/api', '/icss-api', '/icsstest-api'].find(prefix => url.pathname.startsWith(prefix + '/'))
    if (prefix) {
      const chunks = []
      for await (const chunk of req) chunks.push(chunk)
      const body = Buffer.concat(chunks)
      if (url.pathname.endsWith('/public-courses/import') && req.method === 'POST') {
        submittedFlags.push(body.toString('utf8').match(/name="excludeInternationalStudents"\r\n\r\n(true|false)\r\n/)?.[1])
      }
      const headers = { ...req.headers }
      delete headers.host
      delete headers['content-length']
      const response = await fetch(api + req.url.slice(prefix.length), { method: req.method, headers,
        body: ['GET', 'HEAD'].includes(req.method) ? undefined : body })
      res.writeHead(response.status, { 'content-type': response.headers.get('content-type') || 'application/json' })
      res.end(Buffer.from(await response.arrayBuffer()))
      return
    }
    const requested = path.resolve(dist, '.' + decodeURIComponent(url.pathname))
    assert.ok(requested.startsWith(dist + path.sep))
    const file = await fs.stat(requested).then(s => s.isFile() ? requested : path.join(dist, 'index.html')).catch(() => path.join(dist, 'index.html'))
    res.writeHead(200, { 'content-type': { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.html': 'text/html' }[path.extname(file)] || 'application/octet-stream' })
    res.end(await fs.readFile(file))
  } catch (error) { res.writeHead(500); res.end(String(error)) }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const origin = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1600, height: 1000 } })
const errors = []
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
const result = { passed: false, checks: [] }
const switchControl = page.getByRole('switch', { name: '排除留学生课程', exact: true })
const switchTrack = switchControl.locator('..')
async function importFixture(enabled) {
  await page.locator('.public-import-card input[type=file]').setInputFiles(path.join(out, 'public-fixture.xlsx'))
  const response = page.waitForResponse(r => r.url().endsWith('/public-courses/import') && r.request().method() === 'POST')
  await page.getByRole('button', { name: '解析并校验公共课', exact: true }).click()
  const res = await response
  assert.equal(submittedFlags.at(-1), String(enabled))
  const body = await res.json()
  assert.equal(body.code, 0)
  assert.equal(body.data.courseCount, enabled ? 1 : 2)
  assert.equal(body.data.classCount, enabled ? 2 : 4)
  await expect(page.locator('.public-import-card')).toContainText(`${enabled ? 1 : 2} 个课程卡片`)
}
async function openWorkbench() {
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
}
async function checkClassOptions(expected) {
  await page.locator('.toolbar-left .el-select').click()
  const options = page.locator('.el-select-dropdown:visible .el-select-dropdown__item')
  await expect(options).toHaveCount(expected.length)
  assert.deepEqual((await options.allTextContents()).map(s => s.trim()).sort(), [...expected].sort())
  await page.keyboard.press('Escape')
}
async function selectClass(name) {
  await page.locator('.toolbar-left .el-select').click()
  await page.locator('.el-select-dropdown:visible .el-select-dropdown__item').filter({ hasText: new RegExp(`^${name}$`) }).click()
}
try {
  await page.goto(origin + '/settings')
  await expect(switchControl).toHaveAttribute('aria-checked', 'true', { timeout: 25000 })
  await expect(page.getByText('导入公共课表时忽略留学生班级及其课程。', { exact: false })).toBeVisible()
  await switchTrack.click()
  await expect(switchControl).toHaveAttribute('aria-checked', 'false')
  await page.reload()
  await expect(switchControl).toHaveAttribute('aria-checked', 'false')
  await page.goto(origin + '/import')
  await expect(page.locator('.public-import-card input[type=file]')).toBeAttached({ timeout: 25000 })
  await importFixture(false)
  await openWorkbench()
  await checkClassOptions(['普通班', '普通空白班', '留学生261', '留学生空白班', '任务班'])
  await selectClass('留学生261')
  await expect(page.locator('.placed.public-course-card')).toHaveCount(2)
  await selectClass('留学生空白班')
  await expect(page.locator('.placed.public-course-card')).toHaveCount(0)
  result.checks.push('setting off persists after reload; actual multipart false includes international cards and empty headers')
  await page.goto(origin + '/settings')
  await expect(switchControl).toHaveAttribute('aria-checked', 'false')
  await switchTrack.click()
  await expect(switchControl).toHaveAttribute('aria-checked', 'true')
  await page.screenshot({ path: path.join(out, 'settings-filter-on.png'), fullPage: true })
  await page.goto(origin + '/import')
  await expect(page.locator('.public-import-card')).toContainText('2 个课程卡片', { timeout: 25000 })
  await page.getByRole('button', { name: '删除公共课导入', exact: true }).click()
  await page.getByRole('button', { name: '删除公共课', exact: true }).click()
  await expect(page.locator('.public-import-card input[type=file]')).toBeAttached()
  await importFixture(true)
  await page.screenshot({ path: path.join(out, 'import-filter-on.png'), fullPage: true })
  await openWorkbench()
  await checkClassOptions(['普通班', '普通空白班', '任务班'])
  await selectClass('普通班')
  await expect(page.locator('.placed.public-course-card')).toHaveCount(1)
  await expect(page.locator('.placed.public-course-card')).toContainText('合班公共课')
  await page.screenshot({ path: path.join(out, 'regular-shared-course-retained.png'), fullPage: true })
  await selectClass('普通空白班')
  await expect(page.locator('.placed.public-course-card')).toHaveCount(0)
  result.checks.push('setting on applies on next import; actual multipart true removes international cards and headers while retaining regular shared and empty classes')
  assert.deepEqual(errors, [])
  result.passed = true
} finally {
  await fs.writeFile(path.join(out, 'browser-result.json'), JSON.stringify({ ...result, errors }, null, 2))
  await browser.close()
  await new Promise(resolve => server.close(resolve))
}
console.log(JSON.stringify(result))
