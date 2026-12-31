import { test, expect, type Page } from '@playwright/test'
import { fulfillSemesterFixture } from './semester-fixture'
import type { PreparePayload, RequirementChange, RequirementPreparation } from '../src/api/services/requirements.service'
import type { ScheduleTaskResult } from '../src/api/services/schedule.service'

const semester = '2025-2026-2'
const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 0 }
const text = '避开周五下午'
const courses = [{ id: 1, name: '要求课程', teacher: '教师甲', classGroup: '验收班', duration: 32, lessonCount: 2, weeks: '1-16' }]
function snapshot(payload: PreparePayload): RequirementPreparation {
  return { preparationId: crypto.randomUUID(), revision: 1, status: 'READY', expiresAt: '2030-01-01T12:00:00', taskId: null, confirmedRevision: null,
    snapshot: { sourceText: payload.run.specialRequirements || text, run: payload.run, baseline: payload.baseline,
      rules: [{ id: 'r1', suggestion: { kind: 'PREFER_TIME', direction: 'AVOID', scopeType: 'ALL', objectText: '', windows: [{ dayOfWeek: 5, part: 'AFTERNOON', startPeriod: null, endPeriod: null }], priorityClass: null, weightStrength: null, evidenceText: text, reason: '未指定重要性' },
        scopeRef: 'ALL', priorityClass: 'SPECIAL', weightStrength: 'NORMAL', windows: [{ dayOfWeek: 5, part: 'AFTERNOON', startPeriod: null, endPeriod: null }], priorityOrigin: 'SERVER_DEFAULT', suggestedPriority: null }],
      relaxations: [], coverage: [{ text, status: 'MAPPED', reason: '时间偏好' }], candidates: [{ ref: 'ALL', type: 'ALL', name: '', label: '本学期全部参与排课任务', courseIds: [1], classIds: [] }],
      compiled: { rules: [{ id: 'r1', kind: 'PREFER_TIME', level: 0, weight: 4, courseIds: [1], evidence: [text] }] }, issues: [], timeRules: rules, policyVersion: 'requirements-three-tiers-v1', inputFingerprint: 'native-version' } }
}
async function setup(page: Page, mode: 'normal' | 'parse-fail' | 'needs-input' = 'normal') {
  const state = { prepares: [] as PreparePayload[], saves: 0, runs: [] as Record<string, unknown>[], updates: [] as RequirementChange[][],
    errors: [] as string[], prep: null as RequirementPreparation | null, rejectUpdate: false, rejectRun: false, dropResponse: false,
    taskReads: 0, taskResult: null as ScheduleTaskResult | null, reportReads: 0, rejectReport: false, reportMessage: '本次求解结果', reportGate: null as Promise<void> | null }
  page.on('pageerror', e => state.errors.push(e.message))
  await page.addInitScript(code => { localStorage.setItem('icss_access_token', 'requirements-test'); localStorage.setItem('schedule-semester-selection', code) }, semester)
  await page.route('**/api/**', async route => {
    const request = route.request(), path = new URL(request.url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['ADMIN'] }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/courses') data = { records: courses, total: courses.length, page: 1, pageSize: 1000 }
    if (path === '/api/schedules') data = { placements: [], rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: [], version: 'binding-test' }
    if (path === '/api/schedules/save') state.saves++
    if (path === '/api/schedules/requirements/prepare') {
      const payload = request.postDataJSON() as PreparePayload; state.prepares.push(payload)
      if (mode === 'parse-fail' && !payload.manualRules) return route.fulfill({ json: { code: 4402, message: '解析失败，输入已保留', data: null } })
      state.prep = snapshot(payload)
      if (mode === 'needs-input') { state.prep.status = 'NEEDS_INPUT'; state.prep.snapshot.issues = ['请选择唯一教学任务']; state.prep.snapshot.rules[0]!.scopeRef = null }
      data = state.prep
    } else if (path.startsWith('/api/schedules/requirements/') && !path.includes('/tasks/')) {
      if (request.method() === 'PUT' && state.prep) {
        const body = request.postDataJSON() as { changes: RequirementChange[]; cancel: boolean }
        state.updates.push(body.changes)
        if (state.rejectUpdate) return route.fulfill({ json: { code: 4002, message: '清单已变化，请重试', data: null } })
        state.prep.revision++
        if (body.cancel) state.prep.status = 'CANCELLED'
        else {
          const change = body.changes[0]
          if (change) Object.assign(state.prep.snapshot.rules[0]!, change, { priorityOrigin: 'USER_EDIT' })
          state.prep.status = 'READY'; state.prep.snapshot.issues = []
        }
      }
      data = state.prep
    } else if (path === '/api/schedules/run') {
      state.runs.push(request.postDataJSON() as Record<string, unknown>)
      if (state.rejectRun) return route.fulfill({ json: { code: 4002, message: '输入数据已变化，请重新准备', data: null } })
      if (!state.prep) throw new Error('No preparation')
      state.prep.status = 'CONSUMED'; state.prep.taskId = '101'; state.prep.confirmedRevision = state.prep.revision
      if (state.dropResponse) return route.abort('failed')
      data = { taskId: '101', preparationId: state.prep.preparationId }
    } else if (path === '/api/schedules/tasks/101') {
      state.taskReads++
      data = state.taskResult ?? { status: 'completed', placements: [], rules }
    } else if (path.includes('/requirements/tasks/')) {
      state.reportReads++
      const reject = state.rejectReport, message = state.reportMessage
      await state.reportGate
      if (reject) return route.fulfill({ json: { code: 4002, message: '报告暂时不可用，请重试', data: null } })
      data = { taskId: '101', preparationId: state.prep?.preparationId, confirmedRevision: state.prep?.confirmedRevision,
        status: 'completed', currentArrangementsChanged: false, message,
        entries: [{ evidence: [text], priorityClass: 'SPECIAL', status: 'SATISFIED', metricName: '不符合要求的课节数', metric: 0,
          courseIds: [1], reason: '已核验当前范围', fixedViolationUnits: 0 }] }
    }
    return route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  try { await enter(page) } catch (error) { throw new Error(`${String(error)}; page errors: ${state.errors.join('; ')}`) }
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午').fill(text)
  await page.getByRole('button', { name: '启动智能排课', exact: true }).click()
  await expect(dialog(page)).toBeVisible()
  await expect(dialog(page).getByText('正在处理，请稍候…')).toHaveCount(0)
  return state
}
async function enter(page: Page) {
  await page.goto('/import'); await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
}
function dialog(page: Page) { return page.getByRole('dialog', { name: '确认本次排课要求', exact: true }) }
async function choosePriority(page: Page, label: string) {
  await dialog(page).locator('.requirement-fields label').last().locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: label, exact: true }).click()
}

