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
const dist = path.resolve('dist-public-course')
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost')
    const apiPrefix = ['/api', '/icss-api', '/icsstest-api'].find(prefix => url.pathname.startsWith(prefix + '/'))
    if (apiPrefix) {
      const body = []
      for await (const chunk of req) body.push(chunk)
      const headers = { ...req.headers }
      delete headers.host
      delete headers['content-length']
      const response = await fetch(api + req.url.slice(apiPrefix.length), { method: req.method, headers,
        body: ['GET', 'HEAD'].includes(req.method) ? undefined : Buffer.concat(body) })
      res.writeHead(response.status, { 'content-type': response.headers.get('content-type') || 'application/json' })
      res.end(Buffer.from(await response.arrayBuffer()))
      return
    }
    const requested = path.resolve(dist, '.' + decodeURIComponent(url.pathname))
    assert.ok(requested.startsWith(dist + path.sep))
    const file = await fs.stat(requested).then(s => s.isFile() ? requested : path.join(dist, 'index.html')).catch(() => path.join(dist, 'index.html'))
    const type = { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.html': 'text/html' }[path.extname(file)] || 'application/octet-stream'
    res.writeHead(200, { 'content-type': type }); res.end(await fs.readFile(file))
  } catch (e) { res.writeHead(500); res.end(String(e)) }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const base = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1600, height: 1000 } })
const errors = []
page.on('pageerror', e => errors.push(e.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
const result = { passed: false, checks: [] }
const check = name => result.checks.push(name)
try {
  await page.goto(base + '/import')
  const panel = page.locator('.public-import-card')
  await expect(panel).toContainText('解析并校验成功', { timeout: 25000 })
  await page.screenshot({ path: path.join(out, 'import-panel.png'), fullPage: true })
  check('optional import panel displays persisted batch and counts')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
  await page.locator('.toolbar-left .el-select').click()
  const options = page.locator('.el-select-dropdown:visible .el-select-dropdown__item')
  await expect(options).toHaveCount(4)
  const labels = await options.allTextContents()
  for (const name of ['地信261', '地信262', '任务独有班', '只有表头班']) assert.equal(labels.filter(x => x.trim() === name).length, 1)
  await options.filter({ hasText: /^只有表头班$/ }).click()
  await expect(page.locator('.placed')).toHaveCount(0)
  await page.locator('.toolbar-left .el-select').click()
  await expect(options).toHaveCount(4)
  await options.filter({ hasText: /^地信261$/ }).click()
  const cards = page.locator('.placed.public-course-card')
  await expect(cards).toHaveCount(2)
  await expect(cards.first()).toHaveAttribute('draggable', 'false')
  await expect(cards.first()).toContainText('固定占位')
  const color = await cards.first().evaluate(el => getComputedStyle(el).backgroundColor)
  assert.equal(color, 'rgb(240, 249, 235)')
  check('class union has no duplicates and public cards are green and fixed')
  await cards.first().dblclick()
  await expect(cards).toHaveCount(2)
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await expect(cards).toHaveCount(2)
  await page.getByRole('button', { name: '保存修改', exact: true }).first().click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  await page.reload()
  // The existing wizard returns to import on a fresh browser state; re-enter through its loaded course list.
  await expect(page.locator('.public-import-card')).toContainText('解析并校验成功', { timeout: 25000 })
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
  await expect(page.locator('.placed.public-course-card')).toHaveCount(2)
  await page.screenshot({ path: path.join(out, 'fixed-workbench.png'), fullPage: true })
  check('double click, clear, save and reload preserve public positions')
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.locator('.export-page .paper')).toContainText('公共英语')
  await page.screenshot({ path: path.join(out, 'export-preview.png'), fullPage: true })
  check('saved public courses appear in existing export preview')
  await page.goto(base + '/import')
  await expect(page.locator('.public-import-card')).toContainText('解析并校验成功')
  await page.getByRole('button', { name: '删除公共课导入', exact: true }).click()
  await page.getByRole('button', { name: '删除公共课', exact: true }).click()
  await expect(page.locator('.public-import-card')).not.toContainText('解析并校验成功')
  await expect(page.getByRole('button', { name: '下一步：智能排课', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
  await expect(page.locator('.placed.public-course-card')).toHaveCount(0)
  await page.locator('.toolbar-left .el-select').click()
  await expect(options).toHaveCount(2)
  assert.deepEqual((await options.allTextContents()).map(x => x.trim()).sort(), ['地信261', '任务独有班'].sort())
  await options.filter({ hasText: /^地信261$/ }).click()
  await page.getByRole('button', { name: '上一步：导入数据', exact: true }).click()
  await expect(page.locator('.public-import-card input[type=file]')).toHaveCount(1)
  await page.locator('.public-import-card input[type=file]').setInputFiles(path.join(out, 'public-fixture.xlsx'))
  await page.getByRole('button', { name: '解析并校验公共课', exact: true }).click()
  await expect(page.locator('.public-import-card')).toContainText('解析并校验成功', { timeout: 15000 })
  check('batch deletion and fresh upload use real server endpoints')
  assert.deepEqual(errors, [])
  result.passed = true
} finally {
  await page.screenshot({ path: path.join(out, 'browser-final-state.png'), fullPage: true })
  result.finalUrl = new URL(page.url()).pathname
  await fs.writeFile(path.join(out, 'browser-result.json'), JSON.stringify({ ...result, errors }, null, 2))
  await browser.close()
  await new Promise(resolve => server.close(resolve))
}
console.log(JSON.stringify(result))
