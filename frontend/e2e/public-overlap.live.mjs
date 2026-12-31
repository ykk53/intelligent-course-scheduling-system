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
const dist = path.resolve(process.env.PUBLIC_TEST_DIST || 'dist-public-overlap')
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost')
    const prefix = ['/api', '/icss-api', '/icsstest-api'].find(prefix => url.pathname.startsWith(prefix + '/'))
    if (prefix) {
      const chunks = []
      for await (const chunk of req) chunks.push(chunk)
      const headers = { ...req.headers }
      delete headers.host
      delete headers['content-length']
      const response = await fetch(api + req.url.slice(prefix.length), { method: req.method, headers,
        body: ['GET', 'HEAD'].includes(req.method) ? undefined : Buffer.concat(chunks) })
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
const base = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1600, height: 1000 } })
const errors = []
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
const result = { passed: false, checks: [] }
async function selectClass(name) {
  await page.locator('.toolbar-left .el-select').click()
  const option = page.locator('.el-select-dropdown:visible .el-select-dropdown__item').filter({ hasText: new RegExp(`^${name}$`) })
  await expect(option).toHaveCount(1)
  await option.click()
}
try {
  await page.goto(base + '/import')
  await expect(page.locator('.public-import-card')).toContainText('解析并校验成功', { timeout: 25000 })
  await expect(page.locator('.public-import-card')).toContainText('211 个课程卡片')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
  await page.addStyleTag({ content: '*,*::before,*::after{transition:none!important;animation:none!important}' })
  for (const cls of ['计算机256', '计算机257', '软工251', '软工252']) {
    await selectClass(cls)
    const red = page.locator('.placed.public-course-card.overlap-part')
    await expect(red.first()).toBeVisible()
    assert.equal(await red.first().evaluate(el => getComputedStyle(el).backgroundColor), 'rgb(254, 242, 242)')
    assert.equal(await red.first().evaluate(el => getComputedStyle(el).borderTopColor), 'rgb(248, 113, 113)')
    await expect(red.first()).toHaveAttribute('draggable', 'false')
    await expect(red.first()).toContainText('固定占位')
    await expect(red.first()).toContainText('重合')
    const count = await red.count()
    await red.first().dblclick()
    await expect(red).toHaveCount(count)
    if (cls === '计算机256') await page.screenshot({ path: path.join(out, 'computer256-red.png'), fullPage: true })
    if (cls === '软工251') await page.screenshot({ path: path.join(out, 'software251-red.png'), fullPage: true })
  }
  result.checks.push('all four source classes show existing red conflict style; overlapping public cards stay fixed')
  await selectClass('地信261')
  const green = page.locator('.placed.public-course-card:not(.overlap-part)')
  await expect(green.first()).toBeVisible()
  assert.equal(await green.first().evaluate(el => getComputedStyle(el).backgroundColor), 'rgb(240, 249, 235)')
  result.checks.push('nonoverlapping public cards remain light green')
  await selectClass('计算机256')
  await page.getByRole('button', { name: '清空所排课程', exact: true }).click()
  await expect(page.locator('.placed.public-course-card.overlap-part').first()).toBeVisible()
  await page.getByRole('button', { name: '保存修改', exact: true }).first().click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  await page.reload()
  await expect(page.locator('.public-import-card')).toContainText('解析并校验成功', { timeout: 25000 })
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
  await selectClass('计算机256')
  await expect(page.locator('.placed.public-course-card.overlap-part').first()).toBeVisible()
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await page.locator('.export-page .el-select').click()
  await page.locator('.el-select-dropdown:visible .el-select-dropdown__item').filter({ hasText: /^计算机256$/ }).click()
  await expect(page.locator('.export-page .paper')).toContainText('UI 与交互设计')
  await expect(page.locator('.export-page .paper')).toContainText('毛泽东思想')
  await expect(page.locator('.export-page .pdf-grid td.conflict').first()).toBeVisible()
  await page.screenshot({ path: path.join(out, 'red-export.png'), fullPage: true })
  result.checks.push('clear/save/reload and export retain source overlaps and red conflict display')
  assert.deepEqual(errors, [])
  result.passed = true
} finally {
  await fs.writeFile(path.join(out, 'browser-result.json'), JSON.stringify({ ...result, errors }, null, 2))
  await browser.close()
  await new Promise(resolve => server.close(resolve))
}
console.log(JSON.stringify(result))
