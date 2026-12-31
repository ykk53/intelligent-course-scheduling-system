<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessageBox } from 'element-plus'
import {
  taskApi,
  stateLabel,
  type TaskKind,
  type TaskMode,
  type TaskReview,
  type TaskInput,
} from '@/api/services/task.service'
import { taskQuestion } from '@/utils/taskQuestion'
import { useAgentTasks } from '@/composables/useAgentTasks'
import AgentLibrary from './AgentLibrary.vue'
import AgentTaskFlow from './AgentTaskFlow.vue'
import { isTaskFlow, needsTrial } from '@/utils/taskFlow'
import AgentOperations from './AgentOperations.vue'
import AgentTaskResult from './AgentTaskResult.vue'

const props = defineProps<{
  semester: string
  username: string
  session?: string
  open: boolean
  dirty: boolean
  draft: string
  blocked: boolean
}>()
const router = useRouter()
const {
  tools,
  task,
  tasks,
  events,
  artifact,
  other,
  busy,
  active,
  offline,
  error,
  hasMore,
  candidate,
  select,
  create,
  command,
  compare,
  more,
} = useAgentTasks(props)
const library = ref<InstanceType<typeof AgentLibrary>>()
async function applied(id: string) {
  if (task.value?.flow?.gate?.requestId === id && !props.blocked && !props.dirty)
    await command('control', { action: 'RESUME' })
}
const operations = ref<InstanceType<typeof AgentOperations>>()
const visible = ref(false)
const mode = ref<TaskMode>('AUTO')
const kind = ref<TaskKind>('TRIAL')
const preferenceText = ref('')
const prefNotice = ref('')
const goal = ref('')
const nextTerms = ref<string[]>([])
const termError = ref('')
const chosenTerm = ref('')
const wantsNext = computed(
  () => visible.value && !task.value && kind.value === 'TRIAL' && goal.value.includes('下学期'),
)
watch(wantsNext, async (wanted, _, onCleanup) => {
  let cancelled = false
  onCleanup(() => {
    cancelled = true
  })
  chosenTerm.value = ''
  nextTerms.value = []
  termError.value = ''
  if (!wanted) return
  try {
    const terms = await taskApi.nextTerms()
    if (cancelled) return
    nextTerms.value = terms
    if (terms.length === 1) chosenTerm.value = terms[0]!
    if (!terms.length)
      termError.value = '未找到对应的待排学期。请先在学期设置中核对起始日期与待排状态。'
  } catch {
    if (!cancelled) termError.value = '无法读取下学期，请重新打开工作台。'
  }
})
watch(tools, async (value) => {
  mode.value = 'AUTO'
  preferenceText.value = ''
  prefNotice.value = ''
  if (!value?.enabled) return
  try {
    const preference = await taskApi.preference()
    if (tools.value === value && preference) {
      mode.value = preference.mode
      preferenceText.value = preference.trialText
    }
  } catch {
    if (tools.value === value) prefNotice.value = '偏好读取失败，本次使用默认设置'
  }
})
async function remember(remove = false) {
  const owner = props.username
  const saved = { mode: mode.value, trialText: preferenceText.value.trim() }
  try {
    await ElMessageBox.confirm(
      remove
        ? '删除账号的工作台偏好？'
        : '其他会话将使用此协作方式。试排要求保留为可选文本，需手动加入目标。',
      '个人偏好',
      { confirmButtonText: remove ? '删除' : '记住', cancelButtonText: '取消' },
    )
  } catch {
    return
  }
  if (owner !== props.username) return
  try {
    const result = remove ? await taskApi.forget() : await taskApi.remember(saved)
    if (owner !== props.username) return
    mode.value = result?.mode ?? 'AUTO'
    preferenceText.value = result?.trialText ?? ''
    prefNotice.value = remove ? '偏好已删除' : '偏好已保存'
  } catch {
    prefNotice.value = '未能更新偏好，请刷新核对'
  }
}
const scope = ref('')
const lockText = ref('')
const locks = computed(() =>
  lockText.value.trim()
    ? lockText.value
        .trim()
        .split(/[,，、\s]+/)
        .map(Number)
    : [],
)
const invalidLocks = computed(
  () => locks.value.length > 200 || locks.value.some((id) => !Number.isSafeInteger(id) || id <= 0),
)
const message = ref('')
const localAnswer = ref('')
watch([() => task.value?.id, () => task.value?.revision, () => task.value?.state], () => {
  localAnswer.value = ''
})
const acceptSaved = ref(false)
const tab = ref('result')
const modes = { AUTO: '自主执行', KEY: '关键节点协作', STEP: '逐步确认' }
const tabs = { steps: '步骤', result: '成果', actions: '干预' }
const eventNames: Record<string, string> = {
  'task.reassigned': '任务接管',
  'workflow.approval': '步骤待确认',
  'workflow.applied': '操作已核对',
  'step.started': '步骤开始',
  'step.finished': '步骤完成',
  'plan.created': '创建计划',
  'solver.progress': '求解进度',
  'approval.required': '待确认',
  'candidate.ready': '候选就绪',
  'revision.created': '建立修订',
  'input.warning': '数据提醒',
  'task.blocked': '需要处理',
  'question.answered': '追问与模拟',
  'task.paused': '暂停',
  'task.resumed': '继续',
  'baseline.changed': '正式数据已变化',
  'task.completed': '已完成',
  'task.cancelled': '已取消',
  'mode.changed': '协作方式变更',
}
const ordered = computed(() => [...events.value].reverse())
const stopped = computed(() => task.value?.applied || task.value?.state === 'CANCELLED')
const canEdit = computed(() => !stopped.value && !task.value?.undo)
const needsSaved = computed(() => props.dirty && !acceptSaved.value)
const history = computed(() => [...(task.value?.checkpoints ?? [])].reverse())
const canApprove = computed(
  () =>
    task.value?.state === 'WAITING_APPROVAL' &&
    task.value.previewId &&
    candidate.value &&
    artifact.value?.revision === task.value.revision,
)
const review = ref<TaskReview>()
const reviewError = ref('')
const reviewing = ref(false)
let reviewSeq = 0
async function checkChanges() {
  const current = task.value
  const seq = ++reviewSeq
  review.value = undefined
  reviewError.value = ''
  reviewing.value = false
  if (
    !visible.value ||
    !current ||
    current.kind !== 'TRIAL' ||
    !candidate.value ||
    current.state === 'CANCELLED'
  )
    return
  reviewing.value = true
  try {
    const result = await taskApi.review(current.id, current.revision)
    if (seq === reviewSeq) review.value = result
  } catch (e) {
    if (seq === reviewSeq) reviewError.value = e instanceof Error ? e.message : '未能核对最新位置'
  } finally {
    if (seq === reviewSeq) reviewing.value = false
  }
}
watch(
  [
    visible,
    () => task.value?.id,
    () => task.value?.revision,
    () => task.value?.state,
    () => task.value?.previewId,
    candidate,
  ],
  checkChanges,
)
const allowVariant = computed(
  () =>
    !!canApprove.value &&
    canEdit.value &&
    !needsSaved.value &&
    !props.blocked &&
    !reviewing.value &&
    review.value?.stale === false,
)
const filterTrial =
  /^(?:请)?(?:帮我)?(?:完成|进行|安排)?(?:本学期|当前学期|该学期|下学期)?(?:的)?(?:全量|自动|智能)?(?:试排|排课|排一下课|排这学期的课|排下学期的课|排下学期课)(?:[，。；,：:\s]+|$)/
