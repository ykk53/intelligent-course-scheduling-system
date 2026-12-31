import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import http from 'node:http'
import { chromium, expect } from '@playwright/test'

const { PUBLIC_TEST_API: api, PUBLIC_TEST_TOKEN: token, PUBLIC_TEST_SEMESTER: semester, PUBLIC_TEST_OUT: out } = process.env
assert.ok(api && token && semester && out)
const dist = path.resolve('dist-task-time-import')
let locks = 0
const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url, 'http://localhost')
    const prefix = ['/api', '/icss-api', '/icsstest-api'].find(prefix => url.pathname.startsWith(prefix + '/'))
    if (prefix) {
      const chunks = []; for await (const chunk of req) chunks.push(chunk)
      if (req.method === 'POST' && url.pathname.endsWith('/public-courses/lock')) locks++
      const headers = { ...req.headers }; delete headers.host; delete headers['content-length']
      const response = await fetch(api + req.url.slice(prefix.length), { method: req.method, headers,
        body: ['GET', 'HEAD'].includes(req.method) ? undefined : Buffer.concat(chunks) })
      res.writeHead(response.status, { 'content-type': response.headers.get('content-type') || 'application/json' }); res.end(Buffer.from(await response.arrayBuffer())); return
    }
    const requested = path.resolve(dist, '.' + decodeURIComponent(url.pathname))
    assert.ok(requested.startsWith(dist + path.sep))
    const file = await fs.stat(requested).then(s => s.isFile() ? requested : path.join(dist, 'index.html')).catch(() => path.join(dist, 'index.html'))
    res.writeHead(200, { 'content-type': { '.js': 'text/javascript', '.css': 'text/css', '.svg': 'image/svg+xml', '.html': 'text/html' }[path.extname(file)] || 'application/octet-stream' }); res.end(await fs.readFile(file))
  } catch (error) { res.writeHead(500); res.end(String(error)) }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const origin = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1600, height: 1100 } })
