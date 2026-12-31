import process from 'node:process'
import { expect, test } from '@playwright/test'
import type { Locator, Page } from '@playwright/test'
import type { Course, Placement } from '../src/types/domain'
import { fulfillSemesterFixture } from './semester-fixture'

test.use({ headless: true, channel: process.env.ICSS_E2E_BROWSER_CHANNEL })

const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: true, version: 2 }
const courses: Course[] = [
  { id: 1, name: '网络工程', courseCode: 'NET-001', teachingClass: 'NET-01', teacher: '教师甲',
    classGroup: '甲班;乙班', classGroups: ['甲班', '乙班'], duration: 48, weeks: '1-8周', lessonCount: 1,
    semesterCode: '2025-2026-2', semesterName: '2025-2026 学年第二学期', campus: '仓前', location: '原地点101',
    experimental: false, weeklyScheduled: true },
  { id: 2, name: '网络工程', courseCode: 'NET-001', teachingClass: 'NET-01A', teacher: '教师乙',
    classGroup: '甲班;乙班', duration: 48, weeks: '9-16周', lessonCount: 2,
    semesterCode: '2025-2026-2', campus: '下沙', experimental: true, weeklyScheduled: true },
  { id: 3, name: '独立课程', teacher: '', classGroup: '甲班', duration: 32 },
]
const bindings = [{ theoryCourseId: 1, labCourseId: 2, courseName: '网络工程', teachingClass: 'NET-01',
  teacher: '教师甲', classGroup: '甲班;乙班', theoryUnits: 1, labUnits: 2, totalUnits: 3, automatic: true, bound: true }]

async function setup(page: Page, fixtureCourses = courses, initial: Placement[] = []) {
  const writes: string[] = []
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'course-task-detail-test')
    localStorage.setItem('schedule-semester-selection', '2025-2026-2')
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) return route.continue()
    if (route.request().method() !== 'GET') writes.push(`${route.request().method()} ${path}`)
    if (path === '/api/semesters') return fulfillSemesterFixture(route)
    let data: unknown = null
    if (path === '/api/agent/providers') data = { chatChoicesSupported:true }
    if (path === '/api/auth/me') data = { userId: 1, username: 'test', roles: ['USER'] }
    if (path === '/api/courses') data = { records: fixtureCourses, total: fixtureCourses.length, page: 1, pageSize: 1000 }
    if (path === '/api/system/settings') data = rules
    if (path === '/api/schedules') data = { placements: initial, rules }
    if (path === '/api/schedules/theory-lab-bindings') data = { courses: bindings, version: 'detail-fixture' }
    if (path === '/api/schedules/drafts/participation-preview') data = { courses: [], version: 'detail-fixture' }
    await route.fulfill({ json: { code: 0, message: 'success', data } })
  })
  await page.goto('/import')
  await page.getByRole('button', { name: '下一步：智能排课', exact: true }).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy', 'false')
  return { writes, errors }
}

function dialog(page: Page) {
  return page.getByRole('dialog', { name: '教学任务详情', exact: true })
}

async function expectField(scope: Locator, label: string, value: string) {
  const row = scope.getByRole('row').filter({ has: scope.page().getByRole('rowheader', { name: label, exact: true }) })
  await expect(row.getByRole('cell')).toHaveText(value)
}

async function drop(page: Page, courseId: number, period: number, day = 0) {
  const transfer = await page.evaluateHandle(id => {
    const data = new DataTransfer()
    data.setData('payload', JSON.stringify({ courseId: id, placementId: null }))
    return data
  }, courseId)
  await page.locator('.schedule-table tbody > tr').nth(period - 1).locator('td.drop-cell').nth(day)
    .dispatchEvent('drop', { dataTransfer: transfer })
}

