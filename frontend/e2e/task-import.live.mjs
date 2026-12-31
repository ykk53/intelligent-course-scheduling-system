import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const api = process.env.ICSS_TASK_IMPORT_API
const ui = process.env.ICSS_TASK_IMPORT_UI
const token = process.env.ICSS_TASK_IMPORT_TOKEN
const out = process.env.ICSS_TASK_IMPORT_OUT
const source = process.env.ICSS_TASK_IMPORT_SOURCE
assert(api && ui && token && out && source)
assert.equal(new URL(api).hostname, '127.0.0.1')
assert.notEqual(new URL(api).port, '8080')
const expected = JSON.parse(await fs.readFile(path.join(out, 'expected-source.json'), 'utf8')).records
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1050 } })
const errors = []
const rounds = []
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', '2026-2027-2')
}, { token })
await page.route('**/*', async route => {
  const request = route.request(), url = new URL(request.url())
  const prefix = ['/api/', '/icss-api/'].find(prefix => url.pathname.startsWith(prefix))
  if (!prefix) return route.continue()
  await route.continue({ url: api + '/' + url.pathname.slice(prefix.length) + url.search,
    headers: { ...request.headers(), authorization: `Bearer ${token}` } })
})
const toggle = () => page.getByRole('switch', { name: '排除留学生课程', exact: true })
const toggleControl = () => page.locator('.setting-card').filter({ has: page.getByRole('heading', { name: '排除留学生课程', exact: true }) }).locator('.el-switch')
const count = n => page.getByText(`已解析 ${n} 门课程`, { exact: true })
async function courses() {
  const response = await page.request.get(api + '/courses?semester=2026-2027-2&pageSize=1000', { headers: { Authorization: `Bearer ${token}` } })
  const body = await response.json(); assert.equal(body.code, 0)
  assert.equal(body.data.total, body.data.records.length)
  return body.data.records
}
async function compare(enabled) {
  const actual = await courses()
  const records = expected.filter(row => !enabled || !row.excluded)
  assert.equal(actual.length, records.length)
  for (let i = 0; i < records.length; i++) {
    for (const key of ['name', 'courseCode', 'teachingClass', 'teacher', 'duration', 'weeks', 'lessonCount', 'experimental']) {
      assert.deepEqual(actual[i][key], records[i][key], `source row ${records[i].sourceRow}: ${key}`)
    }
    assert.deepEqual([...actual[i].classGroups].sort(), [...records[i].classGroups].sort())
    assert.equal(actual[i].campus, null)
  }
  return actual
}
async function importFile(file) {
  await page.locator('input[type="file"]').setInputFiles(file)
  const response = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/courses/import'), { timeout: 60000 })
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  return (await response).json()
}
async function settings(enabled) {
  await page.goto(ui + '/settings')
  await expect(page.getByRole('heading', { name: '排课规则', exact: true })).toBeVisible()
  await expect(toggleControl()).toBeVisible()
  await expect(toggle()).toBeChecked({ checked: enabled })
}
try {
  await page.goto(ui + '/import')
  await expect(count(306)).toBeVisible({ timeout: 20000 })
  await expect(toggle()).toHaveCount(0)
  await settings(true)
  await page.goto(ui + '/import')
  for (const enabled of [true, false, true]) {
    if (!enabled) {
      await settings(true)
      await toggleControl().click()
      await expect(toggle()).not.toBeChecked()
      await page.reload()
      await settings(false)
      await page.screenshot({ path: path.join(out, 'settings-off.png'), fullPage: true, animations: 'disabled' })
      await page.goto(ui + '/import')
      await expect(toggle()).toHaveCount(0)
    } else if (rounds.length > 0) {
      await settings(false)
      await toggleControl().click()
      await expect(toggle()).toBeChecked()
      await settings(true)
      await page.goto(ui + '/import')
    }
    const result = await importFile(source)
    assert.equal(result.code, 0, result.message)
    assert.equal(result.data.totalRows, 329)
    assert.equal(result.data.successRows, enabled ? 306 : 329)
    assert.equal(result.data.excludedRows, enabled ? 23 : 0)
    await expect(count(enabled ? 306 : 329)).toBeVisible({ timeout: 20000 })
    await compare(enabled)
    await page.reload()
    await expect(count(enabled ? 306 : 329)).toBeVisible()
    await expect(toggle()).toHaveCount(0)
    rounds.push({ exclusionEnabled: enabled, sourceRows: 329, importedRows: result.data.successRows,
      excludedRows: result.data.excludedRows, everyFieldMatched: true, refreshPreserved: true })
    console.log(JSON.stringify(rounds.at(-1)))
  }
  const retained = await courses()
  for (const file of ['all-international.xlsx', 'blank-task-hours.xlsx']) {
    const rejected = await importFile(path.join(out, file))
    assert.equal(rejected.code, 4002, rejected.message)
    assert.deepEqual(await courses(), retained, 'Rejected import must preserve every existing task and ID')
    await expect(count(306)).toBeVisible()
  }
  await settings(true)
  await page.screenshot({ path: path.join(out, 'settings-on.png'), fullPage: true, animations: 'disabled' })
  await page.goto(ui + '/import')
  await expect(count(306)).toBeVisible()
  await page.screenshot({ path: path.join(out, 'import-final.png'), fullPage: true, animations: 'disabled' })
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(out, 'browser-result.json'), JSON.stringify({ passed: true, rounds,
    failedImportsPreservedAllData: 2, errors }, null, 2))
  console.log(JSON.stringify({ passed: true, rounds, errors }))
} catch (error) {
  await page.screenshot({ path: path.join(out, 'browser-failure.png'), fullPage: true, animations: 'disabled' })
  throw error
} finally { await browser.close() }
