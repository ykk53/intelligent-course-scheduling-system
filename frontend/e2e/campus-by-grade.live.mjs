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
const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
const errors = [], rounds = []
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
const campus = page.getByRole('switch', { name: '按年级自动填充校区', exact: true })
const exclude = page.getByRole('switch', { name: '排除留学生课程', exact: true })
const count = n => page.getByText(`已解析 ${n} 门课程`, { exact: true })
async function courses() {
  const response = await page.request.get(api + '/courses?semester=2026-2027-2&pageSize=1000', { headers: { Authorization: `Bearer ${token}` } })
  const body = await response.json(); assert.equal(body.code, 0)
  assert.equal(body.data.total, body.data.records.length)
  return body.data.records
}
async function compare(exclusionEnabled, campusEnabled) {
  const actual = await courses()
  const records = expected.filter(row => !exclusionEnabled || !row.excluded)
  assert.equal(actual.length, records.length)
  const campuses = { 下沙: 0, 仓前: 0, empty: 0 }
  for (let i = 0; i < records.length; i++) {
    for (const key of ['name', 'courseCode', 'teachingClass', 'teacher', 'duration', 'weeks', 'lessonCount', 'experimental']) {
      assert.deepEqual(actual[i][key], records[i][key], `source row ${records[i].sourceRow}: ${key}`)
    }
    assert.deepEqual([...actual[i].classGroups].sort(), [...records[i].classGroups].sort())
    assert.equal(actual[i].campus, campusEnabled ? records[i].expectedCampus : null, `source row ${records[i].sourceRow}: campus`)
    campuses[actual[i].campus || 'empty']++
  }
  return campuses
}
async function importFile(file) {
  await page.locator('input[type="file"]').setInputFiles(file)
  const response = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/courses/import'), { timeout: 60000 })
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  return (await response).json()
}
async function setSwitch(toggle, enabled) {
  if (await toggle.isChecked() !== enabled) await page.locator('.el-switch').filter({ has: toggle }).click()
  await expect(toggle).toBeChecked({ checked: enabled })
}
try {
  await page.goto(ui + '/import')
  await expect(count(306)).toBeVisible({ timeout: 20000 })
  for (const [exclusionEnabled, campusEnabled] of [[true, true], [true, false], [false, true], [true, true]]) {
    await page.goto(ui + '/settings')
    await expect(page.getByRole('heading', { name: '排课规则', exact: true })).toBeVisible()
    const frame = page.locator('.setting-card').filter({ has: exclude })
    await expect(frame.getByRole('switch')).toHaveCount(2)
    const before = await courses()
    await setSwitch(exclude, exclusionEnabled)
    await setSwitch(campus, campusEnabled)
    assert.deepEqual(await courses(), before, 'Changing settings must not change existing courses')
    await page.reload()
    await expect(campus).toBeChecked({ checked: campusEnabled })
    await expect(exclude).toBeChecked({ checked: exclusionEnabled })
    await page.screenshot({ path: path.join(out, `settings-round-${rounds.length + 1}.png`), fullPage: true, animations: 'disabled' })
    await page.goto(ui + '/import')
    await expect(campus).toHaveCount(0)
    await expect(exclude).toHaveCount(0)
    const imported = await importFile(source)
    assert.equal(imported.code, 0, imported.message)
    assert.equal(imported.data.successRows, exclusionEnabled ? 306 : 329)
    assert.equal(imported.data.excludedRows, exclusionEnabled ? 23 : 0)
    await expect(count(exclusionEnabled ? 306 : 329)).toBeVisible({ timeout: 20000 })
    const campuses = await compare(exclusionEnabled, campusEnabled)
    await page.reload()
    await expect(count(exclusionEnabled ? 306 : 329)).toBeVisible()
    assert.deepEqual(await compare(exclusionEnabled, campusEnabled), campuses)
    rounds.push({ exclusionEnabled, campusEnabled, importedRows: imported.data.successRows, campuses, everyFieldMatched: true, refreshPreserved: true })
    console.log(JSON.stringify(rounds.at(-1)))
  }
  const retained = await courses()
  for (const file of ['all-international.xlsx', 'blank-task-hours.xlsx']) {
    assert.equal((await importFile(path.join(out, file))).code, 4002)
    assert.deepEqual(await courses(), retained, 'Failed import must preserve courses and IDs')
  }
  await page.screenshot({ path: path.join(out, 'import-final.png'), fullPage: true, animations: 'disabled' })
  assert.deepEqual(errors, [])
  await fs.writeFile(path.join(out, 'browser-result.json'), JSON.stringify({ passed: true, rounds, failedImportsPreservedAllData: 2, errors }, null, 2))
} catch (error) {
  await page.screenshot({ path: path.join(out, 'browser-failure.png'), fullPage: true, animations: 'disabled' })
  throw error
} finally { await browser.close() }