test('right click on a bound pool card shows every saved field for each task without writes', async ({ page }) => {
  const state = await setup(page)
  await page.locator('.left .course-card').filter({ hasText: '网络工程' }).click({ button: 'right' })
  const detail = dialog(page)
  await expect(detail).toBeVisible()
  const theory = detail.getByRole('region', { name: '理论教学任务', exact: true })
  const lab = detail.getByRole('region', { name: '实验/实践教学任务', exact: true })
  const values = {
    课程名称: '网络工程', 课程代码: 'NET-001', 教学班: 'NET-01', 教学班组成: '甲班；乙班',
    教师姓名: '教师甲', 学期名称: '2025-2026 学年第二学期', 学期代码: '2025-2026-2',
    总学时: '48 学时', 上课周次: '1-8周', 单次节数: '1 节', 校区: '仓前',
    课程类型: '理论课',
  }
  await expect(theory.getByRole('row')).toHaveCount(12)
  await expect(lab.getByRole('row')).toHaveCount(12)
  await expect(detail.getByRole('rowheader', { name: '地点', exact: true })).toHaveCount(0)
  await expect(detail.getByRole('rowheader', { name: '是否参与周课表排课', exact: true })).toHaveCount(0)
  await expect(detail).not.toContainText('原地点101')
  for (const [label, value] of Object.entries(values)) await expectField(theory, label, value)
  await expectField(lab, '教学班', 'NET-01A')
  await expectField(lab, '教师姓名', '教师乙')
  await expectField(lab, '上课周次', '9-16周')
  await expectField(lab, '单次节数', '2 节')
  await expectField(lab, '校区', '下沙')
  await expectField(lab, '课程类型', '实验/实践课')
  await expect(detail.getByRole('textbox')).toHaveCount(0)
  await expect(detail.getByRole('button', { name: '保存', exact: false })).toHaveCount(0)
  await detail.getByRole('button', { name: '关闭', exact: true }).click()
  await expect(detail).toBeHidden()
  await page.getByRole('button', { name: '上一步：导入数据', exact: true }).click()
  await expect(page).toHaveURL(/\/import$/u)
  expect(state.writes).toEqual([])
  expect(state.errors).toEqual([])
})

test('asking about an individual lab task carries its exact position and allows a change of class', async ({ page }) => {
  const { errors } = await setup(page, courses, [{ id:7, courseId:2, className:'甲班', day:'周一', startUnit:3, span:2 }])
  await page.locator('.placed').filter({ hasText:'网络工程' }).click({ button:'right' })
  await dialog(page).getByRole('button', { name:'问助手' }).click()
  await expect(page.locator('.assistant-footer')).toContainText('甲班 · 网络工程 · 实验/实践 · 周一 第3–4节')
  const prompts: Array<Record<string, unknown>> = []
  await page.route('**/api/agent/chat', async route => {
    prompts.push(route.request().postDataJSON().inputs.page_focus)
    await route.fulfill({json:{code:0,data:{answer:'已读取当前班级。',provider:'langchain',model:'deepseek-v4-flash'}}})
  })
  for (const question of ['这门能挪到白天吗？','我想看乙班']) {
    await page.locator('.assistant-footer textarea').fill(question)
    await page.getByRole('button',{name:'发送',exact:true}).click()
    await expect(page.locator('.assistant-msg.bot').last()).toContainText('已读取')
  }
  expect(prompts[0]).toMatchObject({className:'甲班',courseId:2,startUnit:3,span:2})
  expect(prompts[1]).toEqual({semester:'2025-2026-2',className:'乙班'})
  expect(errors).toEqual([])
})

test('a schedule update drops the old occurrence but preserves the selected course for the next message', async ({ page }) => {
  const placements: Placement[] = [{ id: 7, courseId: 2, className: '甲班', day: '周一', startUnit: 3, span: 2 }]
  const { errors } = await setup(page, courses, placements)
  await page.locator('.placed').filter({ hasText: '网络工程' }).click({ button: 'right' })
  await dialog(page).getByRole('button', { name: '问助手', exact: true }).click()
  const label = page.locator('.assistant-footer .el-tag')
  await expect(label).toContainText('周一 第3–4节')
  await page.evaluate(() => window.dispatchEvent(new CustomEvent('agent-schedule-updated', {
    detail: { semester: '2025-2026-1' },
  })))
  await expect(label).toContainText('周一 第3–4节')

  placements[0] = { ...placements[0]!, day: '周二', startUnit: 5 }
  await page.evaluate(() => window.dispatchEvent(new CustomEvent('agent-schedule-updated', {
    detail: { semester: '2025-2026-2' },
  })))
  await expect(page.locator('.placed').filter({ hasText: '网络工程' })).toContainText('第 5–6 节')
  await expect(label).toHaveText('甲班 · 网络工程 · 实验/实践')
  const focuses: unknown[] = []
  await page.route('**/api/agent/chat', async route => {
    focuses.push(route.request().postDataJSON().inputs.page_focus)
    await route.fulfill({ json: { code: 0, data: { answer: '不客气。', provider: 'fixture' } } })
  })
  await page.locator('.assistant-footer textarea').fill('谢谢')
  await page.getByRole('button', { name: '发送', exact: true }).click()
  await expect(page.locator('.assistant-msg.bot').last()).toContainText('不客气。')
  expect(focuses).toEqual([{ semester: '2025-2026-2', className: '甲班', courseId: 2,
    courseName: '网络工程', kind: '实验/实践' }])
  expect(errors).toEqual([])
})

