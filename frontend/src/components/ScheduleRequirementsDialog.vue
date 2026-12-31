<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { FIX_IMPORTED_POSITION, PRESERVE_IMPORTED_POSITION } from '@/utils/schedulePriority'
import * as api from '@/api/services/requirements.service'
import { createRequestId } from '@/utils/requestId'
import type { EditableRequirement, PreparePayload, RequirementChange, RequirementPreparation, RequirementKind, Relaxation, Suggestion } from '@/api/services/requirements.service'

const props = defineProps<{ modelValue: boolean; payload: PreparePayload | null; storageKey: string; resume?: boolean }>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  started: [value: { taskId: string; preparation: RequirementPreparation }]
  restored: [text: string]
}>()
const preparation = ref<RequirementPreparation | null>(null)
const importedPositionFirst = computed(() => preparation.value?.snapshot.policyVersion === 'imported-position-first-requirements-v4')
const preserveBeforeOverlap = computed(() => preparation.value?.snapshot.run.constraints?.includes(PRESERVE_IMPORTED_POSITION) === true)
const fixedImportedPositions = computed(() => preparation.value?.snapshot.run.constraints?.includes(FIX_IMPORTED_POSITION) === true)
const leadingGapFirst = computed(() => importedPositionFirst.value || preparation.value?.snapshot.policyVersion === 'leading-gap-first-requirements-v3')
const overlapFirst = computed(() => leadingGapFirst.value || preparation.value?.snapshot.policyVersion === 'overlap-first-requirements-v2')
const edits = ref<EditableRequirement[]>([])
const busy = ref(false)
const error = ref('')
const manual = ref(false)
const manualRules = ref<Suggestion[]>([])
const relaxationEdits = ref<Relaxation[]>([])
const manualRelaxations = ref<Record<number, RequirementKind | null>>({})
let generation = 0
let emitted = ''
const priorities = { MUST: '必须满足', SPECIAL: '本次优先', REGULAR: '一般偏好' }
const kinds = { FORBID_TIME: '禁止在这些时段排课', ALLOW_TIME_ONLY: '只允许在这些时段排课', PREFER_TIME: '时间偏好', SAME_COURSE_DAY: '同课程尽量同天', CONSECUTIVE: '同教师同课程连排', DAILY_BALANCE: '班级每日课量均衡', INTRA_PART_GAP: '班级同段少空隙' }
const parts = { MORNING: '上午', AFTERNOON: '下午', EVENING: '晚上', ALL: '全天', PERIODS: '指定节次' }
const days = ['周一', '周二', '周三', '周四', '周五']
const fragments = computed(() => (props.payload?.run.specialRequirements || '').split(/(?<=[，,；;。\n])/).map(s => s.trim()).filter(Boolean))
const dirty = computed(() => JSON.stringify(edits.value) !== JSON.stringify(preparation.value?.snapshot.rules || [])
  || JSON.stringify(relaxationEdits.value) !== JSON.stringify(preparation.value?.snapshot.relaxations || []))
