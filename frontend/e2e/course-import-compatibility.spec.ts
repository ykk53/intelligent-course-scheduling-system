import process from 'node:process'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'
import { fulfillSemesterFixture } from './semester-fixture'

test.use({ headless: true, hasTouch: true, channel: process.env.ICSS_E2E_BROWSER_CHANNEL })
const helpText = '课程名称、课程代码、教学班组成、教学班必填；优先按任务总学时计算节数，课程总学时用于展示。兼容旧表总学时及理论/实验/实践分项；教师、周次可选。排课规则中可设置留学生过滤和无校区列时按年级填充校区：所设年级下沙，其余仓前，默认26级且开启。'
const courses = [{ id: 1, name: '原有课程', teacher: '教师甲', classGroup: '甲班', duration: 32, campus: '仓前' }]
async function setup(page: Page, options: { rejectImport?: boolean; refreshError?: boolean; delay?: boolean } = {}) {
  const state = { imports: 0, schemaReads: 0, imported: false, importBodies: [] as string[] }
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'import-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 1 }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: [], rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'fixture' }
    if (path === '/api/courses/import-fields') {
      state.schemaReads++
      return route.abort('failed')
    }
    if (path === '/api/courses') {
      if (state.imported && options.refreshError) return route.fulfill({ json: { code: 5000, message: '列表不可用' } })
      data = { records: courses, total: 1, page: 1, pageSize: 1000 }
    }
    if (path === '/api/courses/import') {
      state.imports++
      state.importBodies.push(route.request().postData() || '')
      if (options.delay) await new Promise(resolve => setTimeout(resolve, 500))
      if (options.rejectImport) return route.fulfill({ json: { code: 4002, message: '缺少必要字段：教学班组成、总学时、课程代码、教学班' } })
      state.imported = true
      data = { semesterCode: '2025-2026-2', totalRows: 1, successRows: 1, previewCount: 1, previewCourses: courses }
    }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await expect(page.getByText('原有课程', { exact: true })).toBeVisible()
  return state
}
async function selectFile(page: Page, name = 'teaching-tasks.xlsx') {
  await page.locator('input[type="file"]').setInputFiles({ name, mimeType: 'application/octet-stream', buffer: Buffer.from('fixture') })
}

test('international-course switch lives in Settings rules and still controls imports after refresh', async ({ page }, testInfo) => {
  const state = await setup(page)
  const toggle = page.getByRole('switch', { name: '排除留学生课程', exact: true })
  await expect(toggle).toHaveCount(0)
  await page.goto('/settings')
  await expect(page.getByRole('heading', { name: '排课规则', exact: true })).toBeVisible()
  await expect(toggle).toBeChecked()
  const control = page.locator('.el-switch').filter({ has: toggle })
  await control.click()
  await expect(toggle).not.toBeChecked()
  await page.reload()
  await expect(toggle).not.toBeChecked()
  await expect(control).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath('settings-rules-off.png'), fullPage: true, animations: 'disabled' })
  await page.goto('/import')
  await expect(toggle).toHaveCount(0)
  await selectFile(page)
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  await expect.poll(() => state.importBodies.length).toBe(1)
  expect(state.importBodies[0]).toContain('name="excludeInternationalStudents"\r\n\r\nfalse')
  await expect(page.getByRole('button', { name: '下一步：智能排课', exact: true })).toBeEnabled()
  await page.goto('/settings')
  await control.click()
  await expect(toggle).toBeChecked()
  await page.screenshot({ path: testInfo.outputPath('settings-rules-on.png'), fullPage: true, animations: 'disabled' })
  await page.goto('/import')
  await selectFile(page)
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  await expect.poll(() => state.importBodies.length).toBe(2)
  expect(state.importBodies[1]).toContain('name="excludeInternationalStudents"\r\n\r\ntrue')
  await expect(page.getByRole('button', { name: '下一步：智能排课', exact: true })).toBeEnabled()
  await page.screenshot({ path: testInfo.outputPath('import-without-switch.png'), fullPage: true, animations: 'disabled' })
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(page.getByRole('dialog', { name: '排课设置', exact: true })).toBeVisible()
  await expect(toggle).toHaveCount(0)
})

test('campus switch shares the exclusion frame and independently controls the next import', async ({ page }, testInfo) => {
  const state = await setup(page)
  const campus = page.getByRole('switch', { name: '按年级自动填充校区', exact: true })
  const exclude = page.getByRole('switch', { name: '排除留学生课程', exact: true })
  await expect(campus).toHaveCount(0)
  await page.goto('/settings')
  const frame = page.locator('.setting-card').filter({ has: exclude })
  await expect(frame.getByRole('switch')).toHaveCount(2)
  await expect(frame.getByRole('switch', { name: '按年级自动填充校区', exact: true })).toBeChecked()
  await expect(frame).toContainText('软工261')
  const grade = frame.getByRole('textbox', { name: '校区填充年级', exact: true })
  await expect(grade).toHaveValue('26')
  await grade.fill('27')
  await expect(frame).toContainText('软工271')
  await page.screenshot({ path: testInfo.outputPath('shared-import-settings.png'), fullPage: true, animations: 'disabled' })
  await page.reload()
  await expect(page.locator('.setting-card').filter({ has: exclude }).getByRole('textbox', { name: '校区填充年级', exact: true })).toHaveValue('27')
  await expect(page.locator('.setting-card').filter({ has: exclude })).toContainText('软工271')
  await page.locator('.el-switch').filter({ has: campus }).click()
  await expect(campus).not.toBeChecked()
  await expect(exclude).toBeChecked()
  await page.reload()
  await expect(campus).not.toBeChecked()
  await page.goto('/import')
  await selectFile(page)
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  await expect.poll(() => state.importBodies.length).toBe(1)
  expect(state.importBodies[0]).toContain('name="autoFillCampusByGrade"\r\n\r\nfalse')
  expect(state.importBodies[0]).toContain('name="excludeInternationalStudents"\r\n\r\ntrue')
  expect(state.importBodies[0]).toContain('name="campusGrade"\r\n\r\n27')
  await page.goto('/settings')
  await page.locator('.el-switch').filter({ has: campus }).click()
  await expect(campus).toBeChecked()
  await page.goto('/import')
  await selectFile(page)
  await page.getByRole('button', { name: '解析并校验数据', exact: true }).click()
  await expect.poll(() => state.importBodies.length).toBe(2)
  expect(state.importBodies[1]).toContain('name="autoFillCampusByGrade"\r\n\r\ntrue')
  expect(state.importBodies[1]).toContain('name="excludeInternationalStudents"\r\n\r\ntrue')
  expect(state.importBodies[1]).toContain('name="campusGrade"\r\n\r\n27')
})