const preparationStorageKey = `schedule-requirements:test:${semester}`
function overlapResult(): ScheduleTaskResult {
  return { status: 'needs_review', published: false, overlapUnits: 77, rules: { ...rules, allowCourseOverlap: true },
    placements: [{ id: 1, courseId: 1, className: '验收班', day: '周二', startUnit: 3, span: 2 }] }
}

async function reenterFromSettings(page: Page, adopted: boolean) {
  await page.getByRole('button', { name: '设置', exact: true }).click()
  if (adopted) await page.getByRole('button', { name: '直接离开', exact: true }).click()
  await page.getByRole('button', { name: '返回', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
}

for (const { action, expectedPlacements, expectedReport } of [
  { action: '不保留此方案', expectedPlacements: 0, expectedReport: null },
  { action: '采用此方案', expectedPlacements: 1, expectedReport: expect.stringContaining('101') },
]) {
  test(`reviewing a requirement overlap candidate with ${action} stops restoring it on reentry and reload`, async ({ page }) => {
    const state = await setup(page)
    state.taskResult = overlapResult()
    await page.evaluate(key => {
      localStorage.setItem(`${key}:other-semester`, 'keep-semester')
      localStorage.setItem(key.replace(':test:', ':other-user:'), 'keep-user')
    }, preparationStorageKey)
    await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
    const review = page.getByRole('heading', { name: '候选课表仍有重合', exact: true })
    await expect(review).toBeVisible()
    // Existing browsers can hold a consumed preparation from before this fix.
    await enter(page)
    await expect(review).toBeVisible()
    const readsBeforeDecision = state.taskReads
    await page.getByRole('button', { name: action, exact: true }).click()
    await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
    await expect(page.locator('.middle .placed-name')).toHaveCount(expectedPlacements)
    expect(await page.evaluate(key => localStorage.getItem(key), preparationStorageKey)).toBeNull()
    expect(await page.evaluate(key => sessionStorage.getItem(`${key}:report`), preparationStorageKey)).toEqual(expectedReport)
    await reenterFromSettings(page, expectedPlacements > 0)
    await expect(page.locator('.middle .placed-name')).toHaveCount(expectedPlacements)
    await enter(page)
    await page.clock.install()
    await page.clock.fastForward(2500)
    await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
    await expect(dialog(page)).toHaveCount(0)
    expect(state.taskReads).toBe(readsBeforeDecision)
    expect(state.prepares).toHaveLength(1)
    expect(state.runs).toHaveLength(1)
    expect(state.saves).toBe(0)
    expect(await page.evaluate(key => [localStorage.getItem(`${key}:other-semester`),
      localStorage.getItem(key.replace(':test:', ':other-user:'))], preparationStorageKey)).toEqual(['keep-semester', 'keep-user'])
    expect(state.errors).toEqual([])
    await page.screenshot({ path: `test-results/requirement-overlap-${action === '不保留此方案' ? 'keep' : 'adopt'}-reloaded.png`, fullPage: true })
  })
}

test('an unreviewed requirement overlap candidate remains recoverable after refresh', async ({ page }) => {
  const state = await setup(page)
  state.taskResult = overlapResult()
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible()
  await enter(page)
  await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible()
  expect(await page.evaluate(key => localStorage.getItem(key), preparationStorageKey)).toContain(state.prep!.preparationId)
  expect(state.taskReads).toBe(2)
  expect(state.runs).toHaveLength(1)
  expect(state.saves).toBe(0)
  expect(state.errors).toEqual([])
})

test('a running requirement task resumes after refresh and only clears recovery after review', async ({ page }) => {
  const state = await setup(page)
  state.taskResult = { status: 'running', rules }
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect.poll(() => state.taskReads).toBe(1)
  await enter(page)
  await expect(page.getByRole('heading', { name: '智能排课进行中', exact: true })).toBeVisible()
  await expect.poll(() => state.taskReads).toBeGreaterThanOrEqual(2)
  expect(await page.evaluate(key => localStorage.getItem(key), preparationStorageKey)).toContain(state.prep!.preparationId)
  state.taskResult = overlapResult()
  await expect(page.getByRole('heading', { name: '候选课表仍有重合', exact: true })).toBeVisible()
  await page.getByRole('button', { name: '不保留此方案', exact: true }).click()
  expect(await page.evaluate(key => localStorage.getItem(key), preparationStorageKey)).toBeNull()
  expect(state.runs).toHaveLength(1)
  expect(state.saves).toBe(0)
  expect(state.errors).toEqual([])
})

test('preparation never saves or starts; cancel keeps original input and workbench', async ({ page }) => {
  const state = await setup(page)
  await expect(dialog(page)).toContainText('未说明重要性，默认建议本次优先')
  expect(state.saves).toBe(0); expect(state.runs).toHaveLength(0)
  await dialog(page).getByRole('button', { name: '取消，保留工作台', exact: true }).click()
  await page.getByRole('button', { name: '排课设置', exact: true }).click()
  await expect(page.getByPlaceholder('例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午')).toHaveValue(text)
  expect(state.runs).toHaveLength(0); expect(state.errors).toEqual([])
})

test('class changes require new revision, refresh keeps choice and consumes only snapshot', async ({ page }) => {
  const state = await setup(page); await choosePriority(page, '一般偏好')
  await expect(dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true })).toHaveCount(0)
  await dialog(page).getByRole('button', { name: '校验并更新清单', exact: true }).click()
  await expect(dialog(page)).toContainText('清单版本 2')
  await page.reload(); await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(dialog(page)).toContainText('清单版本 2')
  await expect(dialog(page)).toContainText('按对应常规层执行')
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect(dialog(page)).toBeHidden(); expect(state.runs).toHaveLength(1); expect(state.saves).toBe(0)
  expect(Object.keys(state.runs[0] || {}).sort()).toEqual(['preparationId', 'requestId', 'revision', 'semester'])
  expect(state.runs[0]?.revision).toBe(2); expect(state.errors).toEqual([])
})

