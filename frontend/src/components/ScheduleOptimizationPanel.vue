<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { consent, decline, explicitWrite } from '@/utils/agentReplies'
import { actionState } from '@/api/services/agent.service'
import { optimizationApi, optimizationWorkbenchKey } from '@/api/services/optimization.service'
import type { OptimizationChange, OptimizationPosition, OptimizationView } from '@/api/services/optimization.service'
import type { SaveSchedulePayload } from '@/api/services/schedule.service'
import type { AgentPendingAction } from '@/api/services/agent.service'
import { DAYS } from '@/constants/schedule.js'
import OptimizationChangeList from './OptimizationChangeList.vue'

const props = defineProps<{ conversation?: boolean; semester: string; sessionId: string; workbench?: SaveSchedulePayload; canEdit: boolean; chatBusy: boolean }>()
const emit = defineEmits<{ applying: [value: boolean] }>()
const enabled = ref(false), open = ref(false), busy = ref(false), applying = ref(false)
const view = ref<OptimizationView | null>(null), error = ref(''), refreshWarning = ref('')
const candidateId = ref(''), unknownAction = ref<AgentPendingAction | null>(null)
const hardMaxMoves = ref(0)
const noCandidate = computed(() => view.value?.status === 'NO_CANDIDATE')
const directConflict = computed(() => snapshot.value?.searchConclusion?.startsWith('锁定或本次范围的硬条件直接冲突'))
const canWiden = computed(() => noCandidate.value && !directConflict.value && props.canEdit && !workbenchChanged.value &&
  !isUndo.value && (snapshot.value?.request.maxMoves ?? Infinity) < hardMaxMoves.value)
let retryRequest: { id: string; revision: number; requestId: string } | undefined
let poll: ReturnType<typeof setTimeout> | undefined
let generation = 0
let refreshSequence = 0
const candidate = computed(() => view.value?.snapshot.candidates.find(c => c.id === candidateId.value) || view.value?.snapshot.candidates[0])
const running = computed(() => view.value?.status === 'QUEUED' || view.value?.status === 'RUNNING')
const snapshot = computed(() => view.value?.snapshot)
const className = computed(() => snapshot.value?.request.className || '')
const isInsert = computed(() => snapshot.value?.request.mode === 'INSERT')
const isUndo = computed(() => Boolean(snapshot.value?.undoOfId))
const planTitle = computed(() => isUndo.value ? '恢复课表方案' : isInsert.value ? '课程补入方案' : '课表均衡方案')
const workbenchChanged = computed(() => {
  const snapshot = view.value?.snapshot
  if (!snapshot) return false
  if (snapshot.baselines.hasWorkbench && !props.workbench) return true
  if (!props.workbench) return false
  const baseline = snapshot.request.workbench || { semester: snapshot.request.semesterCode,
    placements: snapshot.baselines.workbench.map((p, id) => ({ ...p, id })),
    rulesVersion: snapshot.rules.version, sourceTaskId: snapshot.baselines.sourceTaskId || undefined }
  return optimizationWorkbenchKey(props.workbench) !== optimizationWorkbenchKey(baseline)
})
const canConfirm = computed(() => props.canEdit && !props.chatBusy && !busy.value && !running.value && view.value?.status === 'READY' && !!candidate.value && !workbenchChanged.value && !props.workbench?.sourceDraftId && !props.workbench?.sourceDraftSlot && !unknownAction.value)
const statusText = computed(() => ({
  QUEUED: '等待计算', RUNNING: '正在计算', READY: workbenchChanged.value ? '方案已失效' : '待确认',
  NEEDS_INPUT: '需要补充要求', NO_CANDIDATE: '未找到合适方案', FAILED: '计算未完成',
  CANCELLED: '本次优化已取消', STALE: '方案已失效', APPLIED: '已应用', INTERRUPTED: '计算因重启中断',
}[view.value?.status || 'QUEUED']))
const confirmLabel = computed(() => isUndo.value ? '确认恢复优化前已保存课表'
  : candidate.value?.workbenchChanges.length ? '确认应用并保存' : '确认应用方案')