test('selecting bound pending tasks counts both and preserves the selection during filtering', async ({ page }) => {
  await setup(page)
  await page.locator('.sidebar-toggle-edge').click()
  const task = (id: number, name: string, partnerId?: number) => ({ id,name,kind:'理论',
    teacher:'李老师',teachingClass:'101',partnerId })
  const choice = {kind:'pool',batch:'test-batch',limit:3,tasks:[task(1,'物理',2),{ ...task(2,'物理',1),kind:'实验/实践',teachingClass:'101A' },task(3,'力学'),task(4,'数学')]}
  const selections: unknown[] = []
  await page.route('**/api/agent/chat', async route => {
    const selection = route.request().postDataJSON().inputs.choice
    if (selection) selections.push(selection)
    await route.fulfill({json:{code:0,data:{answer:selection ? '已提交' : '选择待排任务',provider:'langchain',choice:selection ? null : choice}}})
  })
  await page.locator('.assistant-footer textarea').fill('先补三门')
  await page.getByRole('button',{name:'发送',exact:true}).click()
  const picker = page.locator('.pool-choice')
  await picker.getByRole('checkbox',{name:/物理/u}).check()
  await expect(picker).toContainText('已选 2/3')
  await picker.getByRole('textbox').fill('力学')
  await picker.getByRole('checkbox',{name:/力学/u}).check()
  await picker.getByRole('textbox').fill('')
  await expect(picker.getByRole('checkbox',{name:/数学/u})).toBeDisabled()
  await picker.getByRole('button',{name:/生成方案/u}).click()
  await expect(page.locator('.assistant-msg.bot').last()).toContainText('已提交')
  expect(selections).toEqual([{kind:'pool',batch:'test-batch',ids:[1,2,3]}])
  await page.reload()
  await expect(picker).toBeVisible()
})

test('missing saved values stay empty and keyboard opening, Escape and reopening select the correct task', async ({ page }) => {
  const state = await setup(page)
  const card = page.locator('.left .course-card').filter({ hasText: '独立课程' })
  await card.focus()
  await card.press('Shift+F10')
  await expect(dialog(page)).toBeVisible()
  for (const label of ['课程代码', '教学班', '教师姓名', '上课周次', '单次节数', '校区', '课程类型']) {
    await expectField(dialog(page), label, '—')
  }
  await expectField(dialog(page), '学期代码', '2025-2026-2')
  await expectField(dialog(page), '学期名称', '2025-2026 学年第二学期')
  await page.keyboard.press('Tab')
  expect(await dialog(page).evaluate(element => element.contains(document.activeElement))).toBe(true)
  await page.keyboard.press('Escape')
  await expect(dialog(page)).toBeHidden()
  await expect(card).toBeFocused()
  await page.locator('.left .course-card').filter({ hasText: '网络工程' }).click({ button: 'right' })
  await expect(dialog(page).getByRole('table')).toHaveCount(2)
  await expect(dialog(page)).not.toContainText('独立课程')
  expect(state.writes).toEqual([])
  expect(state.errors).toEqual([])
})