watch(
  () => [props.semester, props.username, props.open],
  () => {
    visible.value = false
    lockText.value = ''
    acceptSaved.value = false
    message.value = ''
    goal.value = ''
    scope.value = ''
  },
)
watch(
  () => props.dirty,
  () => {
    acceptSaved.value = false
  },
)
watch(
  () => [task.value?.id, task.value?.revision] as const,
  ([id, rev], [oldId, oldRev]) => {
    if (id === oldId && rev === oldRev) return
    if (id !== oldId) acceptSaved.value = false
    if (task.value) {
      scope.value = task.value.className
      goal.value = task.value.goal
      lockText.value = task.value.locks.join('，')
      message.value = ''
    }
  },
)
function openNew(text = '') {
  void select('')
  visible.value = true
  tab.value = 'result'
  kind.value =
    tools.value?.trial && (!text || filterTrial.test(text) || needsTrial(text)) ? 'TRIAL' : 'REPORT'
  goal.value = text
  scope.value = ''
  lockText.value = ''
  acceptSaved.value = false
}
function routeDraft(text: string) {
  if (!tools.value?.enabled || !props.open) return false
  if (isTaskFlow(text)) {
    openNew(text)
    return true
  }
  const scoped = text.match(/^(?:本次试排|当前试排|当前任务)[，,：: ]*(.+)$/)
  const question = scoped?.[1] ?? text
  if (
    task.value?.kind === 'TRIAL' &&
    task.value.semesterCode === props.semester &&
    (scoped || /^(模拟|为什么|如果|为何)/.test(text)) &&
    (taskQuestion(question, artifact.value) ||
      /^(?:进度|查看进度|现在算到哪了|为什么这一步这么做)[？?]?$/.test(question))
  ) {
    visible.value = true
    tab.value = 'result'
    if (!busy.value) void ask(question)
    return true
  }
  if (
    tools.value.trial &&
    !filterTrial.test(text) &&
    operations.value &&
    /(?:导入|上传|新增|新建|创建|登记|删除|删掉|修改|改由|变更|停用|启用|设置|设成|锁定|解锁|移回|保存.*草稿|改为|改成|调到|安排在)/.test(
      text,
    ) &&
    /课程|教师|教学任务|学期|课表|规则|账号|用户|角色|草稿/.test(text) &&
    !/试排.*(?:规则|设置)/.test(text)
  ) {
    operations.value.open(text, tools.value.write && !/导入.*教学任务|导入.*课程/.test(text))
    return true
  }
  if (
    (tools.value.trial && filterTrial.test(text)) ||
    /(?:缺教师|未分配教师|没有分配教师|待排任务).*(?:汇总|列出|统计|原页面)/.test(text) ||
    (/(?:汇总|统计)/.test(text) && /(?:待排|未排|已排|参排|还没排|未安排教师)/.test(text))
  ) {
    openNew(text)
    return true
  }
  return false
}
defineExpose({ routeDraft })
async function start() {
  if (props.blocked || needsSaved.value || (kind.value === 'TRIAL' && invalidLocks.value)) return
  const text = goal.value.trim() || (kind.value === 'TRIAL' ? '试排' : '')
  if (!text || (wantsNext.value && !chosenTerm.value)) return
  await create(
    text,
    kind.value,
    mode.value,
    kind.value === 'TRIAL' ? scope.value.trim() : '',
    kind.value === 'TRIAL' ? locks.value : [],
    wantsNext.value ? chosenTerm.value : props.semester,
  )
}
async function simulate(input: TaskInput) {
  localAnswer.value = ''
  await command('messages', input)
}
async function ask(text: string) {
  localAnswer.value = ''
  const answer = taskQuestion(text, artifact.value)
  if (answer && 'answer' in answer) localAnswer.value = answer.answer
  else if (answer && task.value?.undo)
    localAnswer.value = '撤销预览仅用于恢复原课表，无法模拟调整。'
  else await command('messages', answer?.simulation ?? { action: 'QUESTION' })
}
async function send() {
  const text = message.value.trim()
  if (!text) return
  localAnswer.value = ''
  if (task.value?.kind === 'TRIAL' && taskQuestion(text, artifact.value)) await ask(text)
  else if (/^(先停一下|先停|暂停|停一下)[。！]?$/.test(text))
    await command('control', { action: 'PAUSE' })
  else if (/^(取消|停止并取消)[。！]?$/.test(text)) await command('control', { action: 'CANCEL' })
  else if (/^(继续|恢复)[。！]?$/.test(text)) await command('control', { action: 'RESUME' })
  else if (/^(进度|为什么|现在算到|当前状态)/.test(text)) await ask(text)
  else if (!needsSaved.value && canEdit.value && !props.blocked && task.value) {
    const current = task.value
    const revision = text.match(/^回到\s*[Rr]?(\d+)(?:重新来|重试|继续)?[。！]?$/)
    if (revision) await command('restore', { checkpointId: Number(revision[1]) })
    else if (/^(回到第二步(?:重新来)?|重新核对数据|重新试排|再试一次)[。！]?$/.test(text))
      await command('restore', { checkpointId: current.revision })
    else if (/^(刚才这个限制不要了|取消刚才的要求|撤回上一条要求)[。！]?$/.test(text)) {
      const parent = history.value.find(
        (cp) =>
          cp.revision === history.value.find((cp) => cp.revision === current.revision)?.parent,
      )
      if (!parent || !current.goal.startsWith(parent.goal + '；')) {
        error.value = '无法唯一定位刚追加的要求，请在完整目标中修改。'
        return
      }
      await command('revisions', { text: parent.goal })
    } else await command('messages', { text })
  } else return
  if (!error.value) message.value = ''
}
async function apply() {
  const t = task.value,
    c = candidate.value
  if (!canApprove.value || !t || !c || props.dirty || props.blocked) return
  await checkChanges()
  if (
    t.previewId !== task.value?.previewId ||
    !review.value ||
    review.value.stale ||
    !visible.value
  )
    return
  const warnings = artifact.value
    ? '待核对重合 ' +
      (artifact.value.overlap.units - artifact.value.overlap.acceptedPublicUnits) +
      ' 节，未登记教师 ' +
      artifact.value.missingTeachers +
      ' 项。'
    : ''
  const prompt = t.undo ? '恢复应用前的保存课表并发布新版本' : '应用当前候选并发布新版本'
  try {
    await ElMessageBox.confirm(
      `${t.semesterCode} · R${t.revision}，${prompt}。保存记录变更 ${c.formalChanges.length} 项，实际课节变更 ${c.actualSynchronization.length} 项，发布变更 ${c.publishedSynchronization.length} 项。${warnings}`,
      '确认正式变更',
      {
        type: 'warning',
        confirmButtonText: t.undo ? '确认恢复并发布' : '确认应用并发布',
        cancelButtonText: '返回核对',
      },
    )
  } catch {
    return
  }
  if (t.previewId === task.value?.previewId && !props.dirty && !props.blocked)
    await command('approve', { previewId: t.previewId, candidateHash: c.hash })
}
async function openSchedule() {
  if (!props.dirty && !(await router.push('/schedule'))) visible.value = false
}
async function locate(id: number) {
  if (props.dirty) return
  await router.push({
    name: 'import',
    query: { taskSemester: props.semester, taskCourse: String(id) },
  })
  visible.value = false
}
</script>