const remainingTasks = computed(() => (candidate.value?.remainingCourseIds || []).map(id => ({
  id,
  name: snapshot.value?.catalog.find(task => task.courseId === id)?.name || `任务 #${id}`,
})))
const beforeLoads = computed(() => candidate.value?.before.dailyLoads[className.value])
const afterLoads = computed(() => candidate.value?.after.dailyLoads[className.value])
const changeKinds = { INSERT: '补入', MOVE: '移动', RETURN_TO_POOL: '退回待排' } as const
const formalChanges = computed(() => Object.keys(changeKinds).flatMap(kind =>
  candidate.value?.formalChanges.filter(change => change.kind === kind) || []))
const formalSummary = computed(() => Object.entries(changeKinds).map(([kind, label]) => {
  const count = formalChanges.value.filter(change => change.kind === kind).length
  return count ? `${label} ${count} 项` : ''
}).filter(Boolean).join(' · '))
const requirements = { MUST: '必须满足', SPECIAL: '本次优先', REGULAR: '一般偏好' }

function changeKey(change: OptimizationChange) {
  const coordinates = (position: OptimizationPosition | null) =>
    position && [position.day, position.startUnit, position.span]
  return JSON.stringify([change.courseId, coordinates(change.before), coordinates(change.after)])
}

