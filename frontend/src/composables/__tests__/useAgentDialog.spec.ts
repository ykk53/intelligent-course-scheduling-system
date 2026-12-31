import { effectScope, ref } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { useAgentDialog } from '../useAgentDialog'
import { dialogInbox } from '../dialogInbox'
const planner = vi.hoisted(() => ({ plan: vi.fn(), load: vi.fn(), save: vi.fn() }))
vi.mock('@/api/services/dialog.service', () => ({ dialogApi: planner }))
import { explicitWrite, agree, choiceReply, consent, findTopics } from '@/utils/agentReplies'
import { routeGoal } from '@/utils/dialogIntent'
import type { useAgentConversation } from '../useAgentConversation'
import type { ConversationMessage } from '@/types/agentConversation'

const taskApi = vi.hoisted(() => ({
  tools: vi.fn(),
  create: vi.fn(),
  get: vi.fn(),
  command: vi.fn(),
}))
const ops = vi.hoisted(() => ({
  tools: vi.fn(),
  targets: vi.fn(),
  get: vi.fn(),
  plan: vi.fn(),
  preview: vi.fn(),
  decide: vi.fn(),
  byRequest: vi.fn(),
}))
vi.mock('@/api/services/operation.service', () => ({ operationApi: ops }))
vi.mock('@/api/services/task.service', () => ({ taskApi }))
vi.mock('element-plus', () => ({ ElMessage: { info: vi.fn(), warning: vi.fn() } }))
const semester = '2026-2027-1'
const tool = {
  action: 'TEACHER_CREATE',
  label: '新增教师',
  fields: ['name', 'title', 'number'],
  scope: '全系统',
}
const preview = {
  action: tool.action,
  id: 'p',
  status: 'PENDING',
  semesterCode: semester,
  preview: { after: { name: '张三' } },
}
const active = { goal: '试排', id: 'task', semesterCode: semester, revision: 1, state: 'RUNNING' }
const scopes: ReturnType<typeof effectScope>[] = []
function setup() {
  const env = ref({ username: 'demo', semester, dirty: false, blocked: false })
  const isChatOpen = ref(true)
  const messages = ref<ConversationMessage[]>([])
  const chatSessionId = ref('session')
  const chat = {
    isChatOpen,
    chatSessionId,
    messages,
    chatBusy: ref(false),
    chatDraft: ref(''),
    storageWarning: ref(''),
    atBottom: ref(true),
    addMessage(role: string, content: string) {
      messages.value.push({
        id: String(messages.value.length),
        role,
        content,
      } as ConversationMessage)
      return messages.value[messages.value.length - 1]!
    },
    scrollToLatest: vi.fn(),
    ensureChatSession: vi.fn(),
    isolate() {
      chatSessionId.value = 'new'
    },
  }
  const scope = effectScope()
  scopes.push(scope)
  const dialog = scope.run(() =>
    useAgentDialog(chat as unknown as ReturnType<typeof useAgentConversation>, () => env.value),
  )!
  const send = async (text: string) => {
    const handled = dialog.submit(text)
    await flushPromises()
    return handled
  }
  return { dialog, chat, send, env, scope }
}
beforeEach(() => {
  sessionStorage.clear()
  vi.resetAllMocks()
  planner.load.mockResolvedValue({ semester, version: 0, items: [] })
  planner.save.mockImplementation(async (input) => ({ ...input, version: input.version + 1 }))
  taskApi.tools.mockResolvedValue({ enabled: true, write: true, trial: true })
  ops.tools.mockResolvedValue([
    tool,
    { action: 'IMPORT', label: '导入教学任务', fields: [] },
    { action: 'COURSE_DELETE', label: '删除课程', fields: ['id'] },
  ])
  ops.preview.mockResolvedValue(preview)
  ops.get.mockResolvedValue(preview)
  ops.decide.mockResolvedValue({ ...preview, status: 'APPLIED' })
})
afterEach(() => scopes.splice(0).forEach((s) => s.stop()))
describe('对话任务', () => {
  it('只追问缺少的信息，保存需要当前预览和明确同意', async () => {
    const { dialog, send } = setup()
    await send('新增教师')
    expect(dialog.current.value?.missing).toBe('name')
    await send('他叫张三')
    expect(ops.preview).toHaveBeenCalledWith(
      semester,
      expect.any(String),
      tool.action,
      { name: '张三' },
      undefined,
    )
    expect(ops.decide).not.toHaveBeenCalled()
    await send('好的，就按这个保存吧')
    expect(ops.decide).toHaveBeenCalledWith(preview, true, '', undefined, '好的，就按这个保存吧')
    expect(dialog.current.value?.finished).toBe(true)
  })
  it('改问别的事后只有用户重新同意才载入原先的预览，恢复本身不写入', async () => {
    const { dialog, send, chat } = setup()
    await send('新增教师')
    await send('张三')
    expect(await send('你好')).toBe(false)
    chat.isChatOpen.value = false
    chat.isChatOpen.value = true
    expect(dialog.resumePrompt.value).toContain('张三')
    expect(ops.get).not.toHaveBeenCalled()
    await send('是的，继续吧')
    expect(ops.get).toHaveBeenCalledWith('p')
    expect(ops.decide).not.toHaveBeenCalled()
    await send('先别保存')
    expect(ops.decide).toHaveBeenCalledWith(preview, false, '')
  })
  it('刷新后按用户说的内容找回任务，再确认，不重放输入', async () => {
    const before = setup()
    await before.send('新增教师')
    await before.send('导入教学任务')
    before.scope.stop()
    const { dialog, send } = setup()
    expect(dialog.resumePrompt.value).toContain('导入教学任务')
    await send('好')
    expect(dialog.current.value).toBeUndefined()
    await send('接着刚才登记老师的事')
    expect(dialog.resumePrompt.value).toContain('新增教师')
    expect(dialog.resumePrompt.value).not.toContain('导入')
    expect(dialog.current.value).toBeUndefined()
    await send('没错')
    expect(dialog.current.value?.missing).toBe('name')
    expect(ops.preview).not.toHaveBeenCalled()
  })
  it('已经切换到另一件事后忽略迟到的工具结果', async () => {
    let resolve!: (value: unknown) => void
    ops.plan.mockReturnValue(new Promise((r) => (resolve = r)))
    const { dialog, send } = setup()
    await send('新增教师张三')
    await send('导入教学任务')
    resolve({ action: tool.action, fields: { name: '张三' } })
    await flushPromises()
    expect(dialog.current.value?.missing).toBe('file')
    expect(ops.preview).not.toHaveBeenCalled()
  })
  it('学期和账号不能互相恢复，用户拒绝则不启动', async () => {
    const { dialog, env, send } = setup()
    await send('新增教师')
    env.value.semester = 'other'
    expect(dialog.holds.value).toHaveLength(0)
    env.value.semester = semester
    expect(dialog.resumePrompt.value).toContain('新增教师')
    await send('先不用了')
    expect(dialog.current.value).toBeUndefined()
    env.value.username = 'other'
    expect(dialog.holds.value).toHaveLength(0)
    expect(ops.preview).not.toHaveBeenCalled()
  })
  it('同名课程必须进一步问清楚，保留用户给的教师信息', async () => {
    const { dialog, send } = setup()
    ops.targets.mockResolvedValue([
      { id: 15, name: '高数 · 李明 · 一班' },
      { id: 25, name: '高数 · 张三 · 二班' },
    ])
    ops.preview.mockResolvedValue({ ...preview, action: 'COURSE_DELETE' })
    await send('删除课程')
    await send('高数')
    expect(dialog.current.value?.question).toContain('几条记录')
    expect(ops.preview).not.toHaveBeenCalled()
    await send('李老师的')
    expect(ops.preview).toHaveBeenCalledWith(
      semester,
      expect.any(String),
      'COURSE_DELETE',
      { id: '15' },
      undefined,
    )
    expect(ops.decide).not.toHaveBeenCalled()
  })
  it('历史预览恢复后不会因为一句拒绝写入', async () => {
    const { chat, send } = setup()
    await send('新增教师')
    await send('张三')
    chat.isChatOpen.value = false
    chat.isChatOpen.value = true
    await send('不用了')
    expect(ops.get).not.toHaveBeenCalled()
    expect(ops.decide).not.toHaveBeenCalled()
  })
  it('改意图时请求暂停，不把新要求传给正在试排的任务', async () => {
    taskApi.create.mockResolvedValue(active)
    taskApi.get.mockResolvedValue({ task: active, events: [] })
    taskApi.command.mockResolvedValue({ ...active, state: 'PAUSED' })
    const { send } = setup()
    await send('帮我自动排课')
    await send('新增教师')
    expect(taskApi.command).toHaveBeenCalledWith(active, 'control', expect.any(String), {
      action: 'PAUSE',
    })
    expect(taskApi.create).toHaveBeenCalledTimes(1)
  })
  it('组合请求自动安排步骤，在变更处等待用户同意，之后继续核对', async () => {
    const gate = { action: tool.action, goal: '新增教师', requestId: 'gate' }
    const task = { ...active, state: 'NEEDS_INPUT', flow: { steps: [], results: [], gate } }
    taskApi.create.mockResolvedValue(task)
    taskApi.get
      .mockResolvedValueOnce({ task, events: [] })
      .mockResolvedValue({ task: { ...active, state: 'COMPLETED' }, events: [] })
    taskApi.command.mockResolvedValue(active)
    ops.byRequest.mockResolvedValue(null)
    const { dialog, send } = setup()
    await send('先新增教师，然后试排')
    expect(taskApi.create).toHaveBeenCalledWith(
      expect.objectContaining({ kind: 'TRIAL', mode: 'AUTO' }),
    )
    await send('张三')
    expect(ops.preview).toHaveBeenCalledWith(
      semester,
      'gate',
      tool.action,
      { name: '张三' },
      undefined,
    )
    expect(taskApi.command).not.toHaveBeenCalled()
    await send('可以，保存吧')
    expect(taskApi.command).toHaveBeenCalledWith(task, 'control', expect.any(String), {
      action: 'RESUME',
    })
    expect(dialog.current.value?.finished).toBe(true)
  })
  it('用户修改预览时先撤销旧预览，重新核对，不能自动提交', async () => {
    const { send } = setup()
    await send('新增教师')
    await send('张三')
    await send('姓名改成李四')
    expect(ops.decide).toHaveBeenCalledTimes(1)
    expect(ops.decide).toHaveBeenCalledWith(preview, false, '')
    expect(ops.preview.mock.calls[1]?.[3]).toEqual({ name: '李四' })
    expect(ops.preview.mock.calls[1]?.[1]).not.toEqual(ops.preview.mock.calls[0]?.[1])
  })
  it('普通问答中的澄清也需要重新确认', async () => {
    const { dialog, chat, send } = setup()
    chat.addMessage('user', '帮我看看这门课')
    chat.addMessage('assistant', '哪个班？').runtimeStatus = 'clarify'
    chat.isChatOpen.value = false
    chat.isChatOpen.value = true
    expect(chat.chatSessionId.value).not.toBe('session')
    expect(dialog.resumePrompt.value).toContain('帮我看看这门课')
    await send('继续吧')
    expect(chat.chatSessionId.value).toBe('session')
    expect(chat.messages.value[chat.messages.value.length - 1]?.content).toBe('哪个班？')
  })
})
describe('自然表达', () => {
  it('同类事项不能按顺序猜选，名字可以区分', () => {
    const list = ['张三', '李四'].map((name) => ({ goal: '新增教师', fields: { name } }))
    expect(findTopics(list, '继续登记老师')).toHaveLength(2)
    expect(findTopics(list, '刚才李四那件事')).toEqual([list[1]])
    expect(agree('没错')).toBe(true)
    for (const word of [
      '继续',
      '先别保存',
      '再考虑一下',
      '好了吗？',
      '如果保存会怎么样',
      '对，先查一下课表',
    ])
      expect(consent(word)).toBe(false)
  })
  it('按时间和课程名选择，缺少限定条件继续追问', () => {
    const slots = {
      kind: 'slots' as const,
      summary: '',
      batch: 'b',
      options: [3, 5].map((start) => ({
        index: start,
        moves: [{ kind: '理论', targetDay: 3, start, originDay: '周一', span: 2 }],
      })),
    }
    expect(typeof choiceReply(slots, '周三吧')).toBe('string')
    expect(choiceReply(slots, '第三节', '我选周三')).toEqual({
      kind: 'slots',
      batch: 'b',
      index: 3,
    })
    expect(choiceReply(slots, '周三第三节吧')).toEqual({ kind: 'slots', batch: 'b', index: 3 })
    const pool = {
      kind: 'pool' as const,
      batch: 'p',
      limit: 3,
      tasks: ['李明', '张三'].map((teacher, id) => ({
        name: '高数',
        kind: '理论',
        id,
        teacher,
        teachingClass: '',
      })),
    }
    expect(typeof choiceReply(pool, '补上高数')).toBe('string')
    expect(choiceReply(pool, '张老师的', '先补上高数')).toEqual({
      kind: 'pool',
      batch: 'p',
      ids: [1],
    })
    expect(choiceReply(pool, '张三老师的高数')).toEqual({ kind: 'pool', batch: 'p', ids: [1] })
  })
  it('咨询和否定不触发变更', () => {
    expect(routeGoal('如何导入教学任务')).toBe('chat')
    expect(routeGoal('不要删除课程')).toBe('chat')
    expect(routeGoal('帮我统计不参排的任务')).toBe('report')
    expect(routeGoal('帮我导入')).toBe('operation')
  })
})

