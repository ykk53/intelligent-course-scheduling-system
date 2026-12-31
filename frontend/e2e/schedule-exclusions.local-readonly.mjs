import { chromium } from 'playwright'
import { expect } from '@playwright/test'
import path from 'node:path'

const token = process.env.ICSS_LOCAL_EXCLUSION_TOKEN
const report = process.env.ICSS_LOCAL_EXCLUSION_REPORT
if (!token || !report) throw new Error('Missing local verification configuration')
const browser = await chromium.launch({ channel: 'msedge', headless: true })
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1100 } })
  const writes = []
  const errors = []
  page.on('request', request => {
    const url = new URL(request.url())
    if (url.pathname.startsWith('/api/') && !['GET', 'HEAD', 'OPTIONS'].includes(request.method())) {
      writes.push(request.method() + ' ' + url.pathname)
    }
  })
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(value => {
    localStorage.setItem('icss_access_token', value)
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  }, token)
  const apiGet = async endpoint => {
    const response = await page.request.get('http://127.0.0.1:8080/api' + endpoint, { headers: { Authorization: 'Bearer ' + token } })
    const body = await response.json(); expect(body.code).toBe(0); return body.data
  }
  const initial = await apiGet('/schedules/exclusions?semester=2025-2026-2')
  const excludedCount = initial.courses.filter(course => course.excluded).length
  const candidate = initial.courses.find(course => !course.excluded)
  expect(candidate).toBeTruthy()
  const classLabel = [...new Set([candidate.teachingClass, candidate.classGroup].filter(Boolean))].join(' · ') || '未提供班级'
  const label = [candidate.courseCode || '未提供代码', candidate.courseName, classLabel, candidate.teacher || '未提供教师'].join(' · ')
  const settings = () => page.getByRole('dialog', { name: '排课设置', exact: true })
  const open = async () => {
    await page.getByRole('button', { name: '排课设置', exact: true }).click()
    await expect(settings().getByText('已排除 ' + excludedCount + ' 门课', { exact: true })).toBeVisible()
    await settings().locator('.setting-section').filter({ hasText: '5. 不参与排课的课程' })
      .getByRole('button', { name: '查看课程', exact: true }).click()
    const dialog = page.getByRole('dialog', { name: '不参与排课的课程', exact: true })
    await expect(dialog.getByText(label, { exact: true }).first()).toBeVisible()
    return dialog
  }
  await page.goto('http://localhost:5173/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  let dialog = await open()
  const left = dialog.locator('.el-transfer-panel').first()
  const filter = left.getByPlaceholder('搜索课程代码、名称、教学班或教师')
  await filter.fill(candidate.courseCode || candidate.courseName)
  await expect(left.getByText(label, { exact: true }).first()).toBeVisible()
  await filter.fill('')
  const automatic = dialog.locator('.el-transfer-panel').nth(1).locator('.el-transfer-panel__item').first().getByRole('checkbox')
  if (initial.courses.some(course => course.automatic)) await expect(automatic).toBeDisabled()
  await page.screenshot({ path: path.join(report, 'local-transfer.png'), fullPage: true })
  await left.locator('.el-transfer-panel__item').filter({ hasText: label }).first().click()
  await dialog.getByRole('button', { name: '排除课程', exact: true }).click()
  await expect(dialog.locator('.el-transfer-panel').nth(1).getByText(label, { exact: true }).first()).toBeVisible()
  await dialog.getByRole('button', { name: '取消', exact: true }).click()
  await expect(dialog).not.toBeVisible()
  await expect(settings().getByText('已排除 ' + excludedCount + ' 门课', { exact: true })).toBeVisible()
  await page.screenshot({ path: path.join(report, 'local-settings.png'), fullPage: true })
  await settings().getByRole('button', { name: '返回', exact: true }).click()
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  dialog = await open()
  await expect(dialog.locator('.el-transfer-panel').first().getByText(label, { exact: true }).first()).toBeVisible()
  expect(await apiGet('/schedules/exclusions?semester=2025-2026-2')).toEqual(initial)
  expect(writes).toEqual([])
  expect(errors).toEqual([])
  console.log(JSON.stringify({ passed: true, courseCount: initial.courses.length, excludedCount,
    apiWrites: writes.length, pageErrors: errors.length, scenarios: ['真实接口', '排除数量', '课程代码和名称', '搜索', '系统排除只读', '穿梭框选择及取消', '刷新重入'] }))
} finally { await browser.close() }