const synchronization = computed(() => {
  const represented = new Set(formalChanges.value.map(changeKey))
  const differences = new Map<string, OptimizationChange & { sources: string[] }>()
  const matched: string[] = []
  for (const [source, changes] of [
    ['实际课节', candidate.value?.actualSynchronization || []],
    ['发布课表', candidate.value?.publishedSynchronization || []],
  ] as const) {
    let count = 0
    for (const change of changes) {
      const key = changeKey(change)
      if (represented.has(key)) {
        count++
        continue
      }
      const existing = differences.get(key)
      if (existing) existing.sources.push(source)
      else differences.set(key, { ...change, sources: [source] })
    }
    if (count) matched.push(`${source} ${count} 项`)
  }
  return { matched: matched.join('、'), differences: [...differences.values()] }
})
function accept(result: OptimizationView | null) {
  if (result && result.preparationId === view.value?.preparationId && result.revision < view.value.revision) return
  clearTimeout(poll)
  view.value = result?.snapshot.request.semesterCode === props.semester ? result : null
  if (!view.value || !result) { open.value = false; return }
  if (!result.snapshot.candidates.some(c => c.id === candidateId.value)) candidateId.value = result.snapshot.candidates[0]?.id || ''
  if (result.status === 'QUEUED' || result.status === 'RUNNING') schedulePoll()
}
function schedulePoll() { clearTimeout(poll); poll = setTimeout(() => { void refresh() }, 800) }
async function refresh() {
  if (!props.sessionId || !enabled.value) return
  const current = generation
  const sequence = ++refreshSequence
  try { const r = await optimizationApi.current(props.sessionId); if (current !== generation || sequence !== refreshSequence) return; if (r.code !== 0) throw new Error(r.message); accept(r.data); refreshWarning.value = '' }
  catch (e) { if (current !== generation || sequence !== refreshSequence) return; refreshWarning.value = e instanceof Error ? e.message : '状态读取失败，请重新加载'; if (running.value) schedulePoll() }
}
async function cancel() {
  if (!view.value) return; busy.value = true; error.value = ''
  try { const r = await optimizationApi.cancel(view.value); if (r.code !== 0) throw new Error(r.message); accept(r.data); unknownAction.value = null }
  catch (e) { error.value = e instanceof Error ? e.message : '取消失败，请重试' }
  finally { busy.value = false }
}
function dispatchCommitted(result: OptimizationView, submittedWorkbench: string) {
  const receipt = result.snapshot.receipt
  if (!receipt) return
  window.dispatchEvent(new CustomEvent('agent-schedule-updated', { detail: { semester: result.snapshot.request.semesterCode, optimization: { preparationId: result.preparationId, resultTaskId: receipt.resultTaskId, inputFingerprint: receipt.inputFingerprint, submittedWorkbench } } }))
}
async function confirm() {
  if (!canConfirm.value || !view.value || !candidate.value) return
  const original = view.value, chosen = candidate.value, submitted = optimizationWorkbenchKey(props.workbench)
  applying.value = true; emit('applying', true); error.value = ''; let sent = false
  try {
    const selected = await optimizationApi.select(original, chosen); if (selected.code !== 0) throw new Error(selected.message)
    unknownAction.value = selected.data; sessionStorage.setItem(`optimization-action:${props.sessionId}`, JSON.stringify(selected.data))
    sent = true; const r = await optimizationApi.confirm(selected.data, original, chosen, original.snapshot.baselines.hasWorkbench ? props.workbench : undefined)
    if (r.code !== 0) { unknownAction.value = null; throw new Error(r.message) }
    unknownAction.value = null; sessionStorage.removeItem(`optimization-action:${props.sessionId}`)
    const verification = r.data.verification
    const receipt = verification && 'optimizationReceipt' in verification ? verification.optimizationReceipt : undefined
    if (receipt) { const applied: OptimizationView = { ...original, status: 'APPLIED', snapshot: { ...original.snapshot, receipt } }; accept(applied); dispatchCommitted(applied, submitted) }
    try { const committed = await optimizationApi.get(original.preparationId, props.sessionId)
      if (committed.code !== 0) throw new Error(committed.message)
      accept(committed.data)
      if (!receipt) dispatchCommitted(committed.data, submitted)
    } catch { refreshWarning.value = '服务器已提交，完整状态读取失败；执行回执已保留，请重新加载课表。' }
    ElMessage.success('服务器已提交并复核优化结果')
  } catch (e) { error.value = sent && unknownAction.value ? '提交结果尚未确认。请查询执行状态，系统不会自动重发写请求。' : e instanceof Error ? e.message : '确认未完成' }
  finally { applying.value = false; emit('applying', false) }
}
async function recoverAction() {
  if (!unknownAction.value?.actionId) return; busy.value = true
  try { const r = await actionState(unknownAction.value.actionId, props.sessionId, props.semester); if (r.code !== 0) throw new Error(r.message)
    if (r.data.status === 'applied') { await refresh(); if (view.value) dispatchCommitted(view.value, ''); error.value = '服务器已提交；执行回执已恢复。' }
    else error.value = r.data.status === 'pending' ? '服务器尚未执行，可重新查看方案后手动确认。' : '确认已取消或过期，请重新准备。'
    unknownAction.value = null; sessionStorage.removeItem(`optimization-action:${props.sessionId}`)
  } catch (e) { error.value = e instanceof Error ? e.message : '暂时无法查询状态' } finally { busy.value = false }
}
async function widenSearch() {
  const current = view.value
  if (!current || !canWiden.value || busy.value || applying.value || props.chatBusy) return
  const scope = generation
  busy.value = true
  error.value = ''
  const original = current.snapshot.request
  if (retryRequest?.id !== current.preparationId || retryRequest.revision !== current.revision) {
    retryRequest = { id: current.preparationId, revision: current.revision, requestId: crypto.randomUUID() }
  }
  try {
    const result = await optimizationApi.revise(current.preparationId, current.revision, {
      ...original, requestId: retryRequest.requestId, maxMoves: original.maxMoves + 1,
    })
    if (scope !== generation) return
    if (result.code !== 0) throw new Error(result.message)
    refreshSequence++
    accept(result.data)
  } catch (cause) {
    if (scope === generation) {
      error.value = cause instanceof Error ? cause.message : '重新计算失败，请重新读取状态'
      await refresh()
    }
  } finally { if (scope === generation) busy.value = false }
}
async function undo() {
  if (!view.value) return; busy.value = true; error.value = ''
  try { const r = await optimizationApi.undo(view.value, crypto.randomUUID()); if (r.code !== 0) throw new Error(r.message); accept(r.data) }
  catch (e) { error.value = e instanceof Error ? e.message : '不能安全撤销' } finally { busy.value = false }
}
watch(() => [props.semester, props.sessionId], async () => {
  generation++; clearTimeout(poll); busy.value = false; hardMaxMoves.value = 0; enabled.value = false; open.value = false; view.value = null; unknownAction.value = null; error.value = ''; refreshWarning.value = ''
  if (!props.semester) return
  const current = generation
  try {
    const response = await optimizationApi.capabilities()
    if (current !== generation) return
    enabled.value = response.code === 0 && response.data.enabled
    hardMaxMoves.value = response.data?.hardMaxMoves ?? 0
    if (!enabled.value) return
    await refresh()
    if (current !== generation) return
    const stored = sessionStorage.getItem(`optimization-action:${props.sessionId}`)
    if (stored) unknownAction.value = JSON.parse(stored) as AgentPendingAction
  } catch {
    if (current === generation) enabled.value = false
  }
}, { immediate: true })
const changed = () => { void refresh() }
window.addEventListener('optimization-updated', changed)
onBeforeUnmount(() => { generation++; clearTimeout(poll); window.removeEventListener('optimization-updated', changed) })
const pending=computed(()=>!!view.value && !['APPLIED','CANCELLED'].includes(view.value.status))
function reply(text:string){
  if(!view.value||busy.value||applying.value||props.chatBusy)return false
  const word=text.replace(/[。！!]+$/,'')
  const options=snapshot.value?.candidates.filter(c=>word.includes(c.label))||[]
  if(options.length===1 && pending.value && /^(?:我想|我)?(?:选|看看|用|喜欢|就用|我要)/.test(word))candidateId.value=options[0]!.id
  else if(explicitWrite(word,isUndo.value?'RESTORE':'OPTIMIZE')&&canConfirm.value)void confirm()
  else if(consent(word)&&canConfirm.value)error.value=isUndo.value?'还没有恢复。请明确告诉我是否恢复原课表。':'还没有保存。请明确告诉我是否应用这个方案。'
  else if(decline(word)&&pending.value)void cancel()
  else if(/扩大范围|再多移动|多挪|放宽/.test(word)&&canWiden.value)void widenSearch()
  else if(/查询执行状态|成功了吗|执行了吗/.test(word)&&unknownAction.value)void recoverAction()
  else if(/^(刷新进度|再查一下|怎么样了|好了吗)[？?]?$/.test(word))void refresh()
  else if(/^(预览撤销|我想撤销|撤销|恢复原课表)$/.test(word)&&props.canEdit && snapshot.value?.receipt&&!snapshot.value.receipt.undo)void undo()
  else return false
  return true
}
defineExpose({reply,pending})
</script>

