import { dialogApi, type Decision, type DialogDraft as Hold } from '@/api/services/dialog.service'
import { dialogInbox } from './dialogInbox'
import {
  describe,
  matchTargets,
  agree,
  decline,
  consent,
  explicitWrite,
  confirmationQuestion,
  continueWork,
  findTopics,
  refersBack,
} from '@/utils/agentReplies'
import { computed, onScopeDispose, ref, shallowRef, watch, type UnwrapNestedRefs } from 'vue'
import { ElMessage } from 'element-plus'
import {
  operationApi as ops,
  type OperationView,
  type OperationTool,
  type Target,
} from '@/api/services/operation.service'
import {
  taskApi,
  type AgentTask,
  type Artifact,
  type TaskInput,
  type TaskTools,
  type Operation,
} from '@/api/services/task.service'
import { createRequestId } from '@/utils/requestId'
import { taskQuestion, type CourseClarification } from '@/utils/taskQuestion'
import { fieldText, suggestedFields } from '@/utils/operationFields'
import {
  routeGoal,
  taskGoal,
  promptFor,
  missingField,
  parseAnswer,
  fileActions,
  secretPattern,
  type Route,
} from '@/utils/dialogIntent'
import type { useAgentConversation } from './useAgentConversation'

type Chat = ReturnType<typeof useAgentConversation>
type Turn = Hold & {
  courseClarification?: CourseClarification
  secureAnswer?: string
  task?: AgentTask
  artifact?: Artifact
  other?: Artifact
  op?: OperationView
  tool?: OperationTool
  missing?: string
  options?: Target[]
  file?: File
  status?: string
  question?: string
  error?: string
  finished?: boolean
  terms?: string[]
  history?: Hold[]
  saved?: boolean
  password?: boolean
}
export function useAgentDialog(
  chat: Chat,
  scope: () => {
    username: string
    semester: string
    dirty: boolean
    blocked: boolean
    optimizing?: boolean
  },
) {
  const current = ref<Turn>()
  const holds = ref<Hold[]>([])
  const caps = shallowRef<TaskTools>()
  const askingResume = ref(false)
  const busy = ref(false)
  const committing = ref(false)
  const key = computed(() => JSON.stringify([scope().username, scope().semester]))
  const storage = (id: string) => 'icss-dialog-v1:' + id
  let timer: ReturnType<typeof setTimeout> | undefined
  let epoch = 0
  let inbox: ReturnType<typeof dialogInbox> | undefined
  let disposed = false
  const planning = ref('')
  let pendingPlan: AbortController | undefined
  const say = (text: string) => {
    chat.addMessage('assistant', text)
    void chat.scrollToLatest()
  }
  const live = (t: Turn) => !disposed && current.value === t && chat.isChatOpen.value
  const summarize = (t: Turn): Hold => ({
    goal: t.goal,
    route: t.route,
    plan: t.plan,
    term: t.term,
    session: t.session,
    taskId: t.taskId,
    opId: t.opId,
    action: t.action,
    fileName: t.file?.name || t.fileName,
    subject: t.subject,
    fields: t.fields,
    requestId: t.requestId,
    detail: t.detail,
  })
  function save() {
    if (!scope().username || !scope().semester) return
    const active = current.value
    const queue =
      active && !active.finished ? [summarize(active), ...holds.value] : [...holds.value]
    if (planning.value && !active)
      queue.unshift({ goal: planning.value, route: 'chat', interrupted: true })
    try {
      inbox?.write(queue)
      if (queue.length) sessionStorage.setItem(storage(key.value), JSON.stringify(queue))
      else sessionStorage.removeItem(storage(key.value))
    } catch {
      chat.storageWarning.value = '浏览器无法保存暂存事项，请勿关闭本页。'
    }
  }
  function detach() {
    stopPlanning()
    clearTimeout(timer)
    current.value = undefined
    busy.value = false
    askingResume.value = false
  }
  const selected = ref<Hold>()
  const candidates = ref<Hold[]>([])
  const resumePrompt = computed(() => {
    if (!askingResume.value || !holds.value.length) return ''
    const item = selected.value
    if (item?.interrupted) return '上次你问“' + item.goal + '”，要我重新查一下吗？'
    if (item) return '上次说到“' + describe(item) + '”，还要接着做吗？'
    const names = candidates.value.map((x) => '“' + describe(x) + '”')
    return '之前有几件事还没做完，' + names.join('、') + '。你想接着做哪件？'
  })
  function offer(list = holds.value) {
    candidates.value = list
    selected.value = list.length === 1 ? list[0] : undefined
    askingResume.value = list.length > 0
  }
  function handleReturn(text: string) {
    if (!holds.value.length) return false
    const asked = askingResume.value
    const item = selected.value
    const matches = findTopics(holds.value, text)
    const back = refersBack(text)
    const explicitNew =
      /^(?:另外|重新|换个|新的|再帮我|我想再|先不|暂不|别|不要|算了|先帮我|不对|不是|我要去)/.test(
        text,
      ) && !decline(text)
    if (explicitNew) return false
    if (asked && (decline(text) || /^(?:忘了吧|放弃|放弃暂存|不用管了|都不用了)$/.test(text))) {
      say(resumePrompt.value)
      record(text)
      askingResume.value = false
      if (item && /放弃|忘了|不做了|不用管/.test(text)) {
        holds.value = holds.value.filter((h) => h !== item)
        save()
      }
      say('好，这次不继续。现在想做什么？')
      return true
    }
    if (
      asked &&
      item &&
      (agree(text) ||
        continueWork(text) ||
        /^(?:没错|是的|对|好)[，, ]*(?:就是|就)?这个[。！!]*$/.test(text))
    ) {
      say(resumePrompt.value)
      record(text)
      chat.isolate()
      resume(item)
      return true
    }
    const same = holds.value.some((h) => h.goal === text)
    if (
      !back &&
      !same &&
      !(
        asked &&
        (agree(text) ||
          (matches.length &&
            !/[？?]|(?:查询|怎么|为什么|有没有|有哪些|多少)/.test(text) &&
            (routeGoal(text) === 'chat' || /那|这件|原来/.test(text))))
      )
    )
      return false
    if (current.value && !current.value.finished && !asked && continueWork(text)) return false
    if (asked) say(resumePrompt.value)
    if (current.value) park()
    record(text)
    offer(matches.length ? matches : holds.value)
    if (!matches.length && holds.value.length > 1 && agree(text))
      say('我还不确定你指的是哪件事。可以告诉我课程、老师或要办的事情。')
    return true
  }
  function pause(t: Turn) {
    if (!t.finished) {
      if (t.task && ['QUEUED', 'RUNNING'].includes(t.task.state))
        void taskApi
          .command(t.task, 'control', createRequestId(), { action: 'PAUSE' })
          .catch(() => {})
      if (t.op?.status === 'RUNNING' && t.op.action === 'IMPORT')
        void ops.control(t.op, 'pause').catch(() => {})
    }
  }
  // Suspend the server conversation too. Its unresolved choice must not see a new goal.
  function interruptChat() {
    const last = [...chat.messages.value].reverse().find((m) => m.role === 'user')
    if (!chat.interrupt()) return false
    if (last) {
      holds.value.unshift({ goal: last.content, route: 'chat', interrupted: true })
      save()
    }
    return true
  }
  function parkChat() {
    if (current.value || chat.chatBusy.value || !chat.chatSessionId.value) return
    const list = chat.messages.value
    const last = list[list.length - 1]
    if (
      !last ||
      last.role !== 'assistant' ||
      !(
        last.choice ||
        last.runtimeStatus === 'clarify' ||
        last.actionStatus === 'pending' ||
        scope().optimizing
      )
    )
      return
    const goal = [...list].reverse().find((m) => m.role === 'user')?.content || '上次对话'
    holds.value.unshift({
      route: 'chat',
      goal,
      session: chat.chatSessionId.value,
      messageId: last.id,
    })
    chat.isolate()
    say('好，先把“' + goal + '”放一放。')
    save()
  }
  function restoreChat(h: Hold) {
    if (h.interrupted) {
      if (secretPattern.test(h.goal)) return
      chat.chatDraft.value = h.goal
      void dispatch(h.goal).then((handled) => {
        if (!handled) void chat.sendChat()
      })
      return
    }
    const message = chat.messages.value.find((m) => m.id === h.messageId)
    if (!message || !h.session) {
      say('我找到了之前的问题，但原来的备选或预览已不可用。请重新告诉我具体要求，我会重新查询。')
      return
    }
    chat.chatSessionId.value = h.session
    const fresh = chat.addMessage('assistant', message.content)
    fresh.choice = message.choice
    fresh.runtimeStatus = message.runtimeStatus
    if (message.action && message.actionStatus === 'superseded') {
      fresh.action = message.action
      fresh.actionStatus = 'pending'
    }
    void chat.scrollToLatest()
  }
  function park() {
    if (planning.value && !current.value) {
      holds.value.unshift({ goal: planning.value, route: 'chat', interrupted: true })
    }
    parkChat()
    const t = current.value
    if (t && !t.finished) {
      holds.value.unshift(summarize(t))
      pause(t)
    }
    detach()
    save()
  }
  watch(
    key,
    async () => {
      const id = ++epoch
      inbox = undefined
      if (current.value && scope().username) pause(current.value)
      detach()
      caps.value = undefined
      holds.value = []
      if (!scope().username || !scope().semester) return
      try {
        const previous = JSON.parse(sessionStorage.getItem(storage(key.value)) || '[]')
        if (Array.isArray(previous))
          holds.value = previous.filter((h) => h && typeof h.goal === 'string')
      } catch {
        /* A broken snapshot must never run. */
      }
      const valid = () => id === epoch && !disposed
      inbox = dialogInbox(scope().semester, valid, (message) => {
        chat.storageWarning.value = message
      })
      const cacheKey = key.value
      const before = holds.value
      void inbox.load(before, cacheKey).then((remote) => {
        if (!valid() || !remote || current.value || before !== holds.value || remote === before)
          return
        holds.value = remote
        try {
          sessionStorage.setItem(storage(cacheKey), JSON.stringify(remote))
        } catch {
          /* memory only */
        }
        offer()
      })
      parkChat()
      offer()
      try {
        const tools = await taskApi.tools()
        if (id === epoch && !disposed) caps.value = tools
      } catch {
        /* Regular conversation remains available. */
      }
    },
    { immediate: true, flush: 'sync' },
  )
  watch(
    chat.isChatOpen,
    (open) => {
      if (!open) park()
      else offer()
    },
    { flush: 'sync' },
  )
  watch(chat.chatBusy, (blocked) => {
    if (!blocked && !chat.isChatOpen.value) parkChat()
  })
  onScopeDispose(() => {
    disposed = true
    stopPlanning()
    clearTimeout(timer)
  })
  function reset() {
    if (current.value) pause(current.value)
    detach()
    holds.value = []
    save()
  }
  function start(item: Hold) {
    current.value = { ...item }
    save()
    return current.value!
  }
  function finish(t: Turn, summary: string) {
    if (!live(t)) return
    t.finished = true
    t.status = ''
    t.question = ''
    t.error = ''
    say(summary)
    save()
  }
  async function work(t: Turn, job: () => Promise<void>) {
    if (!live(t) || busy.value) return
    clearTimeout(timer)
    busy.value = true
    t.error = ''
    try {
      await job()
    } catch (e) {
      if (live(t)) {
        t.status = ''
        const reason = e instanceof Error ? e.message : '操作未完成，请重试'
        t.error = reason.includes('表单')
          ? '请再说明要做的操作、对象和具体要求。'
          : reason.replace(/请补充字段 (\w+)/, (_, k) => '请补充' + (fieldText[k] || k))
      }
    } finally {
      if (live(t)) {
        busy.value = false
        save()
        if (chat.atBottom.value || !t.status) void chat.scrollToLatest()
      }
    }
  }
  function poll(t: Turn) {
    if (!live(t)) return
    clearTimeout(timer)
    timer = setTimeout(() => void work(t, () => (t.opId ? readOp(t) : readTask(t))), 1500)
  }
  function changes(t: Turn, operation?: string) {
    window.dispatchEvent(
      new CustomEvent('agent-schedule-updated', {
        detail: {
          semester: t.term || scope().semester,
          taskId: t.opId || t.taskId,
          operation,
        },
      }),
    )
  }
  async function readTask(t: Turn) {
    const { task, events } = await taskApi.get(t.taskId!)
    if (!live(t)) return
    if (task.id !== t.taskId) throw new Error('返回的任务与当前任务不一致。')
    if (task.semesterCode !== (t.term || scope().semester))
      throw new Error('任务学期已变化，请切换后再核对。')
    t.task = task
    t.status = ''
    t.question = ''
    t.missing = ''
    if (t.artifact?.revision !== task.revision) {
      t.artifact = undefined
      t.other = undefined
    }
    const event = events[events.length - 1]
    const last = event?.summary || task.summary
    if (event?.type === 'question.answered') say(last)
    if (['QUEUED', 'RUNNING', 'PAUSING'].includes(task.state)) {
      t.status = last || '正在执行任务'
      poll(t)
      return
    }
    if (task.state === 'NEEDS_INPUT' && task.flow?.gate) {
      const gate = task.flow.gate
      if (t.requestId !== gate.requestId)
        Object.assign(t, {
          fields: undefined,
          op: undefined,
          opId: undefined,
          file: undefined,
          tool: undefined,
          detail: undefined,
        })
      t.action = gate.action
      t.requestId = gate.requestId
      const prior = await ops.byRequest(gate.requestId)
      if (!live(t)) return
      if (prior) {
        t.opId = prior.id
        await readOp(t)
      } else await prepareOp(t, gate.goal)
      return
    }
    if (task.state === 'WAITING_APPROVAL' || (task.unmet && task.state === 'NEEDS_INPUT')) {
      const art = await taskApi.artifact(task.id, task.revision)
      if (!live(t)) return
      t.artifact = art
      const candidate = art.candidates[0]
      const comparison = candidate
        ? '原课表有 ' +
          candidate.before.taskCount +
          ' 个课块，试排后有 ' +
          candidate.after.taskCount +
          ' 个。班级空档从 ' +
          candidate.before.gaps +
          ' 节变为 ' +
          candidate.after.gaps +
          ' 节，晚课从 ' +
          candidate.before.eveningUnits +
          ' 节变为 ' +
          candidate.after.eveningUnits +
          ' 节。' +
          (candidate.before.taskCount !== candidate.after.taskCount
            ? '两次课块数量不同，不能直接按节数判断优化幅度。'
            : '')
        : ''
      if (task.unmet) {
        t.question = comparison + task.unmet
        return
      }
      const c = art.candidates[0]
      t.question = c
        ? task.semesterCode +
          ' · R' +
          task.revision +
          ' · ' +
          (task.undo ? '撤销预览' : '试排完成') +
          '。' +
          comparison +
          '移动 ' +
          c.moved +
          ' 个课块。尚未写入。将同步实际课节 ' +
          c.actualSynchronization.length +
          ' 项、发布变更 ' +
          c.publishedSynchronization.length +
          ' 项，待核对重合 ' +
          (art.overlap.units - art.overlap.acceptedPublicUnits) +
          ' 节，未登记教师 ' +
          art.missingTeachers +
          ' 项。' +
          (caps.value?.write ? '要把这版课表保存并发布吗？' : '当前账号只能查看。')
        : last
    } else if (task.state === 'PAUSED') {
      t.question = '试排已经暂停。要从这里接着算吗？'
    } else if (task.state === 'COMPLETED' || task.state === 'CANCELLED') {
      const summary = task.flow?.results.map((x) => x.summary).join('\n')
      finish(
        t,
        task.applied || task.state === 'CANCELLED'
          ? last
          : summary || task.summary || last || '任务完成。',
      )
    } else {
      t.question = task.teacherChoice
        ? '“' + task.teacherChoice.alias + '”指哪位教师？能告诉我全名吗？'
        : last || '请补充要求。'
    }
  }
  async function command(t: Turn, op: Operation, data: TaskInput = {}, answer?: string) {
    if (!live(t) || !t.task) return
    const next =
      op === 'approve'
        ? await taskApi.command(t.task, op, createRequestId(), data, answer || '')
        : await taskApi.command(t.task, op, createRequestId(), data)
    if (op === 'approve' && next.applied) changes(t)
    if (!live(t)) return
    t.taskId = next.id
    t.task = next
    t.finished = false
    await readTask(t)
  }
  async function runTask(t: Turn) {
    if (t.taskId) return readTask(t)
    if (scope().dirty && !t.saved) {
      t.missing = 'saved'
      t.question = '工作台还有未保存的修改。要仅使用已保存的数据吗？'
      return
    }
    if (/下学期/.test(t.goal) && !t.term) {
      const terms = await taskApi.nextTerms()
      if (!live(t)) return
      t.terms = terms
      t.missing = 'term'
      t.question = terms.length ? '要使用哪个学期？' : '还没有可用的下学期，请先建立学期。'
      return
    }
    t.status = '正在安排步骤…'
    t.session ||= chat.chatSessionId.value
    t.requestId ||= createRequestId()
    save()
    const task = await taskApi.create({
      requestId: t.requestId,
      semesterCode: t.term || scope().semester,
      goal: taskGoal(t.plan || t.goal, t.route),
      kind: t.route === 'trial' ? 'TRIAL' : 'REPORT',
      mode: 'AUTO',
      className: '',
      locks: [],
      sessionId: t.session || undefined,
    })
    if (!live(t)) {
      if (['RUNNING', 'QUEUED'].includes(task.state))
        void taskApi
          .command(task, 'control', createRequestId(), { action: 'PAUSE' })
          .catch(() => {})
      return
    }
    t.task = task
    t.taskId = task.id
    t.requestId = undefined
    save()
    await readTask(t)
  }
  async function prepareOp(t: Turn, goal: string) {
    if (t.opId) return readOp(t)
    if (t.requestId && !t.taskId) {
      const existing = await ops.byRequest(t.requestId)
      if (!live(t)) return
      if (existing) return readOp(t, existing)
    }
    t.status = '正在核对可用工具…'
    const tools = await ops.tools()
    if (!live(t)) return
    // Resolve explicit deletions against the authorized directory. A model must never
    // supply a target id for a literal name, especially when names are duplicated.
    const deletion = goal
      .trim()
      .match(
        /^(?:请帮我|帮我|请|我要|麻烦你)?(?:删除|删掉|移除)(教师|老师|课程)\s*([^，。,；;！？?!\n]{1,80})[。！!]?$/,
      )
    const requestedName = deletion?.[2]?.trim()
    const fileAction =
      !deletion && /导入|上传/.test(goal)
        ? /公共课/.test(goal)
          ? 'PUBLIC_IMPORT'
          : /历史|往年/.test(goal)
            ? 'HISTORY_IMPORT'
            : /教学任务|课程文件|任务表/.test(goal)
              ? 'IMPORT'
              : ''
        : ''
    if (
      !t.action &&
      !fileAction &&
      /^(?:请|帮我|请帮我|我要)?(?:上传|导入)(?:文件|表格|课表|数据|Excel)?[。！!]?$/i.test(goal)
    ) {
      t.missing = 'fileType'
      t.status = ''
      t.question = '想导入教学任务、公共课，还是历史课表？'
      return
    }
    if (!t.action && fileAction) t.action = fileAction
    if (!t.fields && !fileActions.includes(t.action || '')) {
      t.status = '正在识别操作和参数…'
      const direct = tools.find(
        (x) => x.label === goal.replace(/^(?:请帮我|帮我|请|我要)/, '').replace(/[！!。]$/, ''),
      )
      const plan = deletion
        ? { action: deletion[1] === '课程' ? 'COURSE_DELETE' : 'TEACHER_DELETE', fields: {} }
        : direct
          ? { action: direct.action, fields: {} }
          : await ops.plan(goal)
      if (!live(t)) return
      if (t.action && t.action !== plan.action)
        throw new Error('当前步骤和识别到的操作不一致，请重新描述目标。')
      t.action = plan.action
      const allowed = tools.find((tool) => tool.action === plan.action)
      if (!allowed) throw new Error('当前账号没有这项工具的使用权限。')
      t.fields = suggestedFields(plan.fields, allowed.fields).fields
    }
    t.tool = tools.find((tool) => tool.action === t.action)
    if (!t.tool) throw new Error('当前账号没有这项工具的使用权限。')
    t.fields ||= {}
    if (t.tool.fields.includes('id')) {
      const targets = await ops.targets(t.tool.action, t.term || scope().semester)
      if (!live(t)) return
      const known = targets.find((x) => String(x.id) === t.fields?.id)
      if (!known || (t.subject && known.name !== t.subject)) delete t.fields.id
      else t.subject = known.name
      const matches = requestedName
        ? targets.filter(
            (item) => item.name === requestedName || item.name.split(' · ')[0] === requestedName,
          )
        : matchTargets(targets, goal)
      t.options = matches.length ? matches : targets
      if (!t.fields.id && matches.length === 1 && !t.subject && goal.includes(matches[0]!.name)) {
        t.fields.id = String(matches[0]!.id)
        t.subject = matches[0]!.name
      }
    }
    t.status = ''
    await collect(t)
  }
  async function collect(t: Turn) {
    if (!live(t) || !t.tool || !t.fields) return
    const { action, label, fields } = t.tool
    const field =
      fileActions.includes(action) && !t.file ? 'file' : missingField(action, fields, t.fields)
    t.missing = field
    t.question = promptFor(field, label)
    if (field === 'id') {
      if (!t.options?.length) t.question = '没找到可选对象，请先核对当前学期和已登记数据。'
      return
    }
    t.options = undefined
    if (field) return
    if (scope().dirty) {
      t.question = '工作台有未保存的修改，处理好后告诉我，我再核对。'
      return
    }
    t.status = '正在生成变更预览…'
    t.question = ''
    t.requestId ||= createRequestId()
    save()
    const view = await ops.preview(
      t.term || scope().semester,
      t.requestId,
      action,
      t.fields,
      t.file,
    )
    if (!live(t)) {
      if (view.status === 'RUNNING' && view.action === 'IMPORT')
        void ops.control(view, 'pause').catch(() => {})
      return
    }
    t.opId = view.id
    await readOp(t, view)
  }
  async function readOp(t: Turn, view?: OperationView) {
    const o = view || (await ops.get(t.opId!))
    if (!live(t)) return
    if (
      (t.opId && t.opId !== o.id) ||
      o.semesterCode !== (t.term || scope().semester) ||
      (t.action && o.action !== t.action)
    )
      throw new Error('操作范围已变化，请重新说明。')
    t.op = o
    t.opId = o.id
    t.action = o.action
    t.missing = ''
    t.status = ''
    t.question = ''
    if (!t.tool) {
      const list = await ops.tools()
      if (!live(t)) return
      t.tool = list.find((tool) => tool.action === o.action)
    }
    if (o.status === 'RUNNING') {
      t.status = typeof o.receipt === 'string' ? o.receipt : '正在预检和试排…'
      poll(t)
      return
    }
    if (o.status === 'PENDING') {
      if (['PUBLIC_IMPORT', 'HISTORY_IMPORT'].includes(o.action) && !t.file) {
        t.missing = 'original'
        t.question = '请重新选择原文件，核对后再确认。'
      } else
        t.question =
          '' +
          '请核对「' +
          (t.tool?.label || o.action) +
          '」的预览（' +
          (t.tool?.scope || o.semesterCode) +
          '）。' +
          (caps.value?.write ? confirmationQuestion(o.action) : '当前账号只能查看。')
    } else if (o.status === 'PAUSED') t.question = '导入试排已经暂停，要接着算吗？'
    else if (t.task?.flow?.gate) {
      t.question =
        o.status === 'APPLIED' ? '本步已执行。要继续核对后续步骤吗？' : '本步未生效，请重新核对。'
    } else
      finish(
        t,
        o.status === 'APPLIED'
          ? '已完成「' + (t.tool?.label || o.action) + '」。'
          : o.status === 'CANCELLED'
            ? '已取消，没有写入。'
            : '预览不可执行，请核对后重新发起。',
      )
  }
  async function nextGate(t: Turn) {
    if (!t.task?.flow?.gate || !live(t)) return
    Object.assign(t, {
      opId: undefined,
      op: undefined,
      action: undefined,
      fields: undefined,
      detail: undefined,
      tool: undefined,
      file: undefined,
      requestId: undefined,
    })
    await command(t, 'control', { action: 'RESUME' })
  }
  function approve(password = '', answer = '') {
    const t = current.value
    if (!t || committing.value || scope().blocked) return
    if (password && t.password) answer = t.secureAnswer || ''
    if (!explicitWrite(answer, t.op?.action || 'PUBLISH')) return
    if (scope().dirty || !caps.value?.write) {
      say(scope().dirty ? '请先处理工作台上未保存的修改。' : '当前无法确认写入权限。')
      return
    }
    void work(t, async () => {
      const o = t.op,
        task = t.task,
        art = t.artifact,
        c = art?.candidates[0]
      if (t.missing || t.finished) return
      if (o?.status === 'PENDING') {
        if (o.action === 'IMPORT' && (await ops.verify(o)).stale)
          throw new Error('导入数据已变化，请重新上传核对。')
        if (!live(t)) return
        if (o.action === 'USER_CREATE' && !password) {
          t.secureAnswer = answer
          t.password = true
          return
        }
      } else if (
        !o &&
        c &&
        task?.previewId &&
        art?.revision === task.revision &&
        task.state === 'WAITING_APPROVAL'
      ) {
        const review = await taskApi.review(task.id, task.revision)
        if (!live(t)) return
        if (review.stale || review.applied) throw new Error('课表或规则已变化，请重新试排。')
      } else return
      t.password = false
      t.secureAnswer = undefined
      if (!live(t) || scope().dirty || scope().blocked || t.op !== o || t.task !== task) return
      committing.value = true
      try {
        if (o) {
          const updated = await ops.decide(
            o,
            true,
            password,
            ['PUBLIC_IMPORT', 'HISTORY_IMPORT'].includes(o.action) ? t.file : undefined,
            answer,
          )
          if (updated.status === 'APPLIED') changes(t, o.action)
          if (!live(t)) return
          await readOp(t, updated)
          if (updated.status === 'APPLIED' && t.task?.flow?.gate) await nextGate(t)
        } else if (task && c)
          await command(t, 'approve', { previewId: task.previewId, candidateHash: c.hash }, answer)
      } finally {
        committing.value = false
      }
    })
  }
  function cancel() {
    const t = current.value
    if (!t) return
    void work(t, async () => {
      if (t.op && ['PENDING', 'RUNNING', 'PAUSED'].includes(t.op.status))
        await ops.decide(t.op, false, '')
      if (!live(t)) return
      if (t.task && !t.finished) await command(t, 'control', { action: 'CANCEL' })
      else finish(t, '已停止本次请求，之前已确认的操作不会被撤销。')
      if (live(t)) detach()
      save()
    })
  }
  function file(file: File) {
    const t = current.value
    if (!t || !['file', 'original'].includes(t.missing || '') || busy.value) return
    if (!/\.xlsx?$/i.test(file.name)) {
      ElMessage.warning('请使用 .xls 或 .xlsx 文件')
      return
    }
    chat.addMessage('user', '已附加 ' + file.name)
    t.file = file
    void work(t, () => (t.opId ? readOp(t) : collect(t)))
  }
  function act(op: Operation, input: TaskInput = {}) {
    const t = current.value
    if (!t || op === 'approve') return
    void work(t, async () => {
      if (t.op) {
        if (
          t.task?.flow?.gate &&
          ['APPLIED', 'CANCELLED', 'BLOCKED', 'EXPIRED'].includes(t.op.status) &&
          input.action === 'RESUME'
        )
          await nextGate(t)
        else if (t.op.action === 'IMPORT' && input.action)
          await readOp(t, await ops.control(t.op, input.action === 'PAUSE' ? 'pause' : 'resume'))
      } else await command(t, op, input)
    })
  }
  async function run(t: Turn) {
    if (t.taskId) return readTask(t)
    if (t.opId) return readOp(t)
    if (t.route === 'operation') return prepareOp(t, t.detail || t.goal)
    if (t.route === 'history') {
      const [tasks, records, tools] = await Promise.all([
        taskApi.list(scope().semester),
        caps.value?.trial ? ops.recent(scope().semester) : Promise.resolve([]),
        caps.value?.trial ? ops.tools() : Promise.resolve([]),
      ])
      if (!live(t)) return
      t.options = []
      const list: Hold[] = [
        ...tasks.slice(0, 8).map((a) => ({ goal: a.goal, route: 'report' as const, taskId: a.id })),
        ...records.slice(0, 6).map((a) => ({
          goal:
            (tools.find((x) => x.action === a.action)?.label || a.action) +
            '（' +
            a.createdAt.slice(5, 16).replace('T', ' ') +
            '）',
          route: 'operation' as const,
          opId: a.id,
        })),
      ]
      t.history = list
      finish(t, list.length ? '你想看看哪次的结果？' : '当前学期没有历史记录。')
      return
    }
    if (t.route === 'preference') {
      const text = t.goal.replace(/^记住(?:我的)?(?:试排|排课)偏好[：:，,\s]*/, '')
      if (!text) {
        t.missing = 'preference'
        t.question = '希望以后的试排遵循什么偏好？'
        return
      }
      if (!/^查看/.test(t.goal)) {
        t.question = '要我' + t.goal + '吗？'
        t.missing = 'confirmPref'
        return
      }
      const pref = await taskApi.preference()
      finish(t, pref?.trialText || '尚未设置试排偏好。')
      return
    }
    await runTask(t)
  }
  function retry() {
    const t = current.value
    if (t) void work(t, () => run(t))
  }
  function resume(h: Hold, continuePaused = true) {
    if (committing.value || scope().blocked) return
    if (current.value && !current.value.finished) park()
    holds.value = holds.value.filter((x) => x !== h)
    askingResume.value = false
    if (h.route === 'chat') {
      detach()
      save()
      restoreChat(h)
      return
    }
    chat.ensureChatSession()
    say('好，我先核对一下“' + describe(h) + '”的进度。')
    const t = start(h)
    void work(t, async () => {
      await run(t)
      if (!live(t) || !continuePaused) return
      if (t.op?.action === 'IMPORT' && t.op.status === 'PAUSED') {
        const check = await ops.verify(t.op)
        if (!live(t)) return
        if (check.stale) throw new Error('导入数据已变化，请重新上传核对。')
        await readOp(t, await ops.control(t.op, 'resume'))
      } else if (t.task?.state === 'PAUSED' && !t.op)
        await command(t, 'control', { action: 'RESUME' })
    })
  }
  function record(text: string, t?: Turn) {
    chat.ensureChatSession()
    if (t) t.courseClarification = undefined
    if (t?.question) say(t.question)
    chat.chatDraft.value = ''
    chat.addMessage('user', text)
    void chat.scrollToLatest()
  }

  function answer(t: Turn, text: string): (() => void) | undefined {
    const field = t.missing
    const task = t.task
    const authorization =
      t.op?.action ||
      (field === 'confirmPref' ? (/^删除/.test(t.goal) ? 'FORGET' : 'REMEMBER') : 'PUBLISH')
    const value = text.replace(/[。！!]+$/, '')
    if (
      t.fields &&
      field &&
      [
        'excluded',
        'hidden',
        'locked',
        'separate',
        'enabled',
        'differentDay',
        'cross',
        'overlap',
      ].includes(field) &&
      (agree(value) || /^(?:不|否|不是|不需要|不用|不要)$/.test(value))
    )
      return () => {
        t.fields![field] = String(agree(value))
        void work(t, () => collect(t))
      }
    if (
      !t.finished &&
      (decline(value) || /^(?:先别保存|不用保存|别保存|先不保存|别提交|取消吧|停止吧)$/.test(value))
    )
      return cancel
    if (task?.unmet && /^(?:再试一次|重新试排|再排一次|重算|重新算一下)[吧。！!]*$/.test(value))
      return () => act('restore', { checkpointId: task.revision })
    if (
      !t.finished &&
      /^(?:重试|刷新进度|查看进度|刷新|重新核对|再试一次|再试试|再试一下|试试看|现在呢|怎么样了|进度怎么样|保存好了|处理好了)[吗吧？?]?$/.test(
        value,
      )
    )
      return retry
    if (
      !t.finished &&
      !t.error &&
      (consent(value) || explicitWrite(value, authorization)) &&
      (field === 'confirmPref' || t.op?.status === 'PENDING' || task?.state === 'WAITING_APPROVAL')
    ) {
      if (!explicitWrite(value, authorization))
        return () => {
          t.question = '还没有提交。' + confirmationQuestion(authorization)
        }
      if (field === 'confirmPref')
        return () =>
          void work(t, async () => {
            committing.value = true
            try {
              if (/^删除/.test(t.goal)) await taskApi.forget()
              else
                await taskApi.remember({
                  mode: 'AUTO',
                  trialText: t.goal.replace(/^记住(?:我的)?(?:试排|排课)偏好[：:，,\s]*/, ''),
                })
              finish(
                t,
                /^删除/.test(t.goal)
                  ? '已删除试排偏好。'
                  : '已记住这些要求。以后可以直接让我按之前的偏好试排。',
              )
            } finally {
              committing.value = false
            }
          })
      if (
        !field &&
        (t.op?.status === 'PENDING' || (!t.op && task?.state === 'WAITING_APPROVAL' && t.artifact))
      )
        return () => approve('', value)
      return () => say('当前没有可确认的预览。请先完成核对。')
    }
    if (/^(?:暂停|先停一下|稍后再说|先放一放|待会再说)$/.test(value) && !t.finished)
      return () => {
        park()
        say('好，先停在这里。')
      }
    if ((continueWork(value) || agree(value)) && !t.finished) {
      if (
        t.op?.status === 'PAUSED' ||
        (t.op &&
          ['APPLIED', 'CANCELLED', 'BLOCKED', 'EXPIRED'].includes(t.op.status) &&
          task?.flow?.gate) ||
        (!t.op &&
          task &&
          ['PAUSED', 'FAILED', 'NEEDS_INPUT'].includes(task.state) &&
          !task.teacherChoice &&
          !field)
      )
        return () => act('control', { action: 'RESUME' })
    }
    if (t.history) {
      const matching = findTopics(t.history, value)
      if (
        matching.length === 1 &&
        /^(看看|查看|打开|看下|想看|我要看|我想看|上次)|那次|那个/.test(value)
      )
        return () => resume(matching[0]!, false)
      if (matching.length > 1)
        return () => say('有几条相似的记录，能告诉我是哪次吗？' + matching.map(describe).join('、'))
    }

    if (
      task?.unmet &&
      /^(?:把)?(?:晚课|空档|移动)(?:上限|限制)?(?:调整为|改成|改为|放宽到|放宽至)\d+(?:个课块|节|个)?$/.test(
        value,
      )
    ) {
      const parts = value.match(/(晚课|空档|移动).*?(\d+)/)!
      const metric = parts[1]!
      const target = task.flow?.steps.find((step) => step.type === 'TRIAL')?.text || task.goal
      const clauses = target.split(/[，,；;]/)
      const rest = clauses.filter(
        (c) =>
          !new RegExp(
            '^(?:班级)?' +
              metric +
              '(?:节数|课块数|课块)?(?:不能增加|不增加|不得增加|最多[0-9]+(?:个课块|节|个)?)$',
          ).test(c.trim()),
      )
      if (rest.length !== clauses.length)
        return () =>
          act('revisions', {
            text: task.goal.replace(target, [...rest, metric + '最多' + parts[2]].join('，')),
          })
    }
    if (task?.applied && !task.undo && /^(?:预览)?撤销(?:本次试排|此次排课)?$/.test(value))
      return () => act('undo')
    if (t.artifact && task) {
      const previous = task.checkpoints
        ?.filter((cp) => cp.candidate && cp.revision < task.revision)
        .sort((a, b) => b.revision - a.revision)[0]
      if (/对比|比较|和上次.*区别|和上一版.*差/.test(value)) {
        const revision = Number(value.match(/[Rr](\d+)/)?.[1] || previous?.revision)
        if (!revision) return () => say('还没有可以对比的上一版。')
        return () =>
          void work(t, async () => {
            const result = await taskApi.artifact(task.id, revision)
            if (!live(t)) return
            t.other = result
            const now = t.artifact?.candidates[0],
              then = result.candidates[0]
            if (now && then)
              say(
                '和之前的课表相比，班级空档从 ' +
                  then.after.gaps +
                  ' 节变为 ' +
                  now.after.gaps +
                  ' 节，晚课从 ' +
                  then.after.eveningUnits +
                  ' 节变为 ' +
                  now.after.eveningUnits +
                  ' 节。' +
                  (t.artifact?.baseline === result.baseline ? '' : '两个方案用的基础数据不同。'),
              )
          })
      }
      if (previous && /^(?:回到|恢复到|用回)上一版$/.test(value))
        return () => act('restore', { checkpointId: previous.revision })
      if (!task.undo && /^(?:另存一个方案|另算一版|新方案)[，,：: ]/.test(value)) {
        const variant = taskQuestion(value.replace(/^[^，,：: ]+[，,：: ]+/, ''), t.artifact)
        if (variant && 'simulation' in variant)
          return () => act('revisions', { ...variant.simulation, action: 'VARIANT' })
      }
      const question = taskQuestion(
        value.replace(/^(?:本次试排|当前试排|当前任务)[，,：: ]*/, ''),
        t.artifact,
        t.courseClarification,
      )
      if (question)
        return () => {
          if ('answer' in question) {
            t.courseClarification = question.clarification
            say(question.answer)
          } else act('messages', question.simulation)
        }
      if (
        !task.undo &&
        /^(?:尽量|优先|希望|少排|减少|避免|这次|改成|再加一个要求|另外还要|能不能少|最好)/.test(
          value,
        ) &&
        /晚课|空档|空挡|连排|分散|周[一二三四五]|均衡|移动|禁排/.test(value)
      )
        return () => act('messages', { text: value })
      const rev = value.match(/^回到\s*[Rr]?(\d+)$/)
      if (rev) return () => act('restore', { checkpointId: Number(rev[1]) })
      if (/^(?:本次试排|当前试排|重新试排|追加要求|调整要求)[，,：: ]/.test(value))
        return () => act('messages', { text: value.replace(/^[^，,：: ]+[，,：: ]+/, '') })
    }
    if (task?.teacherChoice && routeGoal(value) === 'chat' && !/[?？]/.test(value)) {
      const matching = matchTargets(
        task.teacherChoice.names.map((name) => ({ name })),
        value,
      )
      if (matching.length === 1)
        return () =>
          act('revisions', {
            text: task.goal.replace(task.teacherChoice!.alias, matching[0]!.name),
          })
      if (matching.length > 1)
        return () => {
          t.question = '这几位老师都符合，能告诉我全名吗？'
        }
    }
    if (
      field === 'saved' &&
      (agree(value) || /^(是|好的|仅?使用已保存(?:的数据|数据)?|确认使用已保存数据)$/.test(value))
    )
      return () => {
        t.saved = true
        t.missing = ''
        retry()
      }
    if (field === 'term' && t.terms?.includes(value))
      return () => {
        t.term = value
        t.missing = ''
        retry()
      }
    if (
      field === 'fileType' &&
      /^(?:是|我想导入|我要导入|导入)?(?:教学任务|公共课表?|历史课表)(?:的|吧|表|文件)?$/.test(
        value,
      )
    )
      return () => {
        t.detail = '导入' + value
        t.missing = ''
        retry()
      }
    if (
      field === 'preference' &&
      !t.tool &&
      routeGoal(value) === 'chat' &&
      /尽量|避免|优先|晚课|空档|空挡|连排|均衡/.test(value)
    )
      return () => {
        t.goal += '，' + value
        t.missing = ''
        retry()
      }
    if (
      field &&
      agree(value) &&
      ![
        'excluded',
        'hidden',
        'locked',
        'separate',
        'enabled',
        'differentDay',
        'cross',
        'overlap',
      ].includes(field)
    )
      return () => {
        t.question ||= '能再说具体一些吗？'
      }
    if (
      t.op?.status === 'PENDING' &&
      !t.task &&
      t.tool &&
      t.fields &&
      !t.password &&
      !fileActions.includes(t.op.action)
    ) {
      const correction = value.match(
        /^(?:不对[，, ]*)?(?:请|把)?(姓名|名字|名称|教师|班级|职称|工号|总学时|课程名称|地点|连排节数)(?:修改为|改成|改为|是|应该是|换成)\s*([^，,；;？?]+)$/,
      )
      if (correction) {
        const keys: Record<string, string> = {
          姓名: 'name',
          名字: 'name',
          名称: 'name',
          课程名称: 'name',
          教师: 'teacher',
          班级: 'classGroup',
          职称: 'title',
          工号: 'number',
          总学时: 'duration',
          地点: 'location',
          连排节数: 'lessonCount',
        }
        const key = keys[correction[1]!]
        const update = correction[2]!.trim()
        if (key && update && t.tool.fields.includes(key))
          return () =>
            void work(t, async () => {
              await ops.decide(t.op!, false, '')
              if (!live(t)) return
              t.fields![key] = update
              t.opId = undefined
              t.op = undefined
              t.requestId = undefined
              await collect(t)
            })
      }
    }
    if (t.tool && field && t.fields && !['original', 'file'].includes(field)) {
      let next = parseAnswer(field, value)
      if (field === 'id') {
        if (
          routeGoal(value) !== 'chat' ||
          /[?？]|^(?:查询|帮我|我想|先|导出|看看|查一下|什么|为什么)/.test(value)
        )
          return
        const targets = t.options || []
        const found = next
          ? targets.filter((x) => String(x.id) === next)
          : matchTargets(targets, value)
        if (found.length === 1) next = String(found[0]!.id)
        else if (found.length > 1)
          return () => {
            t.options = found
            t.question = '有几条记录都符合。你能再告诉我班级、任课老师，或者记录里的完整名称吗？'
          }
        else if (next) return () => say('当前学期没找到这个编号，能告诉我名称吗？')
        else if (/老师|同学|班|那门|这门/.test(value))
          return () => {
            t.question = '我没找到匹配的记录，能再告诉我完整的名称吗？'
          }
      }
      if (next && (routeGoal(value) === 'chat' || field === 'id' || field === 'excluded'))
        return () => {
          if (field === 'id') t.subject = t.options?.find((x) => String(x.id) === next)?.name
          t.fields![field] = next
          void work(t, () => collect(t))
        }
      if (
        /(?:[，, ](?:工号|姓名|职称|老师|教师|总学时|班级))|^(?:修改为|改为|改成|姓名|工号|职称|名称|名字|教师姓名|登录名|显示名|班级|总学时|节数|上课地点|周次|上午|下午|晚上|允许|不允许|理论节数|实验节数)/.test(
          value,
        ) &&
        !/[？?]|(?:新增|删除|导入|查询|统计|帮我)/.test(value)
      ) {
        return () =>
          void work(t, async () => {
            const detail = (t.detail || t.task?.flow?.gate?.goal || t.goal) + '，' + value
            const plan = await ops.plan(detail)
            if (!live(t)) return
            if (plan.action !== t.action)
              throw new Error('这条补充与当前操作不同，请直接说出新的目标。')
            const values = suggestedFields(plan.fields, t.tool!.fields).fields
            delete values.id
            Object.assign(t.fields!, values)
            t.detail = detail
            await collect(t)
          })
      }
    }
    if (
      task?.state === 'NEEDS_INPUT' &&
      !task.flow?.gate &&
      !task.teacherChoice &&
      /^(?:补充|要求|范围|仅限|只排|按班级|按教师|忽略|放宽|允许)/.test(value) &&
      routeGoal(value) === 'chat'
    )
      return () => act('messages', { text: value })
    if (!t.finished && /^(确认|好|好的|是|同意|执行|可以|继续|确定)$/.test(value))
      return () => {
        t.question ||= '我还缺少一些信息，能再说具体些吗？'
      }
  }

  function stopPlanning() {
    pendingPlan?.abort()
    pendingPlan = undefined
    planning.value = ''
  }
  // The model may classify or extract a grounded answer. It cannot authorize a mutation,
  // select a previous job, forge an identifier, or generate an approval reply.
  async function dispatch(text: string) {
    if (!text || scope().blocked || committing.value || !chat.isChatOpen.value) return true
    if (secretPattern.test(text)) return submit(text)
    if (pendingPlan) {
      const abandoned = planning.value
      stopPlanning()
      if (abandoned) {
        record(abandoned)
        holds.value.unshift({ goal: abandoned, route: 'chat', interrupted: true })
        say('上一个请求先停在这里。')
        save()
      }
      if (/^(?:取消|停止|先停一下|暂停|算了)[吧。！!]*$/.test(text)) {
        chat.chatDraft.value = ''
        return true
      }
    }
    const t = current.value
    if (
      askingResume.value ||
      holds.value.some((h) => h.goal === text) ||
      (holds.value.length && refersBack(text))
    ) {
      if (handleReturn(text)) return true
      if (askingResume.value) {
        say(resumePrompt.value)
        askingResume.value = false
      }
    }
    const free =
      t?.missing && ['name', 'teacher', 'classGroup', 'displayName', 'username'].includes(t.missing)
    const local = t && answer(t, text)
    if (
      local &&
      (!free || agree(text) || decline(text) || /^(?:暂停|取消|先停|重试|停止)/.test(text))
    )
      return submit(text)
    if (t && !local && !free) {
      park()
      if (!t.finished) {
        if (t.question) say(t.question)
        chat.isolate()
        say('好，先把“' + describe(t) + '”放一放。')
      }
    }
    if (text.length > 1000) return submit(text)
    const ticket = new AbortController()
    pendingPlan = ticket
    planning.value = text
    if (!current.value) save()
    const id = epoch
    chat.chatDraft.value = ''
    void chat.scrollToLatest()
    let result: Decision | undefined
    try {
      result = await dialogApi.plan(
        scope().semester,
        text,
        ticket.signal,
        free ? t!.goal : '',
        free ? t!.missing : '',
      )
    } catch {
      // If planning is unavailable, do not treat an unrelated sentence as a field value.
      if (free)
        result = {
          route: 'clarify',
          goal: '',
          reply: '我还没确认这条信息是补充上次的要求，还是新的事情。能再说明一下吗？',
          source: 'guard',
        }
    }
    if (pendingPlan !== ticket || disposed || epoch !== id || !chat.isChatOpen.value) return true
    stopPlanning()
    if (!current.value) save()
    if (scope().blocked || committing.value) return true
    const draft = chat.chatDraft.value
    if (free && result?.route === 'fallback') {
      result = {
        route: 'clarify',
        goal: '',
        reply: '我没能核实这条补充，之前的信息还保留着。请稍后再试。',
        source: 'guard',
      }
    }
    if (result?.route === 'clarify') {
      record(text)
      say(result.reply)
      chat.chatDraft.value = draft
      return true
    }
    if (result?.route === 'answer') {
      if (
        free &&
        t &&
        live(t) &&
        t.fields &&
        t.missing &&
        !busy.value &&
        text.includes(result.reply)
      ) {
        if (local && /[，, ](?:工号|姓名|职称|老师|教师|总学时|班级)/.test(text)) {
          record(text, t)
          local()
          chat.chatDraft.value = draft
          return true
        }
        const value = parseAnswer(t.missing, result.reply)
        if (value) {
          record(text, t)
          t.fields[t.missing] = value
          void work(t, () => collect(t))
          chat.chatDraft.value = draft
          return true
        }
      }
      record(text)
      say('我还不能确定刚才那句话里的信息，能换个说法吗？')
      chat.chatDraft.value = draft
      return true
    }
    const decided = result?.route !== 'fallback' ? result : undefined
    const handled = submit(text, decided)
    if (!handled) {
      chat.chatDraft.value = text
      void chat.sendChat()
    }
    if (draft) chat.chatDraft.value = draft
    return true
  }
  function submit(text: string, decision?: Decision) {
    if (!text || scope().blocked || committing.value || !chat.isChatOpen.value) return true
    if (secretPattern.test(text)) {
      ElMessage.warning('请勿在聊天中发送凭据。创建账号时会单独请求安全输入。')
      chat.chatDraft.value = ''
      return true
    }
    const t = current.value
    const control = text.replace(/[。！!]+$/, '')
    if (handleReturn(text)) return true
    if (askingResume.value) {
      say(resumePrompt.value)
      askingResume.value = false
    }
    if (t) {
      const reply = decision ? undefined : answer(t, text)
      if (reply) {
        if (busy.value) {
          if (/^(?:暂停|停止|取消|算了)$/.test(control)) {
            record(text)
            park()
            offer()
            say('已停止跟进。正在处理的请求可能仍会完成，可重新核对状态。')
          } else ElMessage.info('正在核对上一步，请稍后再回复。')
          return true
        }
        record(text, t)
        reply()
        return true
      }
      park()
      if (!t.finished) {
        if (t.question) say(t.question)
        chat.isolate()
        say('好，先把“' + describe(t) + '”放一放。')
      }
    }
    askingResume.value = false
    if (/^(?:确认继续|确认执行|确认写入|确认应用|确认发布)$/.test(control)) {
      record(text)
      say('当前没有可以确认的事项，请重新说明目标。')
      return true
    }
    const route =
      decision &&
      decision.route !== 'answer' &&
      decision.route !== 'clarify' &&
      decision.route !== 'fallback'
        ? decision.route
        : routeGoal(text)
    if (route === 'chat') return false
    parkChat()
    chat.isolate()
    record(text)
    if (decision?.source === 'preference') say('我会按你保存的偏好试排。' + decision.goal)
    const next = start({
      goal: text,
      route,
      plan: decision?.goal !== text ? decision?.goal : undefined,
    })
    void work(next, () => run(next))
    return true
  }
  return {
    current,
    dispatch,
    planning,
    interruptChat,
    holds,
    askingResume,
    resumePrompt,
    busy,
    committing,
    caps,
    park,
    reset,
    submit,
    file,
    approve,
  }
}
export type DialogController = UnwrapNestedRefs<ReturnType<typeof useAgentDialog>>