describe('对话调度和授权', () => {
  it('换话题时丢弃迟到的计划，不能擅自试排', async () => {
    const { dialog } = setup()
    let finish!: (r: unknown) => void
    planner.plan
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finish = resolve
        }),
      )
      .mockResolvedValueOnce({ route: 'clarify', reply: '查哪个班？' })
    const before = dialog.dispatch('把这个学期的课排一下')
    await dialog.dispatch('先看看课表')
    finish({ route: 'trial', goal: '试排', source: 'model' })
    await before
    await flushPromises()
    expect(taskApi.create).not.toHaveBeenCalled()
    expect(planner.plan.mock.calls[0]![2].aborted).toBe(true)
  })
  it('模型补充必须能在当前原话中找到', async () => {
    const { dialog, send } = setup()
    await send('新增教师')
    planner.plan.mockResolvedValueOnce({ route: 'answer', reply: '李四' })
    await dialog.dispatch('他叫张三')
    await flushPromises()
    expect(ops.preview).not.toHaveBeenCalled()
    planner.plan.mockResolvedValueOnce({ route: 'answer', reply: '张三' })
    await dialog.dispatch('他叫张三')
    await flushPromises()
    expect(ops.preview).toHaveBeenCalledOnce()
  })
  it.each([
    ['确认恢复课表', 'OPTIMIZE', false],
    ['确认恢复课表', 'RESTORE', true],
    ['确认发布', 'PUBLISH', true],
    ['好', 'PUBLISH', false],
    ['保存', 'TEACHER_DELETE', false],
    ['删除吗', 'COURSE_DELETE', false],
    ['确认覆盖导入', 'IMPORT', true],
    ['确认删除', 'COURSE_DELETE', true],
    ['确认导入历史课表', 'PUBLIC_IMPORT', false],
    ['创建账号', 'TEACHER_CREATE', false],
    ['确认发布', 'USER_ROLE', false],
    ['停用账号', 'USER_UPDATE', false],
    ['不保存', 'TEACHER_CREATE', false],
    ['按这个保存吧', 'COURSE_CREATE', true],
  ] as const)('%s 授权 %s 应为 %s', (text, action, expected) => {
    expect(explicitWrite(text, action)).toBe(expected)
  })
  it('旧页面不能覆盖新版本，遇到冲突停止写入', async () => {
    const warning = vi.fn()
    const inbox = dialogInbox(semester, () => true, warning)
    const remote = { semester, version: 3, items: [{ goal: '查一下课表', route: 'chat' }] }
    planner.load.mockResolvedValueOnce(remote)
    expect(await inbox.load([{ goal: '旧草稿', route: 'chat' }], 'test')).toEqual(remote.items)
    planner.save.mockRejectedValueOnce(new Error('其他窗口已更新'))
    inbox.write([])
    await flushPromises()
    inbox.write([{ goal: '新的草稿', route: 'chat' }])
    await flushPromises()
    expect(warning).toHaveBeenCalled()
    expect(planner.save).toHaveBeenCalledExactlyOnceWith({ ...remote, items: [] })
  })
})