<template>
  <section v-if="enabled && view && snapshot" class="optimization-result" aria-label="对话中的课表优化任务">
    <div class="optimization-card-heading">
      <strong>{{ planTitle }}</strong>
      <span class="optimization-status" role="status">{{ statusText }}</span>
    </div>
    <div v-if="noCandidate" class="optimization-card-outcome" aria-live="polite">
      <p>{{ snapshot.searchConclusion || '本次搜索未找到符合要求的方案。' }}</p>
      <p>最多移动 {{ snapshot.request.maxMoves }} 项 · {{ snapshot.request.allowCrossClass ? '允许跨班调整' : '仅在本班调整' }}</p>
      <p v-if="snapshot.request.requirementsText">{{ snapshot.request.requirementsText }}</p>
      <p v-if="snapshot.request.lockedCourseIds.length">已锁定 {{ snapshot.request.lockedCourseIds.length }} 项</p>
      <p v-if="workbenchChanged">工作台已改变，请按当前课表重新提出要求。</p>
      <el-button v-if="canWiden && !conversation" size="small" :loading="busy" :disabled="chatBusy || applying" @click="widenSearch">
        改为最多移动 {{ snapshot.request.maxMoves + 1 }} 项，重新计算
      </el-button>
      <p v-else-if="!workbenchChanged && canEdit">可在对话中修改本次要求。</p>
      <p v-if="error" role="alert">{{ error }}</p>
    </div>
    <div class="optimization-card-footer">
      <span>{{ className }}</span>
      <el-button v-if="!conversation" size="small" @click="open = true">{{ candidate ? '查看方案' : '查看详情' }}</el-button>
    </div>

    <div v-if="conversation" class="inline-outcome">
      <p v-if="view.errorMessage || error" role="alert">{{error || view.errorMessage}}</p>
      <p v-if="refreshWarning">{{refreshWarning}} 可以让我再查一次。</p>
      <p v-if="unknownAction">上次执行的结果还不确定，需要再查一下吗？</p>
      <p v-for="issue in snapshot.issues" :key="issue">{{issue}}</p>
      <p v-if="canWiden">要不要允许多移动一个课块，再算一次？</p>
      <template v-if="candidate && view.status==='READY'">
        <ul v-if="snapshot.candidates.length>1">
          <li v-for="item in snapshot.candidates" :key="item.id">{{item.label}} · 移动 {{item.moved}} 项</li>
        </ul>
        <p v-if="snapshot.candidates.length>1">想换个方案的话，告诉我方案名就可以。</p>
        <p>当前为「{{candidate.label}}」。{{formalSummary}}，实际课节同步 {{candidate.actualSynchronization.length}} 项，发布同步 {{candidate.publishedSynchronization.length}} 项。</p>
        <details><summary>查看课表和同步变更</summary>
          <OptimizationChangeList :changes="formalChanges"/>
          <OptimizationChangeList :changes="candidate.actualSynchronization"/>
          <OptimizationChangeList :changes="candidate.publishedSynchronization"/>
        </details>
        <p v-if="workbenchChanged">工作台已变化，请重新提出要求。</p>
        <p v-if="canConfirm">要{{confirmLabel.replace('确认','')}}吗？</p>
      </template>
      <p v-if="snapshot.receipt">已排 {{snapshot.receipt.scheduled}} 项，仍待排 {{snapshot.receipt.remaining}} 项。<template v-if="canEdit && !snapshot.receipt.undo">如果想撤销，我可以先展示恢复后的课表。</template></p>
    </div>
    <el-dialog v-else v-model="open" :title="planTitle" width="640px" class="schedule-optimization-dialog"
      align-center append-to-body destroy-on-close :close-on-click-modal="false"
      :close-on-press-escape="!applying" :show-close="!applying">
      <template #header="{ titleId, titleClass }">
        <div class="optimization-dialog-heading">
          <div>
            <h2 :id="titleId" :class="titleClass">{{ planTitle }}</h2>
            <p>{{ className }}</p>
          </div>
          <span class="optimization-status" role="status">{{ statusText }}</span>
        </div>
      </template>

      <section class="optimization-body" :aria-busy="busy || running">
        <el-alert v-if="error" :title="error" type="error" :closable="false" />
        <el-alert v-if="view.errorMessage" :title="view.errorMessage" type="error" :closable="false" />
        <el-alert v-if="refreshWarning" :title="refreshWarning" type="warning" :closable="false" />
        <el-alert v-if="workbenchChanged && view.status === 'READY'"
          title="工作台在计算后已改变。请根据当前工作台重新生成方案。" type="warning" :closable="false" />
        <p v-for="issue in snapshot.issues" :key="issue" role="alert">{{ issue }}</p>
        <el-button v-if="unknownAction" :loading="busy" @click="recoverAction">查询执行状态</el-button>
        <el-button v-if="refreshWarning" @click="refresh">重新读取状态</el-button>
        <el-alert v-if="candidate && JSON.stringify(snapshot.rules) !== JSON.stringify(snapshot.currentRules)"
          title="节次按本次使用的课表规则显示，与当前系统设置有差异。" type="info" :closable="false" />

        <div v-if="snapshot.receipt" class="optimization-receipt">
          <p>已排 {{ snapshot.receipt.scheduled }} 项 · 仍待排 {{ snapshot.receipt.remaining }} 项</p>
          <el-button v-if="!snapshot.receipt.undo" link type="primary" :disabled="busy || applying || !canEdit"
            @click="undo">预览恢复优化前已保存课表</el-button>
        </div>

        <template v-if="candidate">
          <el-radio-group v-if="snapshot.candidates.length > 1 && view.status === 'READY'"
            v-model="candidateId" aria-label="选择方案" :disabled="applying" class="optimization-options">
            <el-radio v-for="item in snapshot.candidates" :key="item.id" :value="item.id">
              {{ item.label }}<template v-if="isInsert"> · 补入 {{ item.inserted }} 项</template> · 移动 {{ item.moved }} 项
            </el-radio>
          </el-radio-group>

          <section v-if="isUndo" class="optimization-outcome">
            <p>恢复范围为优化前最后一次保存的课表。</p>
          </section>
          <section v-else-if="isInsert" class="optimization-outcome" aria-label="补入结果">
            <p>本次申请补入</p>
            <p class="optimization-metric-value">
              <strong>{{ view.status === 'APPLIED' ? '已排入' : '可排入' }} {{ candidate.inserted }} / {{ snapshot.request.requestedCourseIds.length }} 项</strong>
            </p>
            <div v-if="remainingTasks.length" class="optimization-remaining">
              <strong>仍待排 {{ remainingTasks.length }} 项</strong>
              <ul aria-label="仍待排的课程">
                <li v-for="task in remainingTasks" :key="task.id">{{ task.name }}</li>
              </ul>
            </div>
          </section>
          <section v-else-if="beforeLoads && afterLoads" class="optimization-outcome" aria-label="均衡结果">
            <p>单日最多课时</p>
            <p class="optimization-metric-value">
              <span>{{ candidate.before.maximumDailyLoad[className] }}</span> →
              <strong>{{ candidate.after.maximumDailyLoad[className] }} 节</strong>
            </p>
            <p v-if="candidate.workbenchChanges.length" class="optimization-reference">按计算时的工作台课表对比</p>
            <table class="optimization-metrics" aria-label="每日课时，单位为节">
              <thead><tr><th scope="col">课时</th><th v-for="day in DAYS" :key="day" scope="col">{{ day }}</th></tr></thead>
              <tbody>
                <tr><th scope="row">调整前</th><td v-for="(day, index) in DAYS" :key="day">{{ beforeLoads[index] }}</td></tr>
                <tr>
                  <th scope="row">调整后</th>
                  <td v-for="(day, index) in DAYS" :key="day" :class="{ 'changed-load': beforeLoads[index] !== afterLoads[index] }">{{ afterLoads[index] }}</td>
                </tr>
              </tbody>
            </table>
          </section>

          <section class="optimization-change-section" aria-label="方案改动">
            <div class="optimization-section-heading">
              <h3>{{ view.status === 'APPLIED' ? '已应用的改动' : '确认后的改动' }}</h3>
              <span v-if="formalSummary">{{ formalSummary }}</span>
            </div>
            <el-alert v-if="candidate.workbenchChanges.length && view.status === 'READY' && !workbenchChanged"
              title="确认时会一并保存工作台中的修改，具体以此清单为准。" type="warning" :closable="false" />
            <OptimizationChangeList v-if="formalChanges.length" :changes="formalChanges" />
            <p v-else-if="synchronization.differences.length">已保存课表的安排一致，需同步以下差异。</p>
            <p v-if="synchronization.matched" class="optimization-reference">与上方相同的同步改动 · {{ synchronization.matched }}</p>
            <details v-if="synchronization.differences.length" :key="`sync:${view.preparationId}:${view.revision}:${candidate.id}`"
              :open="!formalChanges.length" class="optimization-disclosure">
              <summary>课表同步差异 · {{ synchronization.differences.length }} 项</summary>
              <OptimizationChangeList :changes="synchronization.differences" />
            </details>
          </section>
        </template>

        <p v-if="!candidate && snapshot.searchConclusion && snapshot.searchConclusion !== view.errorMessage">{{ snapshot.searchConclusion }}</p>
        <details v-if="candidate || snapshot.effectiveRequirements.rules.length"
          :key="`details:${view.preparationId}:${view.revision}:${candidate?.id}`" class="optimization-disclosure">
          <summary>方案细节</summary>
          <div class="optimization-details">
            <p>第 {{ view.revision }} 版 · {{ snapshot.baselines.hasWorkbench ? '按工作台课表计算' : '按已保存课表计算' }}<template v-if="snapshot.elapsedMillis > 0"> · 计算 {{ (snapshot.elapsedMillis / 1000).toFixed(1) }} 秒</template></p>
            <p v-if="snapshot.receipt">结果 #{{ snapshot.receipt.resultTaskId }} · 发布版本 {{ snapshot.receipt.planVersion }}</p>
            <section v-if="snapshot.effectiveRequirements.rules.length">
              <h3>采用的要求</h3>
              <ul>
                <li v-for="rule in snapshot.effectiveRequirements.rules" :key="rule.id">
                  {{ rule.evidence.join('；') }} · {{ requirements[rule.priority as keyof typeof requirements] || rule.priority }}
                </li>
              </ul>
            </section>
            <section v-if="candidate?.affectedClasses.length">
              <h3>本次优化涉及的班级</h3>
              <p class="optimization-reference">周一至周五课时，调整前 → 调整后</p>
              <ul>
                <li v-for="name in candidate.affectedClasses" :key="name">
                  {{ name }}　{{ candidate.before.dailyLoads[name]?.join(' / ') }} → {{ candidate.after.dailyLoads[name]?.join(' / ') }}
                </li>
              </ul>
            </section>
            <template v-if="candidate?.workbenchChanges.length">
              <section>
                <h3>工作台已有的改动</h3>
                <OptimizationChangeList :changes="candidate.workbenchChanges" />
              </section>
              <section v-if="candidate.optimizationChanges.length">
                <h3>助手追加的调整</h3>
                <OptimizationChangeList :changes="candidate.optimizationChanges" />
              </section>
            </template>
          </div>
        </details>
      </section>
      <template #footer>
        <div class="optimization-actions">
          <el-button :disabled="applying" @click="open = false">关闭</el-button>
          <el-button v-if="view.status !== 'APPLIED' && view.status !== 'CANCELLED'" text :disabled="busy || applying"
            @click="cancel">{{ isUndo ? '取消恢复' : '取消本次优化' }}</el-button>
          <el-button v-if="view.status === 'READY'" type="primary" :loading="applying" :disabled="!canConfirm"
            @click="confirm">{{ confirmLabel }}</el-button>
        </div>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.inline-outcome{font-size:14px;line-height:1.6;overflow-wrap:anywhere}.inline-outcome details{max-height:36vh;overflow:auto}
