import { expect, test, type Page } from '@playwright/test'
import type { OptimizationCandidate, OptimizationChange, OptimizationPosition, OptimizationView } from '../src/api/services/optimization.service'
import { fulfillSemesterFixture } from './semester-fixture'

const semester = '2025-2026-2'
const className = '计算机（师范）241'
const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 1 }

function slot(courseId: number, day: string, startUnit: number, span = 2): OptimizationPosition {
  return { courseId, className, day, startUnit, span }
}

const moved: OptimizationChange = {
  courseId: 1, name: '班主任工作技能训练', taskType: '实验/实践', teacher: '陈老师',
  classes: [className], before: slot(1, '周二', 7), after: slot(1, '周一', 10), kind: 'MOVE',
}

const inserted: OptimizationChange = {
  courseId: 2, name: '教育技术应用', taskType: '实践', teacher: '李老师',
  classes: [className, '计算机（师范）242'], before: null, after: slot(2, '周三', 5), kind: 'INSERT',
}

function fixture(mode: 'BALANCE' | 'INSERT' = 'BALANCE') {
  const changes = mode === 'INSERT' ? [moved, inserted] : [moved]
  const candidate: OptimizationCandidate = {
    id: 'candidate-1', hash: 'candidate-1-hash', label: '方案一', placements: changes.flatMap(change => change.after ? [change.after] : []),
    optimizationChanges: changes, formalChanges: changes, workbenchChanges: [],
    actualSynchronization: changes, publishedSynchronization: changes, moved: 1,
    inserted: mode === 'INSERT' ? 1 : 0, includedCourseIds: mode === 'INSERT' ? [2] : [], remainingCourseIds: mode === 'INSERT' ? [3] : [],
    affectedClasses: [className], affectedTeachers: ['陈老师'], score: '0hard/0soft', validation: '完整课表硬约束校验通过',
    before: { dailyLoads: { [className]: [4, 8, 4, 6, 2] }, maximumDailyLoad: { [className]: 8 }, balance: 136, gaps: 0, eveningUnits: 0, totalUnits: 24, taskCount: 1 },
    after: { dailyLoads: { [className]: [6, 6, 4, 6, 2] }, maximumDailyLoad: { [className]: 6 }, balance: 128, gaps: 0, eveningUnits: 2, totalUnits: 24, taskCount: changes.length },
  }
  const view: OptimizationView = {
    preparationId: 'preparation-1', revision: 2, status: 'READY', expiresAt: '2030-01-01T00:00:00',
    inputFingerprint: 'input', workbenchFingerprint: 'workbench', errorCode: null, errorMessage: null,
    snapshot: {
      version: 1, rules, currentRules: rules, issues: [], candidates: [candidate], receipt: null, undoOfId: null,
      request: {
        semesterCode: semester, sessionId: 'session-1', requestId: 'request-1', mode, className,
        requestedCourseIds: mode === 'INSERT' ? [2, 3] : [], lockedCourseIds: [], allowCrossClass: false,
        maxMoves: 4, budgetMillis: 10000, requirementsText: '优先安排在白天',
      },
      catalog: [{ courseId: 3, taskId: 3, name: '教育实习', teachingClass: '实践',
        teacherName: '李老师', bound: false, defaultSpan: 2, classes: { [className]: 1 } }],
      baselines: { saved: [], workbench: [], actual: [], published: [], sourceTaskId: null, hasWorkbench: false, workbenchHash: '' },
      inheritedRequirements: { rules: [] },
      effectiveRequirements: { rules: [{ id: 'r1', kind: 'PREFER_TIME', priority: 'SPECIAL', evidence: ['优先安排在白天'] }] },
      elapsedMillis: 6600, searchConclusion: '已在本次范围及预算内找到经完整校验的候选',
    },
  }
  return { view, candidate }
}

async function openPlan(page: Page, view: OptimizationView) {
  const writes: string[] = []
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(({ code, sessionId }) => {
    localStorage.setItem('icss_access_token', 'optimization-card-test')
    localStorage.setItem('schedule-semester-selection', code)
    sessionStorage.setItem('icss-agent-conversation', JSON.stringify({
      version: 1, username: 'optimization-card-test', semester: code, sessionId, draft: '', open: false, messages: [],
    }))
  }, { code: semester, sessionId: view.snapshot.request.sessionId })
  await page.route('**/api/**', async route => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (request.method() !== 'GET') writes.push(path)
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    const data: Record<string, unknown> = {
      '/api/auth/me': { userId: 1, username: 'optimization-card-test', roles: ['ADMIN'] },
      '/api/system/settings': rules,
      '/api/courses': { records: [], total: 0, page: 1, pageSize: 1000 },
      '/api/schedules': { placements: [], rules },
      '/api/schedule/optimizations/capabilities': { enabled: true, hardMaxMoves: 24 },
      '/api/schedule/optimizations/current': view,
    }
    return route.fulfill({ json: { code: 0, message: 'success', data: data[path] ?? null } })
  })
  await page.goto('/import')
  await page.locator('.sidebar-toggle-edge').click()
  const card = page.getByRole('region', { name: '对话中的课表优化任务' })
  await expect(card).toBeVisible()
  await card.getByRole('button', { name: view.snapshot.candidates.length ? '查看方案' : '查看详情', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: view.snapshot.request.mode === 'INSERT' ? '课程补入方案' : '课表均衡方案' })
  await expect(dialog).toBeVisible()
  return { card, dialog, writes, errors }
}

