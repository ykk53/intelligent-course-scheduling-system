<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessageBox } from 'element-plus'
import {
  operationApi as api,
  type ImportDrift,
  type OperationTool,
  type Target,
  type OperationView,
  type Recent,
} from '@/api/services/operation.service'
import {
  choices,
  display,
  fieldText,
  items,
  suggestedFields,
  formFields,
} from '@/utils/operationFields'
import { createRequestId } from '@/utils/requestId'
import type { TaskGate } from '@/api/services/task.service'
import AgentImportReport from './AgentImportReport.vue'

const props = defineProps<{
  semester: string
  username: string
  dirty: boolean
  blocked: boolean
  write: boolean
}>()
const emit = defineEmits<{ trial: []; applied: [key: string] }>()
const gate = ref<TaskGate>()
const visible = ref(false)
const tools = ref<OperationTool[]>([])
const recent = ref<Recent[]>([])
const targets = ref<Target[]>([])
const selected = ref('')
const goal = ref('')
const fields = ref<Record<string, string>>({})
const password = ref('')
const file = ref<File>()
const busy = ref(false)
const error = ref('')
const result = ref<OperationView>()
const drift = ref<ImportDrift>()
const canVerify = computed(
  () => result.value?.action === 'IMPORT' && ['PAUSED', 'PENDING'].includes(result.value.status),
)
const countNames: Record<string, string> = {
  replaceCourses: '将替换的普通课程',
  preservePublic: '保留的公共课',
  savedPositions: '已保存位置',
  lessons: '实际课节',
  plans: '发布方案',
  exports: '导出记录',
  drafts: '草稿',
}
const tool = computed(() => tools.value.find((t) => t.action === selected.value))
const needsFile = computed(() =>
  ['HISTORY_IMPORT', 'PUBLIC_IMPORT', 'IMPORT'].includes(selected.value),
)
const requiresOriginal = computed(
  () => selected.value !== 'IMPORT' && needsFile.value && result.value?.status === 'PENDING',
)
const status: Record<string, string> = {
  PENDING: '待确认',
  APPLIED: '已执行',
  CANCELLED: '已取消',
  EXPIRED: '已过期',
  RUNNING: '独立试排中',
  PAUSED: '已暂停',
  BLOCKED: '无法执行',
}
const title = (code: string) => tools.value.find((t) => t.action === code)?.label ?? code
const changes = computed(() => [result.value?.preview.before, result.value?.preview.after])
let generation = 0
let timer: number | undefined
let key = ''
function reset() {
  generation++
  clearTimeout(timer)
  drift.value = undefined
  result.value = undefined
  file.value = undefined
  fields.value = {}
  targets.value = []
  password.value = ''
  busy.value = false
  error.value = ''
  key = ''
}
function close() {
  gate.value = undefined
  reset()
  visible.value = false
  goal.value = ''
  selected.value = ''
  recent.value = []
  tools.value = []
}
watch(() => [props.semester, props.username, props.write], close)
onBeforeUnmount(close)
async function run(job: (stamp: number) => Promise<void>) {
  if (busy.value) return
  const stamp = generation
  busy.value = true
  error.value = ''
  try {
    await job(stamp)
  } catch (e) {
    if (stamp === generation)
      error.value = e instanceof Error ? e.message : '请求失败，请重新载入操作记录核对'
  } finally {
    if (stamp === generation) busy.value = false
  }
}
async function history(stamp: number) {
  if (gate.value) return
  const list = await api.recent(props.semester)
  if (stamp === generation) recent.value = list
}
async function setup(stamp: number, action: string, values: Record<string, string> = {}) {
  selected.value = action
  const prepared = suggestedFields(values, tool.value?.fields ?? [])
  fields.value = prepared.fields
  if (prepared.unresolved.length) error.value = '请手动选择' + prepared.unresolved.join('、')
  if (tool.value?.fields.includes('id')) {
    const options = await api.targets(action, props.semester)
    if (stamp === generation) {
      targets.value = options
      if (values.id && !options.some((t) => String(t.id) === values.id)) {
        delete fields.value.id
        error.value = '编号不在可选对象中，请核对'
      }
    }
  }
}
function choose(action: string) {
  reset()
  void run((stamp) => setup(stamp, action))
}
function recognize() {
  if (!goal.value.trim() || busy.value) return
  reset()
  void run(propose)
}
async function propose(stamp: number) {
  const plan = await api.plan(goal.value.trim())
  if (stamp !== generation) return
  if (!tools.value.some((t) => t.action === plan.action)) throw new Error('当前没有该工具的权限')
  if (gate.value && plan.action !== gate.value.action)
    throw new Error('识别结果与本步骤不一致，请手动填写')
  await setup(stamp, plan.action, plan.fields)
}
function open(text = '', parse = false, step?: TaskGate) {
  close()
  gate.value = step
  visible.value = true
  goal.value = text
  void run(async (stamp) => {
    const data = await api.tools()
    if (stamp !== generation) return
    tools.value = data
    if (step) {
      if (!data.some((t) => t.action === step.action)) throw new Error('当前没有该操作的权限')
      const prior = await api.byRequest(step.requestId)
      if (stamp !== generation) return
      if (prior) {
        accept(prior, stamp)
        return
      }
      await setup(stamp, step.action)
      return
    }
    await history(stamp)
    if (stamp !== generation) return
    if (parse && props.write) await propose(stamp)
    else await setup(stamp, 'IMPORT')
  })
}
defineExpose({ open })
function accept(view: OperationView, stamp: number) {
  if (stamp !== generation || view.semesterCode !== props.semester) return
  drift.value = undefined
  result.value = view
  selected.value = view.action
  if (view.status === 'RUNNING') {
    clearTimeout(timer)
    const pending = result.value
    timer = window.setTimeout(async () => {
      if (stamp !== generation || result.value !== pending) return
      try {
        const fresh = await api.get(view.id)
        if (stamp === generation && result.value === pending) {
          accept(fresh, stamp)
          if (fresh.status !== 'RUNNING') await history(stamp)
        }
      } catch {
        if (stamp === generation && result.value === pending)
          error.value = '进度读取失败，请从操作记录重新打开'
      }
    }, 2500)
  }
}
function reopen(id: string) {
  reset()
  void run(async (stamp) => accept(await api.get(id), stamp))
}
function attach(event: Event) {
  file.value = (event.target as HTMLInputElement).files?.[0]
  key = ''
}
function preview() {
  const data = formFields(fields.value)
  key = gate.value?.requestId || key || createRequestId()
  void run(async (stamp) => {
    accept(await api.preview(props.semester, key, selected.value, data, file.value), stamp)
    await history(stamp)
  })
}
watch(
  fields,
  () => {
    key = ''
  },
  { deep: true },
)
async function verifyImport(stamp: number, view: OperationView) {
  const status = await api.verify(view)
  if (stamp !== generation || result.value !== view) return false
  drift.value = status
  return !status.stale
}
function verify() {
  const view = result.value
  if (view && canVerify.value)
    void run(async (stamp) => {
      await verifyImport(stamp, view)
    })
}
function control(action: 'pause' | 'resume') {
  const view = result.value
  if (!view || view.action !== 'IMPORT') return
  void run(async (stamp) => {
    if (action === 'resume' && !(await verifyImport(stamp, view))) return
    const updated = await api.control(view, action)
    if (stamp !== generation) return
    clearTimeout(timer)
    accept(updated, stamp)
    await history(stamp)
  })
}
async function decide(confirm: boolean) {
  const view = result.value
  const owner = generation
  if (!view) return
  if (confirm) {
    if (view.action === 'IMPORT') {
      let valid = false
      await run(async (stamp) => {
        valid = await verifyImport(stamp, view)
      })
      if (!valid || owner !== generation || result.value !== view) return
    }
    try {
      await ElMessageBox.confirm(
        view.action === 'IMPORT'
          ? '仅导入这批有效任务，将清理预览中列出的课表、方案及导出记录。此操作不能自动撤销。'
          : '将执行「' + title(view.action) + '」。请核对变更范围及对象，此操作不能自动撤销。',
        (tool.value?.scope === '全系统' ? '全系统' : props.semester) + ' · 确认写入',
        {
          confirmButtonText: '确认执行',
          cancelButtonText: '返回核对',
          type: 'warning',
          closeOnClickModal: false,
        },
      )
    } catch {
      return
    }
  }
  if (
    owner !== generation ||
    result.value !== view ||
    (confirm && (props.dirty || !props.write || props.blocked))
  )
    return
  void run(async (stamp) => {
    const secret = password.value
    password.value = ''
    const updated = await api.decide(
      view,
      confirm,
      secret,
      requiresOriginal.value ? file.value : undefined,
    )
    if (stamp !== generation) return
    clearTimeout(timer)
    accept(updated, stamp)
    if (updated.status === 'APPLIED') {
      if (gate.value) {
        const id = gate.value.requestId
        close()
        emit('applied', id)
      }
      window.dispatchEvent(
        new CustomEvent('agent-schedule-updated', {
          detail: { semester: props.semester, taskId: view.id, operation: view.action },
        }),
      )
    }
    await history(stamp)
  })
}
function returnToTask() {
  if (!gate.value) return
  const id = gate.value.requestId
  close()
  emit('applied', id)
}
function nextTrial() {
  close()
  emit('trial')
}
</script>