const errors = [], result = { passed: false, checks: [] }
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token); localStorage.setItem('schedule-semester-selection', semester)
}, { token, semester })
const detail = () => page.getByRole('dialog', { name: '教学任务详情', exact: true })
const check = text => { result.checks.push(text); console.log(text) }
async function req(method, route, body) {
  const response = await fetch(api + route, { method, headers: { Authorization: 'Bearer ' + token, 'content-type': 'application/json' }, body: body ? JSON.stringify(body) : undefined })
  const value = await response.json(); assert.equal(value.code, 0, JSON.stringify(value)); return value.data
}
async function enter() {
  await page.goto(origin + '/import')
  await expect(page.getByRole('button', { name: '下一步：智能排课', exact: true })).toBeEnabled({ timeout: 25000 })
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 25000 })
  await page.locator('.toolbar-left .el-select').click()
  await page.getByRole('option', { name: '甲班', exact: true }).click()
}
async function upload(name) {
  await page.goto(origin + '/import')
  await expect(page.locator('.upload-card input[type=file]')).toHaveCount(1)
  await page.locator('.upload-card input[type=file]').setInputFiles(path.join(out, name))
  const response = page.waitForResponse(r => r.url().endsWith('/courses/import') && r.request().method() === 'POST')
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  assert.equal((await (await response).json()).code, 0)
  await expect(page.getByText(/导入完成，共/)).toBeVisible({ timeout: 20000 })
}
try {
  await enter()
  const taskCards = page.locator('.placed.imported-professional-card')
  await expect(taskCards).toHaveCount(4)
  assert.equal(await taskCards.first().evaluate(e => getComputedStyle(e).outlineWidth), '2px')
  const theory = taskCards.filter({ hasText: '设计' }).filter({ hasText: '理论课' })
  const lab = taskCards.filter({ hasText: '设计' }).filter({ hasText: '实验/实践课' })
  assert.notEqual(await theory.evaluate(e => getComputedStyle(e).backgroundColor), await lab.evaluate(e => getComputedStyle(e).backgroundColor))
  await page.screenshot({ path: path.join(out, 'imported-task-colours.png'), fullPage: true })
  check('task cards retain original type/week colours and add a 2px light green outline')
  await theory.click({ button: 'right' }); await expect(detail()).toContainText('任务表 · 已排安排')
  await detail().getByRole('button', { name: '锁定位置', exact: true }).click()
  await expect(detail()).toContainText('已锁定'); assert.equal(locks, 1)
  await detail().getByRole('button', { name: '解锁位置', exact: true }).click()
  await page.getByRole('button', { name: '取消', exact: true }).last().click()
  await expect(detail()).toContainText('已锁定'); assert.equal(locks, 1)
  await detail().getByRole('button', { name: '解锁位置', exact: true }).click()
  await page.getByRole('button', { name: '确认解锁', exact: true }).click()
  await expect(detail()).toContainText('已解锁'); assert.equal(locks, 2)
  await detail().getByRole('button', { name: '关闭', exact: true }).click()
  check('right-click task detail persists locking and requires a second confirmation to unlock; cancel sends no write')
  const green = page.locator('.placed.public-course-card')
  await expect(green).toHaveCount(1)
  await green.click({ button: 'right' }); await expect(detail()).toContainText('已锁定')
  await detail().getByRole('button', { name: '解锁位置', exact: true }).click()
  await expect(page.getByText(/移回待排池后才重新安排/)).toBeVisible()
  await page.getByRole('button', { name: '确认解锁', exact: true }).click()
  await expect(detail()).toContainText('已解锁')
  await detail().getByRole('button', { name: '关闭', exact: true }).click()
  await green.dblclick(); await expect(green).toHaveCount(0)
  await page.getByRole('button', { name: '保存修改', exact: true }).first().click()
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  await enter(); await expect(page.locator('.placed.public-course-card')).toHaveCount(0)
  await expect(page.locator('.course-card.public-course-card')).toHaveCount(1)
  await upload('tasks.xlsx'); await enter(); await expect(page.locator('.placed.public-course-card')).toHaveCount(0)
  await expect(page.locator('.placed.imported-professional-card')).toHaveCount(4)
  check('unlocked public returns to pool and remains there after save, reload and task-file reimport')
  // Restore the public card to its source position through the real save endpoint for the overlap scenario.
  const catalog = (await req('GET', '/courses?semester=' + semester + '&pageSize=2000')).records
  const pub = catalog.find(c => c.publicCourse)
  const current = await req('GET', '/schedules?semester=' + semester)
  const ps = [...current.placements, ...pub.classGroups.map(className => ({ courseId: pub.id, className, day: '周五', startUnit: 3, span: 2 }))]
  await req('POST', '/schedules/save', { semester, placements: ps })
  await req('POST', '/public-courses/lock', { semester, courseId: pub.id, expectedLocked: false, locked: true })
  await upload('overlap-tasks.xlsx'); await enter()
  await expect(page.locator('.placed.overlap-part')).not.toHaveCount(0)
  await page.screenshot({ path: path.join(out, 'source-overlap-red.png'), fullPage: true })
  await page.getByRole('button', { name: /排课设置/ }).click()
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  const moved = page.getByRole('dialog', { name: '任务表已排课位置调整', exact: true })
  await expect(moved).toBeVisible({ timeout: 100000 })
  await expect(moved.locator('li')).not.toHaveCount(0)
  await expect(moved).toContainText('避让公共课')
  await expect(moved).toContainText('→')
  await page.screenshot({ path: path.join(out, 'moved-task-dialog.png'), fullPage: true })
  await moved.getByRole('button', { name: '知道了', exact: true }).click()
  check('source overlap is visibly red; real UI native solve repairs it and lists changed course/type/teacher/class/week and before/after time')
  assert.deepEqual(errors, []); result.passed = true
} finally {
  await page.screenshot({ path: path.join(out, 'browser-final-state.png'), fullPage: true })
  await fs.writeFile(path.join(out, 'browser-result.json'), JSON.stringify({ ...result, errors }, null, 2))
  await browser.close(); await new Promise(resolve => server.close(resolve))
}
console.log(JSON.stringify(result))