test('failed update keeps modified class and disallows old confirmation', async ({ page }) => {
  const state = await setup(page); state.rejectUpdate = true; await choosePriority(page, '必须满足')
  await dialog(page).getByRole('button', { name: '校验并更新清单', exact: true }).click()
  await expect(dialog(page)).toContainText('清单已变化，请重试')
  await expect(dialog(page)).toContainText('不满足则不发布结果')
  expect(state.runs).toHaveLength(0)
  state.rejectUpdate = false; await dialog(page).getByRole('button', { name: '校验并更新清单', exact: true }).click()
  await expect(dialog(page)).toContainText('清单版本 2')
})

test('unresolved scope blocks start and explicit object selection revalidates', async ({ page }) => {
  const state = await setup(page, 'needs-input')
  await expect(dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true })).toBeDisabled()
  await dialog(page).locator('.requirement-fields label').first().locator('.el-select__wrapper').click()
  await page.getByRole('option', { name: '本学期全部参与排课任务', exact: true }).click()
  await dialog(page).getByRole('button', { name: '校验并更新清单', exact: true }).click()
  await expect(dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true })).toBeEnabled()
  expect(state.updates[0]?.[0]?.scopeRef).toBe('ALL')
})

test('parse failure cannot fall through; manual recording remains explicit', async ({ page }) => {
  const state = await setup(page, 'parse-fail')
  await expect(dialog(page)).toContainText('解析失败，输入已保留')
  expect(state.runs).toHaveLength(0); expect(state.saves).toBe(0)
  await dialog(page).getByRole('button', { name: '手工录入规则', exact: true }).click()
  await dialog(page).getByRole('button', { name: '校验手工规则', exact: true }).click()
  await expect(dialog(page)).toContainText('清单版本 1')
  expect(state.prepares[1]?.manualRules?.rules[0]?.evidenceText).toBe(text)
})