test('widening ignores a late response from the previous revision and keeps polling', async ({ page }) => {
  const { view } = fixture()
  const revised = structuredClone(view)
  revised.revision++
  revised.snapshot.request.maxMoves = 1
  view.status = 'NO_CANDIDATE'
  view.snapshot.candidates = []
  view.snapshot.request.maxMoves = 0
  const queued = { ...revised, status: 'QUEUED' }
  const { card, dialog, errors } = await openPlan(page, view)
  await dialog.getByRole('button', { name: '关闭', exact: true }).click()
  let releaseOldRead = () => {}
  const oldRead = new Promise<void>(resolve => { releaseOldRead = resolve })
  let reads = 0
  await page.route('**/api/schedule/optimizations/current?**', async route => {
    const first = ++reads === 1
    if (first) await oldRead
    await route.fulfill({ json: { code: 0, data: first ? view : revised } })
  })
  await page.route('**/api/schedule/optimizations/*/revise', route =>
    route.fulfill({ json: { code: 0, data: queued } }))
  try {
    const started = page.waitForRequest(request => new URL(request.url()).pathname.endsWith('/optimizations/current'))
    await page.evaluate(() => window.dispatchEvent(new Event('optimization-updated')))
    await started
    await card.getByRole('button', { name: '改为最多移动 1 项，重新计算' }).click()
    await expect(card.getByRole('status')).toHaveText('等待计算')
    releaseOldRead()
    await expect(card.getByRole('status')).toHaveText('待确认')
    expect(reads).toBeGreaterThan(1)
    expect(errors).toEqual([])
  } finally { releaseOldRead() }
})

test('balance shows aligned daily loads and one copy of identical changes', async ({ page }) => {
  const { view } = fixture()
  const { card, dialog, writes, errors } = await openPlan(page, view)
  await expect(card.getByRole('status', { includeHidden: true })).toHaveText('待确认')
  await expect(dialog.getByRole('table', { name: '每日课时，单位为节' }).getByRole('columnheader')).toHaveCount(6)
  await expect(dialog.locator('.changed-load')).toHaveText(['6', '6'])
  await expect(dialog.getByText(moved.name, { exact: true })).toHaveCount(1)
  await expect(dialog.getByText('与上方相同的同步改动 · 实际课节 1 项、发布课表 1 项')).toBeVisible()
  await expect(dialog.getByText(/课表同步差异/u)).toHaveCount(0)
  await expect(dialog.getByRole('radiogroup')).toHaveCount(0)
  await expect(dialog.getByText(/第 2 版/u)).toBeHidden()
  await dialog.getByText('方案细节', { exact: true }).press('Enter')
  await expect(dialog.getByText(/第 2 版.*6.6 秒/u)).toBeVisible()
  await expect(dialog.getByText('优先安排在白天 · 本次优先')).toBeVisible()
  expect(writes).toEqual([])
  expect(errors).toEqual([])
})

test('partial insertion keeps outstanding courses and distinct synchronization origins visible', async ({ page }) => {
  const { view, candidate } = fixture('INSERT')
  candidate.publishedSynchronization = [{ ...moved, before: slot(1, '周五', 1, 1) }, inserted]
  const { dialog, writes, errors } = await openPlan(page, view)
  await expect(dialog.getByText('可排入 1 / 2 项')).toBeVisible()
  await expect(dialog.getByRole('list', { name: '仍待排的课程' })).toHaveText('教育实习')
  await expect(dialog.getByRole('region', { name: '方案改动' }).locator('.optimization-changes').first()).toContainText(inserted.name)
  await expect(dialog.getByText('计算机（师范）241、计算机（师范）242', { exact: false })).toBeVisible()
  const disclosure = dialog.getByText('课表同步差异 · 1 项', { exact: true })
  await expect(disclosure).toBeVisible()
  await expect(dialog.getByText('周五 1 节', { exact: true })).toBeHidden()
  await disclosure.click()
  await expect(dialog.getByText('周五 1 节', { exact: true })).toBeVisible()
  await expect(dialog.getByText('发布课表', { exact: true })).toBeVisible()
  await expect(dialog.getByRole('button', { name: '确认应用方案' })).toBeEnabled()
  expect(writes).toEqual([])
  expect(errors).toEqual([])
})

test('sync-only changes stay open and an unavailable workbench disables confirmation on a narrow screen', async ({ page }) => {
  const { view, candidate } = fixture()
  candidate.formalChanges = []
  candidate.workbenchChanges = [moved]
  view.snapshot.baselines.hasWorkbench = true
  await page.setViewportSize({ width: 375, height: 640 })
  const { dialog, writes, errors } = await openPlan(page, view)
  await expect(dialog.getByRole('status')).toHaveText('方案已失效')
  await expect(dialog.getByText(/工作台在计算后已改变/u)).toBeVisible()
  await expect(dialog.getByText(/确认时会一并保存工作台中的修改/u)).toHaveCount(0)
  await expect(dialog.getByText('实际课节、发布课表', { exact: true })).toBeVisible()
  await expect(dialog.getByText(moved.name, { exact: true }).first()).toBeVisible()
  const confirm = dialog.getByRole('button', { name: '确认应用并保存' })
  await expect(confirm).toBeDisabled()
  await expect(confirm).toBeInViewport()
  expect(await dialog.evaluate(el => el.scrollWidth <= el.clientWidth)).toBeTruthy()
  expect(writes).toEqual([])
  expect(errors).toEqual([])
})