for (const trigger of ['hover', 'click', 'touch', 'keyboard'] as const) {
  test(`question mark shows only field names on ${trigger} without opening a dialog`, async ({ page }) => {
    const state = await setup(page)
    const help = page.getByRole('button', { name: '查看导入字段要求', exact: true })
    if (trigger === 'hover') await help.hover()
    else if (trigger === 'click') await help.click()
    else if (trigger === 'touch') {
      await page.touchscreen.tap(...await help.evaluate(element => {
        const rect = element.getBoundingClientRect()
        return [rect.x + rect.width / 2, rect.y + rect.height / 2] as [number, number]
      }))
    } else { await help.focus(); await page.keyboard.press('Enter') }
    const bubble = page.getByRole('tooltip')
    await expect(bubble).toBeVisible()
    await expect(bubble).toHaveText(helpText)
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await expect(page.locator('.import-help-modal')).toHaveCount(0)
    await expect(page.locator('.app-main')).toHaveCSS('overflow-y', 'auto')
    await expect(help).not.toHaveAttribute('title')
    if (trigger === 'keyboard') await page.keyboard.press('Escape')
    else await page.getByRole('heading', { name: '数据预览', exact: true }).click()
    await expect(bubble).toBeHidden()
    expect(state.schemaReads).toBe(0)
    expect(state.imports).toBe(0)
  })
}

test('missing fields report exact backend error and preserve existing courses', async ({ page }) => {
  const state = await setup(page, { rejectImport: true }); await selectFile(page)
  await page.getByRole('button', { name: '解析并校验数据' }).click()
  await expect(page.getByText('缺少必要字段：教学班组成、总学时、课程代码、教学班', { exact: true })).toBeVisible()
  await expect(page.getByText('原有课程', { exact: true })).toBeVisible(); expect(state.imports).toBe(1)
  await expect(page.getByText('导入完成', { exact: false })).toBeHidden()
})

test('invalid extension prevents upload and an empty selection prompts for a file', async ({ page }) => {
  const state = await setup(page); await selectFile(page, 'tasks.txt')
  await expect(page.getByText('请选择 .xls 或 .xlsx 格式的 Excel 文件', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '解析并校验数据' }).click()
  await expect(page.getByText('请先选择《教学任务》Excel 文件', { exact: true })).toBeVisible(); expect(state.imports).toBe(0)
})

test('busy import prevents duplicate requests and disables navigation', async ({ page }) => {
  const state = await setup(page, { delay: true }); await selectFile(page)
  const button = page.getByRole('button', { name: '解析并校验数据' })
  await button.evaluate(element => { (element as HTMLButtonElement).click(); (element as HTMLButtonElement).click() })
  await expect(page.getByRole('button', { name: '下一步：智能排课' })).toBeDisabled()
  await expect(page.getByText('导入完成，共 1 条任务', { exact: true })).toBeVisible(); expect(state.imports).toBe(1)
  await expect(page.getByRole('button', { name: '下一步：智能排课' })).toBeEnabled()
})

test('a list refresh failure after committed import does not pretend the import failed', async ({ page }) => {
  const state = await setup(page, { refreshError: true }); await selectFile(page)
  await page.getByRole('button', { name: '解析并校验数据' }).click()
  await expect(page.getByText('导入已完成，完整课程列表刷新失败，请刷新页面；无需重复导入', { exact: true })).toBeVisible()
  await expect(page.getByText('原有课程', { exact: true })).toBeVisible(); expect(state.imports).toBe(1)
})

for (const viewport of [{ width: 1528, height: 732 }, { width: 1280, height: 720 }, { width: 1024, height: 600 }]) {
  test(`field bubble fits within ${viewport.width}x${viewport.height} and closes when leaving`, async ({ page }) => {
    await page.setViewportSize(viewport)
    await setup(page)
    const help = page.getByRole('button', { name: '查看导入字段要求', exact: true })
    await help.hover()
    const bubble = page.getByRole('tooltip')
    await expect(bubble).toBeVisible()
    await expect(bubble).toHaveText(helpText)
    await expect(bubble).toBeInViewport({ ratio: 1 })
    await expect(page.getByRole('dialog')).toHaveCount(0)
    await page.mouse.move(viewport.width - 10, viewport.height - 10)
    await expect(bubble).toBeHidden()
  })
}