const ready = computed(() => preparation.value?.status === 'READY' && !dirty.value && !busy.value)
function message(e: unknown) { return e instanceof Error ? e.message : '特殊要求处理失败，输入和工作台已保留' }
function isTime(kind: string) { return ['FORBID_TIME', 'ALLOW_TIME_ONLY', 'PREFER_TIME'].includes(kind) }
function direction(rule: EditableRequirement) { return rule.suggestion.direction || (rule.suggestion.kind === 'FORBID_TIME' ? 'AVOID' : 'PREFER') }
function effectiveKind(rule: EditableRequirement) {
  return isTime(rule.suggestion.kind) ? rule.priorityClass === 'MUST' ? direction(rule) === 'AVOID' ? 'FORBID_TIME' : 'ALLOW_TIME_ONLY' : 'PREFER_TIME' : rule.suggestion.kind
}
function affectedTasks(rule: EditableRequirement) {
  const snapshot = preparation.value?.snapshot
  const ids = new Set(snapshot?.candidates.find(c => c.ref === rule.scopeRef)?.courseIds || [])
  return snapshot?.candidates.filter(c => c.type === 'TASK' && c.courseIds.some(id => ids.has(id))) || []
}
function apply(next: RequirementPreparation) {
  if (!next?.preparationId || !Number.isSafeInteger(next.revision) || !next.snapshot?.timeRules || !Array.isArray(next.snapshot.rules)
    || next.snapshot.run.semester !== props.payload?.run.semester) throw new Error('准备记录缺少有效版本或学期不匹配')
  preparation.value = next
  edits.value = structuredClone(next.snapshot.rules)
  relaxationEdits.value = structuredClone(next.snapshot.relaxations)
  const old = saved()
  localStorage.setItem(props.storageKey, JSON.stringify({ preparationId: next.preparationId,
    requestId: old?.preparationId === next.preparationId ? old.requestId : undefined }))
  emit('restored', next.snapshot.sourceText)
}
function saved(): { preparationId: string; requestId?: string } | null {
  try {
    const raw: unknown = JSON.parse(localStorage.getItem(props.storageKey) || 'null')
    return raw && typeof raw === 'object' && 'preparationId' in raw && typeof raw.preparationId === 'string'
      ? { preparationId: raw.preparationId, requestId: 'requestId' in raw && typeof raw.requestId === 'string' ? raw.requestId : undefined } : null
  } catch { return null }
}
function finish(taskId: string, next: RequirementPreparation) {
  if (emitted === taskId) return
  emitted = taskId
  emit('started', { taskId, preparation: next })
  emit('update:modelValue', false)
}
async function prepare(useSaved = false, useManual = false) {
  if (!props.payload || busy.value) return
  const turn = ++generation
  busy.value = true; error.value = ''
  if (!useSaved) { preparation.value = null; edits.value = []; relaxationEdits.value = [] }
  try {
    const old = useSaved ? saved() : null
    const response = old ? await api.getRequirementPreparation(old.preparationId) : await api.prepareRequirements({
      ...props.payload,
      manualRules: useManual ? { rules: manualRules.value.filter((_, index) => !manualRelaxations.value[index]).map(r => ({ ...r,
        direction: r.kind === 'FORBID_TIME' ? 'AVOID' : r.kind === 'ALLOW_TIME_ONLY' ? 'PREFER' : r.direction,
        windows: isTime(r.kind) ? r.windows : [] })), relaxations: manualRules.value.flatMap((rule, index) => {
          const kind = manualRelaxations.value[index]
          return kind ? [{ kind, choice: 'LOWER' as const, evidenceText: rule.evidenceText, reason: '用户手工选择放宽' }] : []
        }),
        coverage: fragments.value.map(text => ({ text, status: 'MAPPED', reason: '用户手工映射，待清单确认' })) } : undefined,
    })
    if (turn !== generation || !props.modelValue) return
    if (response.code !== 0 || !response.data) throw new Error(response.message || '特殊要求准备失败')
    apply(response.data)
    if (response.data.status === 'CONSUMED' && response.data.taskId) finish(response.data.taskId, response.data)
  } catch (e) { if (turn === generation) error.value = message(e) }
  finally { if (turn === generation) busy.value = false }
}
function changes(): RequirementChange[] {
  return edits.value.map(r => ({ ruleId: r.id, scopeRef: r.scopeRef, priorityClass: r.priorityClass,
    weightStrength: r.priorityClass === 'MUST' ? null : r.weightStrength, windows: r.windows }))
}
async function saveChanges() {
  if (!preparation.value || busy.value) return
  busy.value = true; error.value = ''
  try {
    const regularWeightChoices = Object.fromEntries(relaxationEdits.value.map(r => [r.kind, r.choice]))
    const response = await api.reviseRequirements(preparation.value.preparationId, preparation.value.revision, changes(), false, regularWeightChoices)
    if (response.code !== 0 || !response.data) throw new Error(response.message || '要求修改失败')
    apply(response.data)
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
async function confirm() {
  const current = preparation.value
  if (!current || !ready.value) return
  busy.value = true; error.value = ''
  try {
    const requestId = saved()?.requestId || createRequestId()
    localStorage.setItem(props.storageKey, JSON.stringify({ preparationId: current.preparationId, requestId }))
    const response = await api.consumeRequirements(current, requestId)
    if (response.code !== 0 || !response.data?.taskId) throw new Error(response.message || '确认启动失败')
    const verified = await api.getRequirementPreparation(current.preparationId)
    if (verified.code !== 0 || !verified.data || verified.data.taskId !== response.data.taskId) throw new Error('任务已提交，请查询准备记录恢复状态')
    apply(verified.data); finish(response.data.taskId, verified.data)
  } catch (e) {
    error.value = message(e)
    // The response may be lost after commit. A read can prove consumption; it never starts a second solve.
    try {
      const recovered = await api.getRequirementPreparation(current.preparationId)
      if (recovered.code === 0 && recovered.data?.status === 'CONSUMED' && recovered.data.taskId) {
        apply(recovered.data); finish(recovered.data.taskId, recovered.data)
      }
    } catch { /* Keep the request ID for an explicit retry or refresh. */ }
  } finally { busy.value = false }
}
async function cancel() {
  if (busy.value) return
  busy.value = true; error.value = ''
  try {
    if (preparation.value && !['CONSUMED', 'CANCELLED'].includes(preparation.value.status)) {
      const response = await api.reviseRequirements(preparation.value.preparationId, preparation.value.revision, [], true)
      if (response.code !== 0) throw new Error(response.message || '取消准备失败')
    }
    localStorage.removeItem(props.storageKey); emit('update:modelValue', false)
  } catch (e) { error.value = message(e) }
  finally { busy.value = false }
}
function manualEntry() {
  manual.value = true
  manualRelaxations.value = {}
  manualRules.value = fragments.value.map(text => ({ kind: 'PREFER_TIME', direction: 'AVOID', scopeType: 'ALL', objectText: '',
    windows: [{ dayOfWeek: 1, part: 'MORNING', startPeriod: null, endPeriod: null }], priorityClass: null,
    weightStrength: null, evidenceText: text, reason: '用户手工录入，待清单确认' }))
}
watch(() => props.modelValue, open => {
  if (!open) { generation++; return }
  preparation.value = null; edits.value = []; manual.value = false; emitted = ''; error.value = ''
  void prepare(props.resume)
})
onBeforeUnmount(() => generation++)
</script>

<template>
  <el-dialog :model-value="modelValue" title="确认本次排课要求" width="1060px" append-to-body
    :close-on-click-modal="false" :close-on-press-escape="false" :show-close="false">
    <p>必须满足的要求按硬规则执行；{{ fixedImportedPositions ? '本次课表内的任务表已排专业课位置作为硬约束，随后减少课程重合、满足其他偏好；存在硬冲突时无法完成排课' : preserveBeforeOverlap ? '先尽量保持任务表已排课位置，再减少课程重合，随后避免时段首空一节、满足本次优先要求，再避免中间空一节；结果可能保留重合候选' : importedPositionFirst ? '先消除课程重合，再尽量保持任务表已排课位置，随后避免时段首空一节、满足本次优先要求，再避免中间空一节；首空两节及以上允许' : leadingGapFirst ? '先消除课程重合，再避免时段首空一节，随后满足本次优先要求，再避免中间空一节；首空两节及以上允许' : overlapFirst ? '先消除课程重合，再满足本次优先要求；其后按常规偏好排课' : '本次优先高于全部常规偏好；一般偏好保持常规顺序' }}。{{ fixedImportedPositions ? '普通已排课程及公共课继续保位；回池课程仍参与排课，本次固定不改变原有锁定状态。' : importedPositionFirst ? '普通已排课程及公共课保持固定位置；已解锁的任务表已排课参与自动排课。' : '已排课程保持固定位置。' }}</p>
    <p v-if="busy" role="status">正在处理，请稍候…</p>
    <el-alert v-if="error" :title="error" type="error" :closable="false" />
    <template v-if="preparation">
      <p>清单版本 {{ preparation.revision }} · 有效期至 {{ preparation.expiresAt.replace('T', ' ') }}</p>
      <el-alert v-if="['EXPIRED', 'INVALIDATED', 'CANCELLED'].includes(preparation.status)" title="此清单已失效，请重新准备并确认。原输入和工作台安排保留。" type="warning" :closable="false" />
      <ul v-if="preparation.snapshot.issues.length" class="requirements-issues"><li v-for="issue in preparation.snapshot.issues" :key="issue">{{ issue }}</li></ul>
      <div v-for="(rule, index) in edits" :key="rule.id" class="requirement-row">
        <p><strong>{{ index + 1 }}. {{ rule.suggestion.evidenceText }}</strong></p>
        <p class="requirement-basis">建议：{{ rule.priorityOrigin === 'SERVER_DEFAULT' && rule.priorityClass !== 'MUST' ? '未说明重要性，默认建议本次优先' : rule.suggestedPriority ? priorities[rule.suggestedPriority] : rule.priorityClass === 'MUST' && rule.suggestion.kind !== 'PREFER_TIME' ? '按禁排或限定时间规则建议必须满足' : '未说明重要性，默认建议本次优先' }}。<span v-if="rule.priorityOrigin !== 'SERVER_DEFAULT'">{{ rule.suggestion.reason }}</span><span v-if="rule.priorityOrigin === 'USER_EDIT'"> · 已由用户修改</span></p>
        <div class="requirement-fields">
          <label>作用范围
            <el-select v-model="rule.scopeRef" filterable :aria-label="`规则${index + 1}对象`" :disabled="busy">
              <el-option v-for="candidate in preparation.snapshot.candidates" :key="candidate.ref" :value="candidate.ref" :label="candidate.label" />
            </el-select>
          </label>
          <label>最终类别
            <el-select v-model="rule.priorityClass" :aria-label="`规则${index + 1}类别`" :disabled="busy">
              <el-option v-for="(label, value) in priorities" :key="value" :value="value" :label="label" :disabled="value === 'MUST' && !isTime(rule.suggestion.kind)" />
            </el-select>
          </label>
        </div>
        <p>{{ kinds[effectiveKind(rule)] }}<span v-if="effectiveKind(rule) === 'PREFER_TIME'">（{{ direction(rule) === 'AVOID' ? '尽量避开' : '尽量安排' }}）</span> · {{ rule.priorityClass === 'MUST' ? '不满足则不发布结果' : rule.priorityClass === 'SPECIAL' ? fixedImportedPositions ? '先满足已排专业课位置固定等硬规则，再减少重合、避免首空一节，随后满足此要求' : preserveBeforeOverlap ? '先尽量保持任务表已排课位置、减少重合、避免首空一节，再满足此要求' : importedPositionFirst ? '先消除重合、尽量保持任务表已排课位置、避免首空一节，再满足此要求' : leadingGapFirst ? '先消除重合、避免首空一节，再满足此要求；随后避免中间空一节' : overlapFirst ? '先消除重合，再满足此要求；高于其余常规偏好' : '高于常规偏好，仅次于硬规则' : '按对应常规层执行；普通周五避开低于教师偏好' }}</p>
        <template v-if="isTime(rule.suggestion.kind)">
          <div v-for="(window, n) in rule.windows" :key="n" class="window-fields">
            <el-select v-model="window.dayOfWeek" :aria-label="`规则${index + 1}窗口${n + 1}星期`" :disabled="busy"><el-option v-for="(day, d) in days" :key="day" :value="d + 1" :label="day" /></el-select>
            <el-select v-model="window.part" :aria-label="`规则${index + 1}窗口${n + 1}时段`" :disabled="busy" @change="window.startPeriod = null; window.endPeriod = null"><el-option v-for="(label, part) in parts" :key="part" :value="part" :label="label" /></el-select>
            <template v-if="window.part === 'PERIODS'"><el-input-number v-model="window.startPeriod" :min="1" :max="18" aria-label="起始节次" /><el-input-number v-model="window.endPeriod" :min="1" :max="18" aria-label="结束节次" /></template>
            <el-button :disabled="busy" @click="rule.windows.splice(n, 1)">移除窗口</el-button>
          </div>
          <el-button :disabled="busy || rule.windows.length >= 20" @click="rule.windows.push({ dayOfWeek: 1, part: 'MORNING', startPeriod: null, endPeriod: null })">添加时间窗口</el-button>
        </template>
        <p>受影响任务：{{ preparation.snapshot.candidates.find(c => c.ref === rule.scopeRef)?.courseIds.length ?? 0 }} 个；合班的所有关联班级共同受限。</p>
        <details><summary>查看受影响教学任务与合班</summary><el-scrollbar max-height="240px"><ul><li v-for="task in affectedTasks(rule)" :key="task.ref">{{ task.label }}</li></ul></el-scrollbar></details>
        <details v-if="rule.priorityClass !== 'MUST'"><summary>层内取舍档位</summary>
          <el-select v-model="rule.weightStrength" :aria-label="`规则${index + 1}档位`" :disabled="busy"><el-option label="普通" value="NORMAL" /><el-option label="加强" value="STRONG" /><el-option label="重点" value="FOCUS" /></el-select>
          <p>只调整同层目标之间的取舍；一般偏好的重点档仍低于本次优先的普通档。</p>
        </details>
      </div>
      <div v-for="relaxation in relaxationEdits" :key="relaxation.kind" class="requirement-row">本次全部任务的常规偏好放宽：{{ kinds[relaxation.kind] }}（{{ relaxation.evidenceText }}）
        <el-select v-model="relaxation.choice" :disabled="busy" aria-label="常规偏好放宽档位"><el-option label="降低" value="LOWER" /><el-option label="标准" value="STANDARD" /></el-select>
      </div>
      <details><summary>规则技术详情</summary><p>{{ preparation.snapshot.policyVersion }}</p><ul><li v-for="(rule, index) in preparation.snapshot.compiled.rules" :key="index">{{ rule.id }} · {{ kinds[rule.kind] }} · 层 {{ rule.level }} · 权重 {{ rule.weight }}</li></ul></details>
    </template>
    <template v-else-if="manual">
      <p>请逐条选择原文的规则、对象和时间；尚未映射的内容不能略过，录入后仍需核对确认清单。</p>
      <div v-for="(rule, index) in manualRules" :key="index" class="requirement-row">
        <p>{{ rule.evidenceText }}</p>
        <el-select v-model="manualRelaxations[index]" clearable aria-label="手工常规放宽" placeholder="如需放宽常规偏好，在此选择目标">
          <el-option v-for="kind in (['SAME_COURSE_DAY', 'CONSECUTIVE', 'DAILY_BALANCE', 'INTRA_PART_GAP'] as const)" :key="kind" :value="kind" :label="`降低：${kinds[kind]}`" />
        </el-select>
        <div v-if="!manualRelaxations[index]" class="requirement-fields">
          <el-select v-model="rule.kind" aria-label="手工规则类型"><el-option v-for="(label, kind) in kinds" :key="kind" :label="label" :value="kind" /></el-select>
          <el-select v-model="rule.scopeType" aria-label="手工对象类型"><el-option label="全部任务" value="ALL" /><el-option label="教师" value="TEACHER" /><el-option label="班级" value="CLASS" /><el-option label="教学任务" value="TASK" /></el-select>
          <el-input v-if="rule.scopeType !== 'ALL'" v-model="rule.objectText" aria-label="对象登记名称" placeholder="对象完整登记名称，重名时稍后补选" />
          <el-select v-model="rule.priorityClass" aria-label="手工类别" clearable placeholder="未指定时采用服务器默认"><el-option v-for="(label, value) in priorities" :key="value" :label="label" :value="value" /></el-select>
        </div>
        <div v-if="!manualRelaxations[index] && isTime(rule.kind) && rule.windows[0]" class="window-fields">
          <el-select v-model="rule.direction" aria-label="手工时间方向"><el-option label="避开" value="AVOID" /><el-option label="安排在" value="PREFER" /></el-select>
          <el-select v-model="rule.windows[0].dayOfWeek" aria-label="手工星期"><el-option v-for="(day, d) in days" :key="day" :value="d + 1" :label="day" /></el-select>
          <el-select v-model="rule.windows[0].part" aria-label="手工时段"><el-option v-for="(label, part) in parts" :key="part" :value="part" :label="label" /></el-select>
          <template v-if="rule.windows[0].part === 'PERIODS'"><el-input-number v-model="rule.windows[0].startPeriod" :min="1" :max="18" /><el-input-number v-model="rule.windows[0].endPeriod" :min="1" :max="18" /></template>
        </div>
      </div>
      <el-button type="primary" :loading="busy" @click="prepare(false, true)">校验手工规则</el-button>
    </template>
    <template #footer>
      <el-button :disabled="busy" @click="cancel">取消，保留工作台</el-button>
      <el-button :disabled="busy || dirty" @click="prepare(false)">重新解析</el-button>
      <el-button v-if="!preparation && error" :disabled="busy" @click="manualEntry">手工录入规则</el-button>
      <el-button v-if="preparation" :disabled="busy || dirty" @click="prepare(true)">查询准备状态</el-button>
      <el-button v-if="preparation && dirty" type="primary" :loading="busy" @click="saveChanges">校验并更新清单</el-button>
      <el-button v-else-if="preparation" type="primary" :disabled="!ready" :loading="busy" @click="confirm">确认全部要求并启动</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.requirement-row { padding: 16px 0; border-top: 1px solid var(--app-border-color, #dcdfe6); }
.requirement-basis { color: var(--app-text-secondary, #606266); }
.requirement-fields { display: flex; gap: 16px; align-items: end; }
.requirement-fields label:first-child { flex: 1; }
.requirement-fields label { display: grid; gap: 6px; min-width: 170px; }
.window-fields { display: flex; gap: 8px; margin: 8px 0; align-items: center; }
.window-fields > .el-select { width: 140px; }
.requirements-issues { color: var(--el-color-danger); }
details { margin-top: 12px; }
summary { cursor: pointer; margin-bottom: 8px; }
</style>
