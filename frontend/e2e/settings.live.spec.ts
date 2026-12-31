import process from 'node:process'
import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'

test.skip(process.env.ICSS_LIVE_ACCEPTANCE !== 'true', 'Requires isolated temporary users created by the local acceptance harness')

async function login(page: Page, role: 'ADMIN' | 'USER') {
  const username = process.env[`ICSS_LIVE_${role}_USERNAME`]
  const password = process.env[`ICSS_LIVE_${role}_PASSWORD`]
  if (!username || !password) throw new Error('Missing temporary acceptance credentials')
  await page.goto('/login')
  await page.getByPlaceholder('请输入账号').fill(username)
  await page.getByPlaceholder('请输入密码').fill(password)
  await page.getByRole('button', { name: '登录', exact: true }).click()
  await expect(page).toHaveURL(/\/$/)
  await page.goto('/settings')
}

test('real admin login saves global rules, reloads and cancels a draft', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await login(page, 'ADMIN')
  const morning = page.locator('.period-item').first().getByRole('spinbutton')
  await expect(morning).toBeEnabled()
  const original = Number(await morning.inputValue())
  const changed = original === 6 ? 5 : original + 1
  const writes: string[] = []
  page.on('request', request => {
    if (request.url().endsWith('/api/system/settings') && request.method() === 'PUT') writes.push(request.url())
  })
  await morning.fill(String(changed))
  await morning.press('Tab')
  await page.getByRole('button', { name: '取消修改', exact: true }).click()
  await expect(morning).toHaveValue(String(original))
  expect(writes).toHaveLength(0)
  await morning.fill(String(changed))
  await morning.press('Tab')
  const response = page.waitForResponse(response => response.url().endsWith('/api/system/settings') && response.request().method() === 'PUT')
  await page.getByRole('button', { name: '保存规则', exact: true }).click()
  const body: unknown = await (await response).json()
  expect(body).toMatchObject({ code: 0, data: { periodCounts: { morning: changed } } })
  const notice = page.getByRole('dialog', { name: '排课规则已保存', exact: true })
  await expect(notice).toBeVisible()
  await expect(notice).toContainText('新规则将在下一次全量重排时生效')
  await expect(notice).toContainText('请先在排课工作台点击“清空所排课程”，再启动智能排课')
  await expect(notice).toContainText('保留已排课程进行补排时，仍沿用原课表规则')
  await page.screenshot({ path: 'test-results/settings-rule-save-notice-live.png', fullPage: true, animations: 'disabled' })
  await notice.getByRole('button', { name: '我知道了', exact: true }).click()
  await expect(notice).not.toBeVisible()
  await page.reload()
  await expect(morning).toHaveValue(String(changed))
  expect(writes).toHaveLength(1)

  const semester = process.env.ICSS_LIVE_SEMESTER
  const tag = process.env.ICSS_LIVE_FIXTURE_TAG
  if (!semester || !tag) throw new Error('Missing isolated semester fixture')
  // Select the isolated fixture through the existing cross-page storage contract.
  // The shell only lists fixed business semesters, so set this after it mounts.
  await page.evaluate(value => localStorage.setItem('schedule-semester-selection', value), semester)
  await page.getByRole('button', { name: '返回', exact: true }).click()
  await expect(page).toHaveURL(/\/$/)
  await page.getByRole('heading', { name: '智能排课系统', exact: true }).click()
  await expect(page.getByRole('button', { name: '下一步：智能排课', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.schedule-table tbody > tr')).toHaveCount(18)
  const firstCell = page.locator('.schedule-table tbody > tr').first().locator('td.drop-cell').first()
  await expect(firstCell.getByText(tag + '_Alpha', { exact: true })).toBeVisible()
  await expect(firstCell.getByText(tag + '_Beta', { exact: true })).toBeVisible()
  await firstCell.getByText(tag + '_Alpha', { exact: true }).dblclick()
  await expect(firstCell.getByText(tag + '_Alpha', { exact: true })).toHaveCount(0)
  await expect(firstCell.getByText(tag + '_Beta', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '↶', exact: true }).click()
  await expect(firstCell.getByText(tag + '_Alpha', { exact: true })).toBeVisible()
  const saveResponse = page.waitForResponse(response => response.url().endsWith('/api/schedules/save') && response.request().method() === 'POST')
  await page.getByRole('button', { name: '保存修改', exact: true }).click()
  expect(await (await saveResponse).json()).toMatchObject({ code: 0 })
  await expect(page.getByText('排课修改已保存', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '下一步：生成课表', exact: true }).click()
  await expect(page.locator('.pdf-grid').getByText(new RegExp(tag + '_Alpha'))).toBeVisible()
  await expect(page.locator('.pdf-grid').getByText(new RegExp(tag + '_Beta'))).toBeVisible()
  expect(errors).toEqual([])
})

test('real ordinary login remains read-only; shortcut preference persists locally', async ({ page }) => {
  await login(page, 'USER')
  await expect(page.getByText('当前账号可查看排课规则，修改需要管理员权限。')).toBeVisible()
  await expect(page.getByRole('spinbutton').first()).toBeDisabled()
  const writes: string[] = []
  page.on('request', request => {
    if (request.url().endsWith('/api/system/settings') && request.method() === 'PUT') writes.push(request.url())
  })
  await page.getByRole('button', { name: '排课助手设置', exact: true }).click()
  const toggle = page.getByRole('switch')
  await expect(toggle).toBeChecked()
  await page.locator('.setting-switch').click()
  await expect(toggle).not.toBeChecked()
  await page.reload()
  await page.getByRole('button', { name: '排课助手设置', exact: true }).click()
  await expect(toggle).not.toBeChecked()
  expect(writes).toHaveLength(0)
})
