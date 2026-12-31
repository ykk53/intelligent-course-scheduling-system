import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const token = process.env.ICSS_FIELDS_TOKEN
const report = process.env.ICSS_FIELDS_REPORT
assert(token && report)
const browser = await chromium.launch({ channel: 'msedge', headless: true })
const page = await browser.newPage({ viewport: { width: 1528, height: 732 }, deviceScaleFactor: 1.25 })
const pageErrors = [], blockedWrites = [], responses = [], layouts = []
page.on('pageerror', error => pageErrors.push(error.message))
await page.addInitScript(value => { localStorage.setItem('icss_access_token', value) }, token)
await page.route('**/api/**', async route => {
  const request = route.request(), url = new URL(request.url())
  if (url.pathname.startsWith('/api/') && !['GET', 'HEAD', 'OPTIONS'].includes(request.method())) {
    blockedWrites.push({ method: request.method(), path: url.pathname })
    return route.abort('blockedbyclient')
  }
  await route.continue()
})
page.on('response', response => {
  if (new URL(response.url()).pathname === '/api/courses/import-fields') responses.push(response.status())
})
try {
  for (const viewport of [{ width: 1528, height: 732 }, { width: 1280, height: 720 }, { width: 1024, height: 600 }]) {
    await page.setViewportSize(viewport)
    await page.goto('http://127.0.0.1:5173/import')
    await page.locator('.app-main').evaluate(element => { element.scrollTop = 60 })
    await page.getByRole('button', { name: '查看导入字段要求', exact: true }).click()
    const bubble = page.getByRole('tooltip')
    await expect(bubble).toBeVisible()
    await expect(bubble).toHaveText('课程名称，课程代码，教学班组成，教学班，总学时（或课程总学时），教师姓名，周次，校区；可选分项：课程理论/实验/实践总学时')
    await expect(bubble).toBeInViewport({ ratio: 1 })
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await expect(page.locator('.import-help-modal')).toHaveCount(0)
    await expect(page.locator('.app-main')).toHaveCSS('overflow-y', 'auto')
    const layout = await bubble.evaluate(element => {
      const rect = element.getBoundingClientRect()
      return { top: rect.top, left: rect.left, right: rect.right, bottom: rect.bottom }
    })
    await page.screenshot({ path: path.join(report, `fields-${viewport.width}x${viewport.height}.png`), fullPage: true, animations: 'disabled' })
    layouts.push({ viewport, deviceScaleFactor: 1.25, ...layout })
    await page.getByRole('heading', { name: '数据预览', exact: true }).click()
    await expect(bubble).toBeHidden()
    await page.getByRole('button', { name: '查看导入字段要求', exact: true }).hover()
    await expect(bubble).toBeVisible()
    await page.mouse.move(viewport.width - 10, viewport.height - 10)
    await expect(bubble).toBeHidden()
  }
  assert.deepEqual(blockedWrites, [])
  assert.deepEqual(pageErrors, [])
  assert.equal(responses.length, 0)
  await fs.writeFile(path.join(report, 'browser-readonly.json'), JSON.stringify({ passed: true, refreshRounds: 3, fieldResponses: responses, fieldHelpBubble: true, pageErrors, blockedWrites, layouts }, null, 2))
  console.log('Current 5173/8080 page verified at 3 window sizes and 125% pixel density: field bubble on hover and click, no dialog or writes.')
} catch (error) {
  await page.screenshot({ path: path.join(report, 'fields-failure.png'), fullPage: true, animations: 'disabled' })
  throw error
} finally { await browser.close() }
