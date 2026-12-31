import { fulfillSemesterFixture } from './semester-fixture'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 2 }
const courses = Array.from({ length: 12 }, (_, index) => ({
  id: index + 1,
  name: `课程 ${index + 1}`,
  courseCode: `C${index + 1}`,
  teacher: `教师 ${index + 1}`,
  classGroup: '甲班',
  duration: 32,
  lessonCount: 1,
}))

async function setup(page: Page) {
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'drag-scroll-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    if (!path.startsWith('/api/')) { await route.continue(); return }
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: [], rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'bindings' }
    if (path === '/api/schedules/drafts/participation-preview') data = { version: 'p', courses: [] }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.setViewportSize({ width: 1280, height: 560 })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.locator('.left .course-card')).toHaveCount(12)
}

function dragOverAt(page: Page, x: number, y: number) {
  return page.evaluate(({ x, y }) => {
    window.dispatchEvent(new DragEvent('dragover', { clientX: x, clientY: y, bubbles: true, cancelable: true }))
  }, { x, y })
}

test('hovering the pool bottom edge keeps scrolling until the drag ends', async ({ page }) => {
  await setup(page)
  const pool = page.locator('.pool-list')
  const poolBox = await pool.boundingBox()
  if (!poolBox) throw new Error('missing pool geometry')
  expect(await pool.evaluate(el => el.scrollHeight - el.clientHeight)).toBeGreaterThan(200)

  const card = page.locator('.left .course-card').first()
  const transfer = await page.evaluateHandle(() => new DataTransfer())
  await card.dispatchEvent('dragstart', { dataTransfer: transfer })

  await dragOverAt(page, poolBox.x + poolBox.width / 2, poolBox.y + poolBox.height - 8)
  await page.waitForTimeout(500)
  expect(await pool.evaluate(el => el.scrollTop)).toBeGreaterThan(50)

  await card.dispatchEvent('dragend', { dataTransfer: transfer })
  const stoppedAt = await pool.evaluate(el => el.scrollTop)
  await page.waitForTimeout(400)
  expect(await pool.evaluate(el => el.scrollTop)).toBe(stoppedAt)
})

test('page scrolls while a card hovers a lower row and the preview stays on the hovered row', async ({ page }) => {
  await setup(page)
  const app = page.locator('.app-main')
  const appBox = await app.boundingBox()
  const cell = page.locator('.schedule-table tbody > tr').nth(2).locator('td.drop-cell').nth(1)
  const cellBox = await cell.boundingBox()
  if (!appBox || !cellBox) throw new Error('missing geometry')
  expect(await app.evaluate(el => el.scrollHeight - el.clientHeight)).toBeGreaterThan(100)

  const card = page.locator('.left .course-card').first()
  const transfer = await page.evaluateHandle(() => new DataTransfer())
  await card.dispatchEvent('dragstart', { dataTransfer: transfer })

  const centerX = cellBox.x + cellBox.width / 2
  const centerY = cellBox.y + cellBox.height / 2
  await cell.dispatchEvent('dragenter', { dataTransfer: transfer, clientX: centerX, clientY: centerY })
  await expect(page.locator('.drop-preview')).toBeVisible()

  const edgeY = appBox.y + appBox.height - 6
  await dragOverAt(page, centerX, edgeY)
  await page.waitForFunction(() => ((document.querySelector('.app-main') as HTMLElement | null)?.scrollTop ?? 0) > 50, undefined, { timeout: 3000 })

  const geometry = await page.evaluate(({ y }) => {
    const rows = Array.from(document.querySelectorAll('.schedule-table tbody > tr'))
    const row = rows.find(item => {
      const bounds = item.getBoundingClientRect()
      return y >= bounds.top && y < bounds.bottom
    })
    const preview = document.querySelector('.drop-preview')
    return {
      rowTop: row ? row.getBoundingClientRect().top : null,
      previewTop: preview ? preview.getBoundingClientRect().top : null,
    }
  }, { y: edgeY })
  expect(geometry.rowTop).not.toBeNull()
  expect(geometry.previewTop).not.toBeNull()
  expect(Math.abs((geometry.previewTop ?? 0) - (geometry.rowTop ?? 0))).toBeLessThan(4)

  await card.dispatchEvent('dragend', { dataTransfer: transfer })
  await expect(page.locator('.drop-preview')).toHaveCount(0)
})

test('a real mouse drag scrolls the pool and stops after cancel', async ({ page }) => {
  await setup(page)
  const pool = page.locator('.pool-list')
  const poolBox = await pool.boundingBox()
  const cardBox = await page.locator('.left .course-card').first().boundingBox()
  if (!poolBox || !cardBox) throw new Error('missing geometry')

  await page.mouse.move(cardBox.x + 30, cardBox.y + 24)
  await page.mouse.down()
  await page.mouse.move(cardBox.x + 40, cardBox.y + 44, { steps: 5 })
  await page.mouse.move(poolBox.x + poolBox.width / 2, poolBox.y + poolBox.height - 10, { steps: 12 })
  await page.waitForTimeout(800)
  expect(await pool.evaluate(el => el.scrollTop)).toBeGreaterThan(30)

  await page.keyboard.press('Escape')
  const stoppedAt = await pool.evaluate(el => el.scrollTop)
  await page.waitForTimeout(400)
  expect(await pool.evaluate(el => el.scrollTop)).toBe(stoppedAt)
  await page.mouse.up()
})