<template>
  <section v-if="tools?.enabled" class="task-entry">
    <div>
      <el-button type="primary" link @click="task ? (visible = true) : openNew(draft)"
        >任务工作台</el-button
      >
      <el-button link :disabled="busy" @click="openNew(draft)">新建任务</el-button>
      <el-button v-if="tools.trial" link :disabled="blocked" @click="operations?.open(draft)"
        >业务操作</el-button
      >
      <el-button v-if="tools.library" link @click="library?.open()">制度库</el-button>
    </div>
    <AgentLibrary
      v-if="tools.library"
      ref="library"
      :semester="semester"
      :username="username"
      :write="tools.write"
      :blocked="dirty || blocked"
    />
    <AgentOperations
      v-if="tools.trial"
      ref="operations"
      :semester="semester"
      :username="username"
      :dirty="dirty"
      :blocked="blocked"
      :write="tools.write"
      @applied="applied"
      @trial="openNew('试排')"
    />
    <button v-if="task" class="task-current" @click="visible = true">
      R{{ task.revision }} · {{ stateLabel[task.state] }} · {{ task.goal }}
    </button>
    <p v-else-if="error" role="alert">{{ error }}</p>

    <el-dialog
      v-model="visible"
      fullscreen
      append-to-body
      class="agent-work-dialog"
      :close-on-click-modal="false"
      title="智能助手 · 任务工作台"
    >
      <div class="task-work">
        <header>
          <strong>{{ task?.semesterCode || chosenTerm || semester }}</strong>
          <el-button
            v-if="tools.trial"
            link
            type="primary"
            :disabled="blocked || (task && task.semesterCode !== semester) || wantsNext"
            @click="operations?.open()"
            >业务操作与导入</el-button
          >
          <span v-if="task">R{{ task.revision }} · {{ stateLabel[task.state] }}</span>
          <el-select
            aria-label="切换任务"
            :model-value="task?.id"
            placeholder="历史任务"
            :disabled="busy"
            @change="select"
          >
            <el-option
              v-for="item in tasks"
              :key="item.id"
              :value="item.id"
              :label="stateLabel[item.state] + ' · ' + item.goal.slice(0, 40)"
            />
          </el-select>
          <el-button v-if="hasMore" link @click="more">更早任务</el-button>
          <el-button :disabled="busy" @click="openNew()">新建任务</el-button>
          <el-button v-if="task" link :disabled="busy" @click="select(task.id)">刷新</el-button>
        </header>
        <p v-if="offline" role="status" class="notice">
          连接中断，正在重连。上次更新
          {{ events[events.length - 1]?.at.replace('T', ' ').slice(0, 19) }}
        </p>
        <p v-if="error" role="alert" class="notice">{{ error }}</p>
        <div v-if="dirty" class="notice">
          页面有未保存修改，正式确认已禁用。
          <el-checkbox v-model="acceptSaved">仅使用已保存的数据</el-checkbox>
        </div>
        <form v-if="!task" class="create" @submit.prevent="start">
          <h2>新建任务</h2>
          <p v-if="!wantsNext">数据来自 {{ semester }} 的已保存版本。更换学期请先返回原页面。</p>
          <template v-else>
            <p v-if="termError" role="alert">{{ termError }}</p>
            <el-select
              v-else-if="nextTerms.length > 1"
              v-model="chosenTerm"
              placeholder="选择目标学期"
            >
              <el-option v-for="code in nextTerms" :key="code" :label="code" :value="code" />
            </el-select>
            <p v-else>
              {{
                chosenTerm
                  ? '下学期为 ' + chosenTerm + '，使用该学期已保存的数据，不切换系统学期。'
                  : '正在核对下学期…'
              }}
            </p>
          </template>
          <el-radio-group v-model="kind">
            <el-radio-button v-if="tools.trial" value="TRIAL">独立试排 / 综合任务</el-radio-button>
            <el-radio-button value="REPORT">只读分析</el-radio-button>
          </el-radio-group>
          <p class="notice">
            可按顺序写最多 8
            步，例如「先检查缺教师的教学任务，最后若无异常则试排」。业务变更逐项确认。<span
              v-if="tools.library"
              >输入「查制度：实验室」查看出处。</span
            >
          </p>
          <label
            >{{ kind === 'TRIAL' ? '排课目标与特殊要求' : '要分析的问题' }}
            <el-input
              v-model="goal"
              type="textarea"
              maxlength="1000"
              :rows="4"
              show-word-limit
              :placeholder="
                kind === 'TRIAL'
                  ? '试排。可补充教师禁排、课程偏好等要求'
                  : '找出本学期没有分配教师的教学任务，按班级汇总'
              "
            />
          </label>
          <label v-if="kind === 'TRIAL'"
            >只调整指定班级（可选）
            <el-input
              v-model="scope"
              maxlength="100"
              placeholder="留空为本学期全部参排课程，限定班级时保护合班课"
            />
          </label>
          <label v-if="kind === 'TRIAL'"
            >锁定已保存位置（可选）
            <el-input v-model="lockText" placeholder="输入课程编号，用逗号分隔，最多 200 项" />
            <span v-if="invalidLocks" role="alert">请输入有效的课程编号</span>
          </label>
          <label
            >协作方式
            <el-select v-model="mode"
              ><el-option v-for="(name, key) in modes" :key="key" :value="key" :label="name"
            /></el-select>
          </label>
          <p v-if="kind === 'TRIAL'">
            采用系统原有约束和时间预算。{{
              tools.write ? '正式发布需要另行确认。' : '当前仅开放试排。'
            }}
          </p>
          <el-button
            type="primary"
            native-type="submit"
            :loading="busy"
            :disabled="
              needsSaved ||
              blocked ||
              (wantsNext && !chosenTerm) ||
              (kind === 'REPORT' && !goal.trim())
            "
            >{{ kind === 'TRIAL' ? '开始试排' : '开始分析' }}</el-button
          >
          <details>
            <summary>个人偏好</summary>
            <p>仅在明确保存后记住协作方式和常用要求。</p>
            <el-input
              v-if="tools.trial"
              v-model="preferenceText"
              maxlength="500"
              placeholder="常用试排要求，如周四下午禁排"
            />
            <div class="row">
              <el-button
                v-if="kind === 'TRIAL' && preferenceText"
                :disabled="goal.length + preferenceText.length >= 1000"
                @click="goal = [goal, preferenceText].filter(Boolean).join('；')"
                >加入本次目标</el-button
              >
              <el-button @click="remember()">记住偏好</el-button>
              <el-button @click="remember(true)">删除偏好</el-button>
            </div>
            <p role="status">{{ prefNotice }}</p>
          </details>
          <details>
            <summary>当前可用工具</summary>
            <p v-for="tool in tools.tools" :key="tool.name">
              {{ tool.scope }} · {{ tool.description }}
            </p>
          </details>
        </form>
        <template v-else>
          <nav>
            <button
              v-for="(name, key) in tabs"
              :key="key"
              :aria-pressed="tab === key"
              @click="tab = key"
            >
              {{ name }}
            </button>
          </nav>
          <div class="panes">
            <aside :class="{ current: tab === 'steps' }">
              <h3>执行记录</h3>
              <ol>
                <li v-for="e in ordered" :key="e.sequence">
                  <details :open="e.type !== 'solver.progress' || e === ordered[0]">
                    <summary>
                      R{{ e.revision }} · {{ e.at.slice(11, 19) }} ·
                      {{ eventNames[e.type] || '第 ' + e.sequence + ' 条' }}
                    </summary>
                    <div>{{ e.summary }}</div>
                  </details>
                </li>
              </ol>
            </aside>
            <main :class="{ current: tab === 'result' }">
              <h2>{{ task.goal }}</h2>
              <p>
                {{ task.className ? '仅限 ' + task.className : '本学期' }} · 已保存数据
                <span v-if="task.locks.length"> · 锁定课程 #{{ task.locks.join('、#') }}</span>
              </p>
              <p v-if="candidate" class="conclusion" aria-live="polite">{{ task.summary }}</p>
              <p v-if="localAnswer" role="status" class="conclusion">{{ localAnswer }}</p>
              <p
                v-else-if="ordered[0]?.type === 'question.answered'"
                role="status"
                class="conclusion"
              >
                {{ ordered[0]?.summary }}
              </p>
              <div v-if="candidate && task.state !== 'CANCELLED'">
                <el-button link :loading="reviewing" :disabled="busy" @click="checkChanges"
                  >核对最新课表</el-button
                >
                <span v-if="review && !review.stale"
                  >与{{ task.applied ? '应用后版本' : '试排基线' }}一致</span
                >
                <p v-if="reviewError" role="alert">{{ reviewError }}</p>
                <section v-if="review?.stale" class="notice" role="alert">
                  <strong>正式数据已变化，暂停{{ task.applied ? '撤销' : '确认' }}。</strong>
                  <p>{{ review.reasons.join('、') }}</p>
                  <p>
                    原变更涉及的课程中，{{ review.conflicts.length }} 门位置有冲突，{{
                      review.unchangedTargets.length
                    }}
                    门未发现位置冲突。仍需整体复核。
                  </p>
                  <details v-if="review.unchangedTargets.length">
                    <summary>未发现位置冲突的课程</summary>
                    <p v-for="id in review.unchangedTargets" :key="id">
                      #{{ id }} {{ artifact?.names[id] }}
                    </p>
                  </details>
                  <details v-if="review.differences.length" open>
                    <summary>后续位置变化 · {{ review.differences.length }} 项</summary>
                    <p v-for="d in review.differences" :key="d.source + d.courseId">
                      {{ d.source }} · {{ d.name }} #{{ d.courseId }} · {{ d.before }} →
                      {{ d.current }}
                    </p>
                  </details>
                  <el-button
                    v-if="canEdit"
                    :disabled="busy || needsSaved || blocked"
                    @click="command('restore', { checkpointId: task.revision })"
                    >按最新数据重新试排</el-button
                  >
                  <p v-else>请核对后续变更，保留当前正式课表。</p>
                </section>
              </div>
              <AgentTaskFlow
                v-if="task.flow"
                :flow="task.flow"
                :state="task.state"
                :wrong-term="task.semesterCode !== semester"
                :blocked="busy || dirty || blocked || !tools.write"
                @open="operations?.open($event.goal, false, $event)"
              />
              <AgentTaskResult
                :editable="allowVariant"
                @variant="command('revisions', $event)"
                :task="task"
                :artifact="artifact"
                :other="other"
                :busy="busy"
                @compare="compare"
                @question="simulate"
                @locate="locate"
              />
            </main>
            <aside :class="{ current: tab === 'actions' }">
              <h3>协作与干预</h3>
              <template v-if="!stopped">
                <el-select
                  :model-value="task.mode"
                  aria-label="协作方式"
                  :disabled="busy"
                  @change="command('control', { action: 'MODE', mode: $event })"
                >
                  <el-option v-for="(name, key) in modes" :key="key" :label="name" :value="key" />
                </el-select>
                <div class="row">
                  <el-button
                    v-if="active"
                    :disabled="busy || task.state === 'PAUSING'"
                    @click="command('control', { action: 'PAUSE' })"
                    >暂停</el-button
                  >
                  <el-button
                    v-if="['PAUSED', 'FAILED', 'NEEDS_INPUT'].includes(task.state) && !task.undo"
                    type="primary"
                    :disabled="busy || needsSaved"
                    @click="command('control', { action: 'RESUME' })"
                    >继续</el-button
                  >
                  <el-button
                    v-if="task.state !== 'COMPLETED'"
                    :disabled="busy"
                    @click="command('control', { action: 'CANCEL' })"
                    >取消任务</el-button
                  >
                </div>
              </template>
              <div v-if="canApprove" class="decision">
                <p>有效至 {{ task.expiresAt?.replace('T', ' ').slice(0, 19) }}</p>
                <el-button
                  v-if="tools.write"
                  type="primary"
                  :disabled="dirty || busy || blocked || reviewing || review?.stale !== false"
                  @click="apply"
                  >{{ task.undo ? '核对撤销并发布' : '核对应用并发布' }}</el-button
                >
                <p v-else>当前仅开放试排</p>
                <el-button
                  v-if="!review?.stale"
                  link
                  :disabled="busy || needsSaved || blocked || reviewing"
                  @click="command('control', { action: 'RECHECK' })"
                  >重新核验并更新有效期</el-button
                >
              </div>
              <div v-if="task.teacherChoice && canEdit">
                <p>“{{ task.teacherChoice.alias }}”对应哪位教师？选择后以完整姓名建立修订。</p>
                <el-button
                  v-for="name in task.teacherChoice.names"
                  :key="name"
                  :disabled="busy || needsSaved || blocked"
                  @click="
                    command('revisions', {
                      text: task.goal.replace(task.teacherChoice.alias, name),
                    })
                  "
                  >{{ name }}</el-button
                >
              </div>
              <template v-if="canEdit">
                <el-input
                  v-model="message"
                  type="textarea"
                  :rows="3"
                  maxlength="1000"
                  placeholder="可补充要求、暂停、回到 R2，或问“模拟把 #1 移到周三第3节”"
                />
                <el-button class="submit" :disabled="busy || !message.trim()" @click="send"
                  >发送</el-button
                >
                <details>
                  <summary>修改完整目标或范围</summary>
                  <el-input v-model="goal" type="textarea" :rows="3" maxlength="1000" />
                  <el-input
                    v-if="task.kind === 'TRIAL'"
                    v-model="scope"
                    maxlength="100"
                    placeholder="指定班级，清空将扩大到全学期"
                  />
                  <el-input
                    v-if="task.kind === 'TRIAL'"
                    v-model="lockText"
                    placeholder="锁定已保存课位的课程编号，逗号分隔"
                  />
                  <p v-if="invalidLocks">请输入不超过 200 个有效课程编号</p>
                  <el-button
                    :disabled="busy || needsSaved || !goal.trim() || invalidLocks"
                    @click="command('revisions', { text: goal, className: scope, locks })"
                    >{{ task.className && !scope ? '扩大到全学期并重算' : '建立新修订' }}</el-button
                  >
                </details>
              </template>
              <template v-if="task.applied">
                <p>结果作业 #{{ task.resultTaskId }}</p>
                <p v-if="task.semesterCode !== semester">
                  请切换到 {{ task.semesterCode }} 查看正式课表。
                </p>
                <el-button :disabled="dirty || task.semesterCode !== semester" @click="openSchedule"
                  >打开正式课表</el-button
                >
                <el-button
                  v-if="!task.undo && tools.write"
                  :disabled="busy || dirty || blocked || reviewing || review?.stale"
                  @click="command('undo').then(checkChanges)"
                  >预览撤销</el-button
                >
              </template>
              <h3>版本历史</h3>
              <div v-for="cp in history" :key="cp.revision" class="revision">
                <b>R{{ cp.revision }}</b> {{ cp.parent ? '源自 R' + cp.parent : '' }} ·
                {{ cp.goal }}
                <div>
                  <el-button
                    v-if="cp.candidate && cp.revision !== task.revision"
                    link
                    @click="compare(cp.revision)"
                    >查看候选</el-button
                  >
                  <el-button
                    v-if="canEdit && cp.candidate && cp.revision !== task.revision"
                    link
                    :disabled="busy || needsSaved || blocked"
                    @click="command('restore', { action: 'REUSE', checkpointId: cp.revision })"
                    >复核并选用此版本</el-button
                  >
                  <el-button
                    v-if="canEdit"
                    link
                    type="primary"
                    :disabled="busy || needsSaved"
                    @click="command('restore', { checkpointId: cp.revision })"
                    >从这里重试</el-button
                  >
                </div>
              </div>
              <details v-if="other" open>
                <summary>历史 R{{ other.revision }} · 课位明细</summary>
                <p
                  v-for="p in other.candidates[0]?.placements"
                  :key="p.courseId + '-' + p.className"
                >
                  {{ other.names[p.courseId] }} · {{ p.className }} · {{ p.day }}第{{
                    p.startUnit
                  }}节
                </p>
              </details>
            </aside>
          </div>
        </template>
      </div>
    </el-dialog>
  </section>