test('lost response recovers once; report loads inside diagnosis only on manual expansion, including after refresh', async ({ page }) => {
  const state = await setup(page); state.dropResponse = true
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect(dialog(page)).toBeHidden(); expect(state.runs).toHaveLength(1)
  await expect.poll(() => state.taskReads).toBe(1)
  await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
  await expect(page.getByRole('region', { name: '本次要求满足报告' })).toHaveCount(0)
  await expect(page.getByRole('heading', { name: '本次要求满足情况' })).toHaveCount(0)
  expect(state.reportReads).toBe(0)
  const diagnosis = page.getByRole('button', { name: '实时诊断与冲突面板', exact: true })
  await expect(diagnosis).toHaveAttribute('aria-expanded', 'false')
  await diagnosis.click()
  const report = page.locator('.diagnosis-panel').getByRole('region', { name: '本次要求满足报告' })
  await expect(report).toContainText('本次求解结果')
  await expect(report).toContainText('不符合要求的课节数：0')
  expect(state.reportReads).toBe(1)
  await diagnosis.click()
  await expect(report).toHaveCount(0)
  await page.evaluate(code => sessionStorage.setItem(`schedule-requirements:test:${code}:report`, '101'), semester)
  await page.reload()
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  await expect(page.getByRole('heading', { name: '本次要求满足情况' })).toHaveCount(0)
  await expect(diagnosis).toHaveAttribute('aria-expanded', 'false')
  expect(state.reportReads).toBe(1)
  await diagnosis.click()
  await expect(report).toContainText('已核验当前范围')
  expect(state.reportReads).toBe(2)
  expect(state.runs).toHaveLength(1)
  expect(state.saves).toBe(0); expect(state.errors).toEqual([])
})

