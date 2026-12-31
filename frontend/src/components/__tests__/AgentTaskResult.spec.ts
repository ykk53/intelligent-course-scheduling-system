import { expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import type { AgentTask, Artifact } from '@/api/services/task.service'
import { taskQuestion } from '@/utils/taskQuestion'
import AgentTaskResult from '../AgentTaskResult.vue'

const task: AgentTask = {
  id: 'demo',
  revision: 2,
  goal: '试排',
  semesterCode: '2026-2027-2',
  runId: 'test',
  state: 'WAITING_APPROVAL',
  kind: 'TRIAL',
  mode: 'AUTO',
  stage: 'APPROVE',
  className: '',
  locks: [],
  applied: false,
  undo: false,
  summary: '',
  checkpoints: [
    { revision: 1, parent: null, goal: '旧版', candidate: true, summary: '', baseline: 'base' },
  ],
}
const metrics = {
  dailyLoads: { 甲: [2, 2, 0, 0, 0] },
  maximumDailyLoad: { 甲: 2 },
  balance: 8,
  gaps: 0,
  eveningUnits: 0,
  totalUnits: 4,
  taskCount: 2,
}
function artifact(revision: number, baseline = 'base'): Artifact {
  return {
    revision,
    baseline,
    scoreVersion: 13,
    elapsedMillis: 200,
    missingTeachers: 0,
    overlap: { units: 0, acceptedPublicUnits: 0, truncated: false, details: [] },
    names: { 1: '星图学', 2: '测量' },
    report: [],
    policy: {
      version: 3,
      periods: 12,
      facts: ['允许班级重合', '禁止跨时段连排'],
      courses: {
        1: {
          teacher: '张甲',
          weeks: '1-16',
          protection: '未锁定',
          checks: ['周四禁排 · 未满足 0 / 2 节'],
        },
      },
    },
    candidates: [
      {
        id: 'sample',
        label: '完整试排',
        hash: 'sample',
        placements: [
          {
            courseId: 1,
            className: '甲',
            day: revision === 1 ? '周三' : '周一',
            startUnit: 1,
            span: 2,
          },
          { courseId: 2, className: '甲', day: '周二', startUnit: 1, span: 2 },
        ],
        optimizationChanges: [],
        formalChanges: [],
        actualSynchronization: [],
        publishedSynchronization: [],
        workbenchChanges: [],
        before: metrics,
        after: metrics,
        moved: 0,
        inserted: 0,
        includedCourseIds: [],
        remainingCourseIds: [],
        affectedClasses: [],
        affectedTeachers: [],
        score: '',
        validation: '通过',
      },
    ],
  }
}
function show(editable = true, base = 'base') {
  return mount(AgentTaskResult, {
    props: { task, artifact: artifact(2), other: artifact(1, base), busy: false, editable },
    global: { plugins: [ElementPlus] },
  })
}
it('shows course evidence and separates swap simulation from a new revision', async () => {
  const view = show()
  const button = (title: string) => view.findAll('button').find((b) => b.text().includes(title))!
  await button('星图学').trigger('click')
  expect(view.text()).toContain('张甲')
  expect(view.text()).toContain('周四禁排')
  await view.get('[aria-label="移动或交换"]').setValue('2')
  await button('模拟交换').trigger('click')
  expect(view.emitted('question')?.[0]).toEqual([
    { action: 'QUESTION', courseId: 1, swapCourseId: 2 },
  ])
  expect(view.emitted('variant')).toBeUndefined()
  await button('核验并另存候选').trigger('click')
  expect(view.emitted('variant')?.[0]).toEqual([
    { action: 'VARIANT', courseId: 1, swapCourseId: 2 },
  ])
})
it('sends only historical course references and clears selections on comparison change', async () => {
  const view = show()
  await view.get('input[type="checkbox"]').setValue(true)
  await view
    .findAll('button')
    .find((b) => b.text() === '核验并组合候选')!
    .trigger('click')
  expect(view.emitted('variant')?.[0]).toEqual([
    { action: 'VARIANT', checkpointId: 1, sourceCourseIds: [1] },
  ])
  await view.setProps({ other: artifact(3) })
  expect(view.text()).not.toContain('核验并组合候选')
})
it('prevents merging across different baselines or inactive previews', () => {
  expect(show(true, 'another').find('input[type="checkbox"]').exists()).toBe(false)
  expect(show(false).find('input[type="checkbox"]').exists()).toBe(false)
})
it('searches the frozen rule text without changing the candidate', async () => {
  const view = show()
  await view.get('input[placeholder*="查找规则"]').setValue('重合')
  expect(view.text()).toContain('允许班级重合')
  expect(view.text()).not.toContain('禁止跨时段连排')
  expect(view.emitted('variant')).toBeUndefined()
})

it('counts a shared block only once for its teacher', () => {
  const data = artifact(2)
  const first = data.candidates[0]!.placements[0]!
  data.candidates[0]!.placements.push({ ...first, className: '乙' })
  const view = mount(AgentTaskResult, {
    props: { task, artifact: data, busy: false },
    global: { plugins: [ElementPlus] },
  })
  const row = view.findAll('tr').find((tr) => tr.text().includes('张甲'))!
  expect(row.findAll('td').map((td) => td.text())).toEqual(['张甲', '2', '0', '0', '0', '0', '2'])
})

it('grounds questions in one revision and corrects a false premise', () => {
  const result = taskQuestion('为什么星图学排在周五下午？', artifact(2))
  expect(result).toMatchObject({ answer: expect.stringContaining('实际排在周一第1–2节') })
  expect(result).toMatchObject({ answer: expect.stringContaining('未满足 0 / 2 节') })
})
it('only generates read-only simulations from conversational moves and swaps', () => {
  expect(taskQuestion('如果把星图学换到周三第3节会怎样？', artifact(2))).toEqual({
    simulation: { action: 'QUESTION', courseId: 1, day: 3, period: 3 },
  })
  expect(taskQuestion('模拟把 #1 和 #2 交换位置', artifact(2))).toEqual({
    simulation: { action: 'QUESTION', courseId: 1, swapCourseId: 2 },
  })
  expect(taskQuestion('确认并正式发布', artifact(2))).toBeUndefined()
  expect(taskQuestion('模拟把 #300 调到周二第1节', artifact(2))).toHaveProperty('answer')
  expect(taskQuestion('模拟把 #1 调到周二第15节', artifact(2))).toHaveProperty('answer')
})
it('clarifies duplicate courses and keeps explicit identifiers compatible', () => {
  const data = artifact(2)
  data.names[2] = '星图学'
  expect(taskQuestion('模拟把星图学移到周一第2节', data)).toMatchObject({
    answer: expect.stringContaining('同名课程'),
  })
  expect(taskQuestion('模拟把#2移到周一第2节', data)).toHaveProperty('simulation.courseId', 2)
})

it('shows only verified gaps and both adjacent protections, and opens the class', async () => {
  const data = artifact(2)
  const candidate = data.candidates[0]!
  data.policy!.facts.push('上午 5 节，下午 4 节，晚上 3 节')
  data.policy!.courses[2] = { teacher: '赵乙', weeks: '1-16', protection: '公共课固定', checks: [] }
  candidate.after = {
    ...metrics,
    gaps: 1,
    dailyLoads: { 甲: [0, 0, 0, 0, 0], 乙: [4, 0, 0, 0, 0] },
  }
  candidate.placements = [
    { courseId: 1, className: '乙', day: '周一', startUnit: 1, span: 2 },
    { courseId: 2, className: '乙', day: '周一', startUnit: 4, span: 2 },
  ]
  const view = mount(AgentTaskResult, {
    props: { task, artifact: data, busy: false },
    global: { plugins: [ElementPlus] },
  })
  expect(view.text()).toContain('乙 · 周一第 3 节')
  expect(view.text()).toContain('星图学 · 未锁定')
  expect(view.text()).toContain('测量 · 公共课固定')
  await view
    .findAll('button')
    .find((b) => b.text() === '查看该班课表')!
    .trigger('click')
  expect((view.get('select[aria-label="查看班级"]').element as HTMLSelectElement).value).toBe('乙')
  view.unmount()
})

it('同名课可以说老师、班级或原上课时间，旧版的追问不会影响新版', () => {
  const data = artifact(2)
  data.names[2] = '星图学'
  const ask = taskQuestion('把星图学调到周三第三节可以吗？', data)
  if (!ask || !('answer' in ask) || !ask.clarification) throw Error('没有追问')
  expect(ask.answer).not.toContain('编号')
  for (const [reply, id] of [
    ['是张甲老师那门', 1],
    ['星期二第一节那门', 2],
  ] as const)
    expect(taskQuestion(reply, data, ask.clarification)).toEqual({
      simulation: { action: 'QUESTION', courseId: id, day: 3, period: 3 },
    })
  expect(taskQuestion('甲', data, ask.clarification)).toHaveProperty('clarification')
  expect(taskQuestion('张甲老师', artifact(3), ask.clarification)).toBeUndefined()
  expect(taskQuestion('改去查课表', data, ask.clarification)).toBeUndefined()
  expect(taskQuestion('张甲老师的星图学挪到周三第十一节可以吗', data)).toHaveProperty(
    'simulation.period',
    11,
  )
})

it('多轮追问保留之前核对过的时段，班级相同也不会串课', () => {
  const data = artifact(2)
  data.names[2] = '星图学'
  data.names[3] = '星图学'
  const rows = data.candidates[0]!.placements
  rows.push({ ...rows[0]!, courseId: 3, className: '乙' })
  const first = taskQuestion('如果把星图学换到周三第三节可以吗', data)
  if (!first || !('answer' in first)) throw Error('缺少课程追问')
  const time = taskQuestion('周一那门', data, first.clarification)
  if (!time || !('answer' in time)) throw Error('缺少班级追问')
  expect(time.clarification?.choices).toEqual([1, 3])
  expect(taskQuestion('甲', data, time.clarification)).toHaveProperty('simulation.courseId', 1)
})

it('同一个班相同时段的同名课按起止周追问，不猜测周次', () => {
  const data = artifact(2)
  data.names[2] = '星图学'
  const rows = data.candidates[0]!.placements
  rows[1]!.day = rows[0]!.day
  const courses = data.policy!.courses
  courses[1]!.weeks = '1-8周'
  courses[2] = { ...courses[1]!, weeks: '9-16周' }
  const first = taskQuestion('把星图学调到周三第三节可以吗', data)
  if (!first || !('answer' in first)) throw Error('没有请求澄清')
  const again = taskQuestion('星期一那门', data, first.clarification)
  if (!again || !('answer' in again)) throw Error('没有核实周次')
  expect(again.answer).toContain('9-16周')
  expect(taskQuestion('第 9 到 16 周那门', data, again.clarification)).toHaveProperty(
    'simulation.courseId',
    2,
  )
  expect(taskQuestion('第1到16周', data, again.clarification)).toBeUndefined()
})