<template>
  <el-dialog
    v-model="visible"
    title="助手 · 业务操作"
    width="min(920px, 96vw)"
    top="5vh"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    @close="close"
  >
    <div class="operations">
      <div class="bar">
        <strong>{{ semester }}</strong>
        <span v-if="gate">当前步骤 · {{ gate.goal }}</span>
        <el-button
          v-if="
            gate && result && ['APPLIED', 'CANCELLED', 'EXPIRED', 'BLOCKED'].includes(result.status)
          "
          @click="returnToTask"
          >返回任务核对</el-button
        >
        <el-select
          v-if="!gate"
          placeholder="最近操作"
          aria-label="最近操作"
          :model-value="recent.some((row) => row.id === result?.id) ? result?.id : undefined"
          :disabled="busy"
          @change="reopen"
        >
          <el-option
            v-for="r in recent"
            :key="r.id"
            :value="r.id"
            :label="r.createdAt.slice(5, 16) + ' · ' + title(r.action) + ' · ' + status[r.status]"
          />
        </el-select>
        <el-button v-if="!gate" :disabled="busy" @click="choose('IMPORT')">新操作</el-button>
      </div>
      <p v-if="error" role="alert">{{ error }}</p>
      <div v-if="!result" class="form">
        <div v-if="write" class="bar">
          <el-input
            v-model="goal"
            placeholder="例如，将课程编号 18 的总学时改为 32。请勿输入密码"
            :disabled="busy"
            maxlength="500"
            @keyup.enter="recognize"
          />
          <el-button :disabled="busy || !goal.trim()" @click="recognize">识别操作</el-button>
        </div>
        <label
          >业务操作
          <el-select
            :model-value="selected"
            filterable
            :disabled="busy || !!gate"
            aria-label="业务操作"
            @change="choose"
          >
            <el-option
              v-for="t of tools"
              :key="t.action"
              :value="t.action"
              :label="t.label + ' · ' + t.scope"
            />
          </el-select>
        </label>
        <p v-if="selected === 'IMPORT'">
          沿用当前账号和学期的留学生过滤、校区填充与年级设置。确认前请核对导入范围和试排范围。文件不发送给模型。
        </p>
        <p v-else-if="selected === 'HISTORY_IMPORT'">仅支持历史学期，确认将覆盖该学期历史课表。</p>
        <p v-else-if="selected === 'PUBLIC_IMPORT'">
          需先导入教学任务。沿用本学期的留学生过滤设置，并过滤与教学任务同名的课程。
        </p>
        <p v-else>请核对对象和字段。编辑时留空的字段保持原值，新增账号只在确认时填写初始密码。</p>
        <div v-if="!needsFile" class="fields">
          <label v-for="k of tool?.fields" :key="k" :class="{ wide: k === 'id' }"
            >{{ fieldText[k] || k }}
            <el-select
              v-if="k === 'id'"
              v-model="fields[k]"
              filterable
              clearable
              :disabled="busy"
              placeholder="按编号或名称查找"
            >
              <el-option
                v-for="item of targets"
                :key="item.id"
                :value="String(item.id)"
                :label="item.id + ' · ' + item.name"
              />
            </el-select>
            <el-select v-else-if="choices[k]" v-model="fields[k]" clearable :disabled="busy">
              <el-option v-for="[v, label] of choices[k]" :key="v" :value="v" :label="label" />
            </el-select>
            <el-input
              v-else
              v-model="fields[k]"
              :aria-label="fieldText[k]"
              maxlength="255"
              :disabled="busy"
            />
          </label>
        </div>
        <input
          v-if="needsFile"
          :key="selected"
          type="file"
          accept=".xls,.xlsx"
          :disabled="busy"
          @change="attach"
        />
        <div class="actions">
          <el-button
            type="primary"
            :loading="busy"
            :disabled="!tool || (needsFile && !file) || blocked"
            @click="preview"
          >
            {{ selected === 'IMPORT' ? '预检并独立试排' : '生成变更预览' }}
          </el-button>
        </div>
      </div>
      <template v-else>
        <h3>{{ title(result.action) }} · {{ status[result.status] }}</h3>
        <AgentImportReport v-if="result.action === 'IMPORT'" :data="result.preview" />
        <section v-else class="diff">
          <article v-for="(part, i) in changes" :key="i">
            <strong>{{ i ? '拟执行' : '当前内容' }}</strong>
            <div v-for="[k, v] of items(part)" :key="k">
              <span>{{ fieldText[k] ?? k }}</span>
              <details v-if="Array.isArray(v) && v.length > 2">
                <summary>展开 {{ v.length }} 项</summary>
                <p v-for="(row, index) in v" :key="index">{{ display(row) }}</p>
              </details>
              <b v-else>{{ display(v) }}</b>
            </div>
          </article>
        </section>
        <p v-if="result.status === 'EXPIRED' && result.action === 'IMPORT'">
          该预检已过期，请重新上传文件。原操作无法恢复或确认。
        </p>
        <section v-if="result.receipt && !drift?.stale" class="receipt" role="status">
          {{ display(result.receipt) }}
        </section>
        <aside v-if="canVerify && drift?.stale" class="changed" role="alert">
          <strong>数据已变化，请重新上传文件预检</strong>
          <p v-if="drift.changes.length">变化范围为 {{ drift.changes.join('、') }}</p>
          <ul v-if="drift.counts.length">
            <li v-for="c in drift.counts" :key="c.key">
              {{ countNames[c.key] || c.key }}　{{ c.before }} → {{ c.current }}
            </li>
          </ul>
          <el-button v-if="!gate" @click="choose('IMPORT')" :disabled="busy"
            >重新上传预检</el-button
          >
        </aside>
        <p v-else-if="canVerify && drift" role="status">最近一次核对时，数据与预检时一致。</p>
        <p v-if="result.status === 'PAUSED' && !drift?.stale">
          请在 {{ result.expiresAt.slice(0, 19) }} 前恢复。恢复后重新求解，原文件无需重复上传。
        </p>
        <p v-if="result.status === 'PENDING' && !drift?.stale">
          确认有效期至 {{ result.expiresAt.slice(0, 19) }}。每份预览只执行一次，提交后不能自动撤销。
        </p>
        <p v-if="dirty" role="alert">有未保存的排课编辑。请先保存或处理后再确认。</p>
        <p v-if="!write">当前仅开放预检和独立试排。</p>
        <label v-if="result.action === 'USER_CREATE' && result.status === 'PENDING'"
          >初始密码
          <el-input
            v-model="password"
            type="password"
            autocomplete="new-password"
            placeholder="至少 10 个字符、最多 72 字节"
          />
        </label>
        <label v-if="requiresOriginal"
          >{{ file ? '已选择 ' + file.name + '，可更换原文件' : '重新选择原始文件以核验内容' }}
          <input type="file" accept=".xls,.xlsx" @change="attach"
        /></label>
        <div class="actions">
          <el-button v-if="canVerify" :disabled="busy" @click="verify">核对数据变化</el-button>
          <el-button
            v-if="result.action === 'IMPORT' && result.status === 'RUNNING'"
            :disabled="busy"
            @click="control('pause')"
            >暂停试排</el-button
          >
          <el-button
            v-if="result.action === 'IMPORT' && result.status === 'PAUSED'"
            :disabled="busy || blocked || drift?.stale"
            type="primary"
            @click="control('resume')"
            >恢复试排</el-button
          >
          <el-button
            v-if="['PENDING', 'RUNNING', 'PAUSED'].includes(result.status)"
            :disabled="busy"
            @click="decide(false)"
            >取消本次操作</el-button
          >
          <el-button
            v-if="result.status === 'PENDING' && write"
            type="primary"
            :disabled="
              busy ||
              dirty ||
              drift?.stale ||
              blocked ||
              (requiresOriginal && !file) ||
              (result.action === 'USER_CREATE' && !password)
            "
            @click="decide(true)"
            >核对并确认</el-button
          >
          <el-button
            v-if="!gate && result.status === 'APPLIED' && result.action === 'IMPORT'"
            type="primary"
            @click="nextTrial"
            >用已导入数据新建试排</el-button
          >
        </div>
      </template>
    </div>
  </el-dialog>