test('placed cards show their own task, preserve positions during viewing and still return to the pool on double click', async ({ page }) => {
  const state = await setup(page)
  await drop(page, 1, 1)
  const theory = page.locator('.middle .placed').filter({ hasText: '理论课' })
  const lab = page.locator('.middle .placed.experimental-card')
  await expect(theory).toContainText('第 1–1 节')
  await expect(lab).toContainText('第 2–3 节')
  await lab.click({ button: 'right' })
  await expect(dialog(page).getByRole('table')).toHaveCount(1)
  await expectField(dialog(page), '教学班', 'NET-01A')
  await expectField(dialog(page), '上课周次', '9-16周')
  await page.keyboard.press('Control+z')
  await expect(page.locator('.middle .placed')).toHaveCount(2)
  await page.keyboard.press('Escape')
  await theory.click({ button: 'right' })
  await expectField(dialog(page), '教学班', 'NET-01')
  await expectField(dialog(page), '单次节数', '1 节')
  await dialog(page).getByRole('button', { name: '关闭', exact: true }).click()
  await expect(theory).toContainText('第 1–1 节')
  await expect(lab).toContainText('第 2–3 节')
  await lab.dblclick()
  await expect(page.locator('.middle .placed')).toHaveCount(0)
  await expect(page.locator('.left .course-card').filter({ hasText: '网络工程' })).toHaveCount(1)
  expect(state.writes).toEqual([])
  expect(state.errors).toEqual([])
})

test('manually separated placed cards still query only the clicked task', async ({ page }) => {
  const state = await setup(page, courses, [
    { id: 1, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 1 },
    { id: 2, courseId: 2, className: '甲班', day: '周三', startUnit: 5, span: 2 },
  ])
  await page.locator('.middle .placed.experimental-card').click({ button: 'right' })
  await expect(dialog(page).getByRole('table')).toHaveCount(1)
  await expectField(dialog(page), '教学班', 'NET-01A')
  await page.keyboard.press('Escape')
  await expect(page.locator('.middle .placed').filter({ hasText: '理论课' })).toContainText('第 1–1 节')
  await expect(page.locator('.middle .placed.experimental-card')).toContainText('第 5–6 节')
  expect(state.writes).toEqual([])
  expect(state.errors).toEqual([])
})

for (const viewport of [{ width: 1440, height: 1000 }, { width: 1280, height: 720 }, { width: 1024, height: 600 }]) {
  test(`long task contents stay inside a full viewport modal with one scroll area at ${viewport.width}x${viewport.height}`, async ({ page }) => {
    await page.setViewportSize(viewport)
    const longCourses = courses.map(course => ({ ...course, classGroups: ['甲班', '乙班', ...Array.from({ length: 14 }, (_, i) => `合班${i}教学任务完整班级名称`)] }))
    const state = await setup(page, longCourses)
    await page.locator('.left .course-card').filter({ hasText: '网络工程' }).click({ button: 'right' })
    const detail = dialog(page)
    await expect(detail).toBeVisible()
    await expect(page.locator('.course-task-detail-overlay .el-overlay-dialog')).toHaveCSS('transform', 'none')
    await expect(page.locator('.app-main')).toHaveCSS('overflow-y', 'hidden')
    const bounds = await detail.boundingBox()
    expect(bounds!.x).toBeGreaterThanOrEqual(0)
    expect(bounds!.y).toBeGreaterThanOrEqual(0)
    expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(viewport.width)
    expect(bounds!.y + bounds!.height).toBeLessThanOrEqual(viewport.height)
    const overlay = await page.locator('.course-task-detail-overlay').boundingBox()
    expect(overlay).toEqual({ x: 0, y: 0, ...viewport })
    const layout = await detail.evaluate(element => {
      const scrollAreas = [element, ...element.querySelectorAll('*')].filter(node =>
        /auto|scroll/u.test(getComputedStyle(node).overflowY) && node.scrollHeight > node.clientHeight + 1)
      return { scrollAreas: scrollAreas.map(node => node.className), overflowX: element.scrollWidth > element.clientWidth + 1 }
    })
    expect(layout.scrollAreas).toEqual(['el-dialog__body'])
    expect(layout.overflowX).toBe(false)
    await expectField(detail.getByRole('region', { name: '理论教学任务', exact: true }), '教学班组成', longCourses[0]!.classGroups.join('；'))
    await page.screenshot({ path: `test-results/course-task-detail-${viewport.width}.png`, animations: 'disabled' })
    await detail.locator('.el-dialog__body').evaluate(element => { element.scrollTop = element.scrollHeight })
    await expect(detail.getByRole('button', { name: '关闭', exact: true })).toBeInViewport()
    await page.keyboard.press('Escape')
    await expect(detail).toBeHidden()
    await expect(page.locator('.app-main')).toHaveCSS('overflow-y', 'auto')
    expect(state.writes).toEqual([])
    expect(state.errors).toEqual([])
  })
}
