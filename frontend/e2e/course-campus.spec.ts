import process from 'node:process'
import { test, expect } from '@playwright/test'
import type { Course } from '../src/types/domain'
import { fulfillSemesterFixture } from './semester-fixture'

test.use({ headless: true, channel: process.env.ICSS_E2E_BROWSER_CHANNEL })

test('import preview retains both campuses and shows unknown campus as empty', async ({ page }) => {
  const rows: Course[] = [
    { id: 1, name: '下沙课程', teacher: '教师甲', classGroup: '甲班', duration: 32, campus: '下沙' },
    { id: 2, name: '仓前课程', teacher: '教师甲', classGroup: '甲班', duration: 32, campus: '仓前' },
    { id: 3, name: '无校区课程', teacher: '教师乙', classGroup: '乙班', duration: 32 },
  ]
  let imported = false
  const uploads: string[] = []
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'campus-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/courses/import') {
      imported = true
      uploads.push(route.request().postDataBuffer()?.toString() || '')
      data = { semesterCode: '2025-2026-2', totalRows: 3, successRows: 3, previewCount: 3, previewCourses: rows }
    }
    if (path === '/api/courses') data = { records: imported ? rows : [], total: imported ? 3 : 0, page: 1, pageSize: 1000 }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await expect(page.getByRole('columnheader', { name: '校区', exact: true })).toBeVisible()
  await page.locator('input[type="file"]').setInputFiles({ name: 'campus.xlsx', mimeType: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet', buffer: Buffer.from('campus fixture') })
  await page.getByRole('button', { name: '解析并校验数据' }).click()
  await expect(page.locator('tbody tr')).toHaveCount(3)
  for (const [name, campus] of [['下沙课程', '下沙'], ['仓前课程', '仓前'], ['无校区课程', '—']]) {
    const row = page.getByRole('row').filter({ hasText: name })
    await expect(row.getByRole('cell').nth(3)).toHaveText(campus || '')
  }
  await expect(page.getByRole('button', { name: '下一步：智能排课' })).toBeEnabled()
  expect(uploads).toHaveLength(1)
  expect(uploads[0]).toContain('campus.xlsx')
})
