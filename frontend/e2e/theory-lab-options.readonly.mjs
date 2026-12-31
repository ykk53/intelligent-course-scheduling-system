import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import process from 'node:process'
import { chromium, expect } from '@playwright/test'

const out = process.env.ICSS_LIVE_REPORT
const token = process.env.ICSS_LIVE_TOKEN
assert(out && token)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } })
const errors = [], writes = []
page.on('pageerror', error => errors.push(error.message))
try {
  await page.addInitScript(token => localStorage.setItem('icss_access_token', token), token)
  await page.route('**/api/**', async route => {
    const request = route.request()
    if (new URL(request.url()).pathname.startsWith('/api/') && !['GET', 'HEAD'].includes(request.method())) {
      writes.push({ method: request.method(), path: new URL(request.url()).pathname })
      return route.abort()
    }
    return route.continue()
  })
  await page.goto('http://127.0.0.1:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.locator('.setting-section').filter({ hasText: '4. 理论实验绑定设置' }).getByRole('button', { name: '查看课程', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '理论实验绑定设置', exact: true })
  await expect(dialog.locator('.el-transfer-panel').first()).toContainText('默认连排')
  await expect(dialog.locator('.el-transfer-panel').last()).toContainText('可分开排课')
  const gear = dialog.getByRole('button', { name: /^设置 / }).first()
  await gear.click()
  const option = page.getByRole('dialog', { name: '理论／实验节数设置', exact: true })
  await expect(option.getByRole('spinbutton', { name: '理论节数', exact: true })).toBeVisible()
  await option.getByRole('button', { name: '取消', exact: true }).click()
  await page.screenshot({ path: path.join(out, 'installed-settings.png'), fullPage: true, animations: 'disabled' })
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  assert.deepEqual(errors, []); assert.deepEqual(writes, [])
  await fs.writeFile(path.join(out, 'installed-browser.json'), JSON.stringify({ errors, writes, gearAndRefresh: true }, null, 2))
} finally { await browser.close() }