it('按完整教师名删除时直接核对可用教师，仅生成预览', async () => {
  const { send, dialog } = setup()
  ops.tools.mockResolvedValue([{ action: 'TEACHER_DELETE', label: '删除教师', fields: ['id'] }])
  ops.targets.mockResolvedValue([
    { id: 12, name: '张三' },
    { id: 13, name: '张三丰' },
  ])
  ops.preview.mockResolvedValue({ ...preview, action: 'TEACHER_DELETE' })
  await send('帮我删除教师张三')
  expect(ops.plan).not.toHaveBeenCalled()
  expect(dialog.current.value?.fields?.id).toBe('12')
  expect(ops.preview).toHaveBeenCalledOnce()
  expect(ops.decide).not.toHaveBeenCalled()
})
it('同名和部分匹配都不能擅自选择删除对象', async () => {
  const { send, dialog } = setup()
  ops.tools.mockResolvedValue([{ action: 'TEACHER_DELETE', label: '删除教师', fields: ['id'] }])
  ops.targets.mockResolvedValue([
    { id: 12, name: '张三' },
    { id: 13, name: '张三' },
  ])
  await send('帮我删除教师张三')
  expect(dialog.current.value?.missing).toBe('id')
  expect(ops.preview).not.toHaveBeenCalled()
  expect(ops.decide).not.toHaveBeenCalled()
})