</template>

<style scoped>
.task-entry {
  padding: 10px 20px;
  min-width: 335px;
  border-bottom: 1px solid #e7ecf4;
}
.task-entry > div,
header,
.row {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.task-entry > div {
  justify-content: space-between;
}
.task-current {
  cursor: pointer;
  background: none;
  border: none;
  color: #52647b;
  text-align: left;
  padding: 6px 0 0;
  width: 100%;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.task-work {
  display: flex;
  flex-direction: column;
  height: calc(100dvh - 83px);
  color: #33475d;
  line-height: 1.6;
  font-size: 14px;
  overflow: auto;
}
header {
  padding: 10px 16px;
  background: #f4f7fb;
  border-block: 1px solid #e1e8f0;
}
header .el-select {
  width: min(310px, 90vw);
  margin-left: auto;
}
h2,
h3 {
  line-height: 1.4;
  color: #192e46;
  margin: 0 0 12px;
  overflow-wrap: anywhere;
}
h2 {
  font-size: 22px;
}
h3 {
  font-size: 16px;
}
h3:not(:first-child) {
  margin-top: 24px;
}
.create {
  width: min(630px, 95%);
  margin: 5vh auto;
  display: grid;
  gap: 18px;
}
.create label {
  display: grid;
  gap: 6px;
}
.create p {
  margin: 0;
  color: #60738a;
}
.panes {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(220px, 23%) minmax(0, 1fr) minmax(280px, 25%);
}
.panes > * {
  overflow: auto;
  padding: 24px;
  overflow-wrap: anywhere;
}
main {
  border-inline: 1px solid #e6ecf3;
}
ol {
  padding-left: 17px;
  border-left: 1px solid #dee6ef;
  list-style: none;
}
li {
  position: relative;
  padding-bottom: 14px;
}
li:before {
  content: '';
  width: 7px;
  height: 7px;
  border-radius: 50%;
  background: #a7b9cf;
  position: absolute;
  left: -21px;
  top: 15px;
}
li:first-child:before {
  background: #206fcb;
}
summary {
  cursor: pointer;
  padding: 6px 0;
  color: #456380;
}
li summary {
  font-size: 12px;
}
.row,
.revision,
.submit,
aside .el-input,
aside .el-textarea {
  margin: 10px 0;
}
.revision,
.decision {
  padding: 12px 0;
  border-top: 1px solid #e2e9f2;
}
.notice {
  color: #854a12;
  background: #fff7e8;
  padding: 8px 16px;
  margin: 0;
}
.conclusion {
  color: #174f87;
  background: #eef6ff;
  padding: 10px;
}
nav {
  display: none;
}
@media (max-width: 940px) {
  nav {
    display: flex;
  }
  nav button {
    flex: 1;
    background: white;
    padding: 12px;
    border: 0;
    border-bottom: 2px solid #edf1f5;
  }
  nav button[aria-pressed='true'] {
    color: #206fcb;
    border-color: currentColor;
  }
  .panes {
    display: block;
  }
  .panes > * {
    display: none;
    padding: 14px;
  }
  .panes > .current {
    display: block;
  }
  header .el-select {
    margin-left: 0;
  }
}
</style>