.optimization-result {
  display: grid;
  gap: 6px;
  padding: 10px 12px;
  border: 1px solid var(--app-border);
  border-radius: var(--app-card-radius);
}
.optimization-card-heading, .optimization-card-footer, .optimization-dialog-heading, .optimization-section-heading {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 4px 12px;
}
.optimization-card-footer { align-items: center; color: var(--app-text-regular); font-size: 13px; }
.optimization-status {
  color: var(--app-primary);
  background: var(--app-primary-soft);
  padding: 2px 8px;
  border-radius: 5px;
  font-size: 12px;
  white-space: nowrap;
}
.optimization-dialog-heading { align-items: flex-start; padding-right: 25px; }
.optimization-dialog-heading h2 { margin: 0; font-size: 21px; font-weight: 650; }
.optimization-dialog-heading p { margin: 4px 0 0; color: var(--app-text-regular); font-size: 14px; }
:global(.schedule-optimization-dialog) {
  display: flex;
  flex-direction: column;
  max-width: calc(100vw - 24px);
  max-height: calc(100dvh - 24px);
}
:global(.schedule-optimization-dialog .el-dialog__header),
:global(.schedule-optimization-dialog .el-dialog__footer) { flex-shrink: 0; }
:global(.schedule-optimization-dialog .el-dialog__header) { padding: 0 0 14px; }
:global(.schedule-optimization-dialog .el-dialog__body) {
  min-height: 0;
  padding: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
}
:global(.schedule-optimization-dialog .el-dialog__footer) { margin-top: 10px; padding: 10px 0 0; border-top: 1px solid var(--app-border); }