test('report error can be refreshed inside diagnosis without starting another task', async ({ page }) => {
  const state = await setup(page)
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
  state.rejectReport = true
  await page.getByRole('button', { name: '实时诊断与冲突面板', exact: true }).click()
  const report = page.locator('.diagnosis-panel').getByRole('region', { name: '本次要求满足报告' })
  await expect(report).toContainText('报告暂时不可用，请重试')
  await expect(report).not.toContainText('本次求解结果')
  state.rejectReport = false
  await report.getByRole('button', { name: '刷新报告状态', exact: true }).click()
  await expect(report).toContainText('本次求解结果')
  await expect(report).not.toContainText('报告暂时不可用')
  expect(state.reportReads).toBe(2)
  expect(state.runs).toHaveLength(1)
  expect(state.errors).toEqual([])
})

test('closing diagnosis invalidates late report responses and reopening shows the latest report', async ({ page }) => {
  const state = await setup(page)
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect(page.locator('.scheduling-overlay')).toHaveCount(0)
  let releaseReport: () => void = () => {}
  state.reportGate = new Promise<void>(resolve => { releaseReport = resolve })
  state.reportMessage = '旧报告响应'
  const diagnosis = page.getByRole('button', { name: '实时诊断与冲突面板', exact: true })
  await diagnosis.click()
  await expect.poll(() => state.reportReads).toBe(1)
  await diagnosis.click()
  await expect(page.getByRole('region', { name: '本次要求满足报告' })).toHaveCount(0)
  state.reportGate = null
  state.reportMessage = '最新报告响应'
  await diagnosis.click()
  const report = page.locator('.diagnosis-panel').getByRole('region', { name: '本次要求满足报告' })
  await expect(report).toContainText('最新报告响应')
  const lateResponse = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/requirements/tasks/101/report'))
  releaseReport()
  await lateResponse
  await expect(report).toContainText('最新报告响应')
  await expect(report).not.toContainText('旧报告响应')
  expect(state.reportReads).toBe(2)
  expect(state.errors).toEqual([])
})

test('start rejection preserves preparation and never marks baseline saved', async ({ page }) => {
  const state = await setup(page); state.rejectRun = true
  await dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true }).click()
  await expect(dialog(page)).toContainText('输入数据已变化，请重新准备')
  expect(state.saves).toBe(0); expect(state.prep?.status).toBe('READY')
})

test('confirmation without randomUUID starts once and reuses its request ID on retry', async ({ page }) => {
  await page.addInitScript(() => Object.defineProperty(crypto, 'randomUUID', { value: undefined, configurable: true }))
  const state = await setup(page); state.rejectRun = true
  const confirm = dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true })
  await confirm.click()
  await expect(dialog(page)).toContainText('输入数据已变化，请重新准备')
  await expect(confirm).toBeEnabled()
  expect(state.runs).toHaveLength(1)
  expect(state.runs[0]?.requestId).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
  state.rejectRun = false
  await confirm.click()
  await expect(dialog(page)).toBeHidden()
  expect(state.runs).toHaveLength(2)
  expect(state.runs[1]?.requestId).toBe(state.runs[0]?.requestId)
  expect(state.errors).toEqual([])
})

test('confirmation storage failure releases controls without sending a start request', async ({ page }) => {
  const state = await setup(page)
  await page.evaluate(() => {
    const original = Storage.prototype.setItem
    Storage.prototype.setItem = function (key, value) {
      if (key.startsWith('schedule-requirements:') && JSON.parse(value).requestId) {
        throw new Error('浏览器存储不可用')
      }
      original.call(this, key, value)
    }
  })
  const confirm = dialog(page).getByRole('button', { name: '确认全部要求并启动', exact: true })
  await confirm.click()
  await expect(dialog(page)).toContainText('浏览器存储不可用')
  await expect(confirm).toBeEnabled()
  await expect(dialog(page).getByRole('button', { name: '取消，保留工作台', exact: true })).toBeEnabled()
  await expect(dialog(page).getByRole('button', { name: '查询准备状态', exact: true })).toBeEnabled()
  expect(state.runs).toHaveLength(0)
  expect(state.errors).toEqual([])
})