</template>

<style scoped>
.changed {
  margin-top: 16px;
  padding: 12px 16px;
  border-left: 3px solid var(--el-color-warning);
  background: var(--el-color-warning-light-9);
}
.changed p,
.changed li {
  color: var(--el-text-color-primary);
}

.operations {
  max-height: 74vh;
  overflow: auto;
  color: var(--el-text-color-primary);
  line-height: 1.55;
  padding: 0 10px 8px;
}
.bar,
.actions {
  display: flex;
  gap: 12px;
  align-items: center;
}
.bar {
  margin-bottom: 18px;
}
.bar strong {
  white-space: nowrap;
}
.actions {
  justify-content: flex-end;
  flex-wrap: wrap;
  margin-top: 20px;
}
.fields,
.diff {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}
label {
  display: grid;
  gap: 5px;
}
.wide {
  grid-column: 1/-1;
}
.diff article {
  background: var(--el-fill-color-light);
  padding: 14px;
  overflow-wrap: anywhere;
}
.diff article > div {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  border-top: 1px solid var(--el-border-color-lighter);
  padding: 7px 0;
}
.diff span,
p {
  color: var(--el-text-color-secondary);
}
.diff b {
  font-weight: 500;
}
.diff details {
  min-width: 0;
}
.diff summary {
  cursor: pointer;
}
[role='alert'] {
  color: var(--el-color-danger);
}
.receipt {
  margin-top: 12px;
  max-height: 150px;
  overflow: auto;
  overflow-wrap: anywhere;
  color: var(--el-color-primary);
}
@media (max-width: 640px) {
  .fields,
  .diff {
    grid-template-columns: 1fr;
  }
  .bar {
    flex-wrap: wrap;
  }
  .bar .el-select {
    flex: 1;
    min-width: 130px;
  }
}
</style>