.optimization-body { display: grid; gap: 12px; color: var(--app-text-main); line-height: 1.5; }
.optimization-body p, .optimization-body h3 { margin: 0; }
.optimization-body h3 { font-size: 15px; font-weight: 600; }
.optimization-options { gap: 4px 14px; }
.optimization-options :deep(.el-radio) { height: auto; min-height: 30px; margin: 0; max-width: 100%; white-space: normal; }
.optimization-outcome { padding: 12px; background: var(--app-primary-soft); border-radius: 8px; }
.optimization-metric-value { font-size: 24px; font-variant-numeric: tabular-nums; }
.optimization-metric-value span { color: var(--app-text-regular); }
.optimization-metric-value strong, .changed-load { color: var(--app-primary); font-weight: 700; }
.optimization-metrics { table-layout: fixed; border-collapse: collapse; width: 100%; margin-top: 8px; font-size: 13px; font-variant-numeric: tabular-nums; }
.optimization-metrics th, .optimization-metrics td { padding: 4px 0; text-align: center; }
.optimization-metrics th { font-weight: 500; }
.optimization-metrics th:first-child { width: 50px; text-align: left; }
.optimization-metrics thead { border-bottom: 1px solid var(--app-border); }
.optimization-metrics thead, .optimization-metrics tbody tr:first-child { color: var(--app-text-regular); }
.optimization-remaining { display: flex; align-items: baseline; flex-wrap: wrap; gap: 4px 10px; margin-top: 6px; }
.optimization-remaining ul { display: flex; flex-wrap: wrap; gap: 2px 10px; margin: 0; padding: 0; list-style: none; }
.optimization-remaining li { overflow-wrap: anywhere; }
.optimization-section-heading { margin-bottom: 4px; }
.optimization-section-heading span, .optimization-reference { color: var(--app-text-regular); font-size: 13px; }
.optimization-change-section .el-alert, .optimization-change-section .optimization-reference { margin-top: 8px; }
.optimization-disclosure summary { display: list-item; width: fit-content; padding: 5px 0; color: var(--app-primary); cursor: pointer; }
.optimization-disclosure summary:focus-visible { outline: 2px solid var(--app-primary); outline-offset: 3px; }
.optimization-change-section .optimization-disclosure { margin-top: 6px; }
.optimization-details { display: grid; gap: 10px; padding: 6px 0 4px; font-size: 13px; }
.optimization-details ul:not(.optimization-changes) { margin: 4px 0 0; padding-left: 20px; }
.optimization-receipt { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 6px 12px; }
.optimization-actions { display: flex; justify-content: flex-end; flex-wrap: wrap; gap: 6px; }
.optimization-actions .el-button + .el-button { margin-left: 0; }
@media (max-width: 400px) {
  :global(.schedule-optimization-dialog) { --el-dialog-padding-primary: 12px; }
}
</style>
