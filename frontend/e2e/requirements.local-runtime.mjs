import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { chromium, expect } from '@playwright/test'

const out = path.resolve('test-results/requirements-local-runtime')
const api = process.env.ICSS_E2E_API_URL ?? 'http://127.0.0.1:8080/api'
const frontend = process.env.ICSS_E2E_WEB_URL ?? 'http://127.0.0.1:5173'
const username = process.env.ICSS_E2E_USERNAME
const password = process.env.ICSS_E2E_PASSWORD
const semester = process.env.ICSS_E2E_SEMESTER ?? '2029-2030-1'
assert.ok(username && password, 'Set ICSS_E2E_USERNAME and ICSS_E2E_PASSWORD')
await fs.mkdir(out, { recursive: true })
const login = await (await fetch(`${api}/auth/login`, {
  method: 'POST', headers: { 'Content-Type': 'application/json' },
  body: JSON.stringify({ username, password }),
})).json()
assert.equal(login.code, 0)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1600, height: 950 } })
const errors = [], writes = [], blocked = []
const result = { passed: false }
page.on('pageerror', error => errors.push(error.message))
await page.addInitScript(({ token, semester }) => {
  localStorage.setItem('icss_access_token', token)
  localStorage.setItem('schedule-semester-selection', semester)
}, { token: login.data.accessToken, semester })
let ownedPreparation
await page.route('**/api/**', async route => {
  const request = route.request(), endpoint = new URL(request.url()).pathname
  if (!endpoint.startsWith('/api/')) return route.continue()
  if (request.method() === 'GET') return route.continue()
  if (endpoint === '/api/schedules/requirements/prepare' ||
      (request.method() === 'PUT' && endpoint === `/api/schedules/requirements/${ownedPreparation}`)) {
    writes.push({ endpoint, method: request.method() })
    return route.continue()
  }
  blocked.push(endpoint)
  return route.abort('blockedbyclient')
})
try {
  await page.goto(frontend)
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false', { timeout: 20000 })
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午').fill('尽量避开周五下午')
  const prepared = page.waitForResponse(response => new URL(response.url()).pathname === '/api/schedules/requirements/prepare', { timeout: 100000 })
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  const response = await (await prepared).json()
  result.preparationCode = response.code
  result.message = response.message
  assert.equal(response.code, 0, response.message)
  ownedPreparation = response.data.preparationId
  const dialog = page.getByRole('dialog', { name: '确认本次排课要求', exact: true })
  await expect(dialog).toContainText('清单版本')
  await expect(dialog).not.toContainText('要求参数包含未知字段')
  await expect(dialog).not.toContainText('特殊要求功能尚未启用')
  await page.screenshot({ path: path.join(out, 'local-requirements-confirmed.png'), fullPage: true })
  result.preparationStatus = response.data.status
  result.issues = response.data.snapshot.issues
  result.ruleCount = response.data.snapshot.rules.length
  const cancelled = page.waitForResponse(response => new URL(response.url()).pathname === `/api/schedules/requirements/${ownedPreparation}`)
  await dialog.getByRole('button', { name: '取消，保留工作台', exact: true }).click()
  assert.equal((await (await cancelled).json()).code, 0)
  await expect(dialog).toBeHidden()
  assert.deepEqual(errors, [])
  assert.deepEqual(blocked, [])
  result.passed = true
} finally {
  await fs.writeFile(path.join(out, 'browser-live.json'), JSON.stringify({ ...result, errors, writes, blocked, solveStarted: false }, null, 2))
  await browser.close()
}
console.log(JSON.stringify(result))
