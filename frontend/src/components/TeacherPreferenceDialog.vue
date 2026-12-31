<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { onBeforeRouteLeave } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import { teacherApi } from '@/api'
import type { TeacherOption, TeacherPreferenceSettings, TeacherPreferenceSlot } from '@/api/services/teacher.service'
import { useAuthStore } from '@/stores/auth'
import { DAYS } from '@/constants/schedule'
import { totalPeriods } from '@/utils/scheduleRules'

const props = defineProps<{ modelValue: boolean; semester: string; scheduling?: boolean }>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean] }>()
const auth = useAuthStore()
const teachers = ref<TeacherOption[]>([])
const selectedTeacher = ref<number | undefined>()
const settings = ref<TeacherPreferenceSettings | null>(null)
const grids = ref<Record<string, -1 | 0 | 1>>({})
const loading = ref(false)
const saving = ref(false)
const loadError = ref('')
const saveError = ref('')
const multiSelect = ref(false)
const selectedSlots = ref(new Set<string>())
const batchDialogVisible = ref(false)
const gridElement = ref<HTMLElement>()
const gridWrap = ref<HTMLElement>()
let drag: { pointerId: number; day: number; period: number; x: number; y: number } | null = null
let scrollFrame = 0
let generation = 0
const periods = computed(() => Array.from({ length: settings.value ? totalPeriods(settings.value.rules) : 0 }, (_, i) => i + 1))
const labels = { '-1': '避开', '0': '无偏好', '1': '尽量安排' } as const
function slotKey(day: number, period: number) { return `${day}-${period}` }
function value(day: number, period: number) { return grids.value[slotKey(day, period)] ?? 0 }
function canonical(slots: TeacherPreferenceSlot[]) {
  return JSON.stringify(slots.filter(slot => slot.preference !== 0)
    .map(slot => [slot.dayOfWeek, slot.period, slot.preference]).sort((a, b) => (a[0] ?? 0) - (b[0] ?? 0) || (a[1] ?? 0) - (b[1] ?? 0)))
}
function draftSlots(): TeacherPreferenceSlot[] {
  return periods.value.flatMap(period => DAYS.map((_, index) => ({ dayOfWeek: index + 1, period, preference: value(index + 1, period) })))
}
const dirty = computed(() => settings.value !== null && canonical(draftSlots()) !== canonical(settings.value.slots))
const canEdit = computed(() => auth.roles.includes('ADMIN') && settings.value?.writable === true
  && !props.scheduling && !loading.value && !saving.value && !loadError.value)
const hasPreferences = computed(() => Object.values(grids.value).some(preference => preference !== 0))
function stopDrag() {
  const pointerId = drag?.pointerId
  drag = null
  cancelAnimationFrame(scrollFrame)
  window.removeEventListener('blur', cancelBatch)
  if (pointerId !== undefined && gridElement.value?.hasPointerCapture(pointerId))
    gridElement.value.releasePointerCapture(pointerId)
}
function cancelBatch() {
  stopDrag()
  batchDialogVisible.value = false
  selectedSlots.value = new Set()
}
function resetMultiSelect() {
  cancelBatch()
  multiSelect.value = false
}
function clearPreferences() {
  if (!canEdit.value || !hasPreferences.value) return
  resetMultiSelect()
  grids.value = {}
}
function toggleMultiSelect() {
  if (!canEdit.value) return
  cancelBatch()
  multiSelect.value = !multiSelect.value
}
function selectRectangle(day: number, period: number) {
  if (!drag) return
  const keys = new Set<string>()
  for (let row = Math.min(drag.period, period); row <= Math.max(drag.period, period); row++)
    for (let column = Math.min(drag.day, day); column <= Math.max(drag.day, day); column++)
      keys.add(slotKey(column, row))
  selectedSlots.value = keys
}
function updateDragSelection() {
  if (!drag || !gridWrap.value || !gridElement.value) return
  const bounds = gridWrap.value.getBoundingClientRect()
  const gridBounds = gridElement.value.getBoundingClientRect()
  const firstCell = gridElement.value.querySelector<HTMLElement>('.pref-cell')?.getBoundingClientRect()
  const header = gridElement.value.querySelector<HTMLElement>('.pref-header')?.getBoundingClientRect()
  if (!firstCell || !header) return
  const x = Math.max(firstCell.left + 1, Math.min(drag.x, gridBounds.right - 1))
  const y = Math.max(header.bottom + 1, Math.min(drag.y, bounds.bottom - 2, window.innerHeight - 1))
  const target = document.elementFromPoint(x, y)?.closest<HTMLElement>('.pref-cell')
  if (target && gridElement.value.contains(target))
    selectRectangle(Number(target.dataset.day), Number(target.dataset.period))
}
function scrollWhileDragging() {
  if (!drag || !gridWrap.value) return
  const bounds = gridWrap.value.getBoundingClientRect()
  if (drag.x >= bounds.left && drag.x <= bounds.right) {
    if (drag.y > bounds.bottom - 28) gridWrap.value.scrollTop += 12
    else if (drag.y < bounds.top + 56) gridWrap.value.scrollTop -= 12
  }
  updateDragSelection()
  scrollFrame = requestAnimationFrame(scrollWhileDragging)
}
function startSelection(event: PointerEvent, day: number, period: number) {
  if (!multiSelect.value || !canEdit.value || batchDialogVisible.value || drag || event.button !== 0 || !event.isPrimary) return
  event.preventDefault()
  if (event.currentTarget instanceof HTMLElement) event.currentTarget.focus({ preventScroll: true })
  drag = { pointerId: event.pointerId, day, period, x: event.clientX, y: event.clientY }
  selectRectangle(day, period)
  gridElement.value?.setPointerCapture(event.pointerId)
  window.addEventListener('blur', cancelBatch)
  scrollFrame = requestAnimationFrame(scrollWhileDragging)
}
function moveSelection(event: PointerEvent) {
  if (!drag || drag.pointerId !== event.pointerId) return
  drag.x = event.clientX
  drag.y = event.clientY
  updateDragSelection()
}
function finishSelection(event: PointerEvent) {
  if (!drag || drag.pointerId !== event.pointerId) return
  moveSelection(event)
  stopDrag()
  if (canEdit.value && selectedSlots.value.size > 0) batchDialogVisible.value = true
  else cancelBatch()
}
function cancelPointerSelection(event: PointerEvent) {
  if (drag?.pointerId === event.pointerId) cancelBatch()
}
function cancelSelectionWithKeyboard(event: KeyboardEvent) {
  if (!drag && selectedSlots.value.size === 0) return
  event.stopPropagation()
  event.preventDefault()
  cancelBatch()
}
function clickCell(event: MouseEvent, day: number, period: number) {
  if (!canEdit.value) return
  if (!multiSelect.value) cycle(day, period)
  else if (event.detail === 0) {
    selectedSlots.value = new Set([slotKey(day, period)])
    batchDialogVisible.value = true
  }
}
function applyBatch(preference: -1 | 1) {
  if (canEdit.value && multiSelect.value)
    for (const key of selectedSlots.value) grids.value[key] = preference
  cancelBatch()
}
function message(error: unknown) { return error instanceof Error ? error.message : '教师偏好请求失败，请重试' }
function checkedSettings(next: TeacherPreferenceSettings | null, semester: string, teacherId: number) {
  const counts = next?.rules?.periodCounts
  if (!next || next.semester !== semester || next.teacher?.id !== teacherId || !next.version
    || !counts || ![counts.morning, counts.afternoon, counts.evening].every(n => Number.isInteger(n) && n >= 1 && n <= 6)
    || typeof next.writable !== 'boolean' || !Array.isArray(next.slots))
    throw new Error('教师偏好数据不完整或范围已变化，请重新加载核对')
  const keys = new Set<string>()
  for (const slot of next.slots) {
    if (!slot || !Number.isInteger(slot.dayOfWeek) || slot.dayOfWeek < 1 || slot.dayOfWeek > 5
      || !Number.isInteger(slot.period) || slot.period < 1 || slot.period > totalPeriods(next.rules)
      || ![-1, 0, 1].includes(slot.preference) || keys.has(slotKey(slot.dayOfWeek, slot.period)))
      throw new Error('教师偏好时段数据无效，请重新加载核对')
    keys.add(slotKey(slot.dayOfWeek, slot.period))
  }
  return next
}
function apply(next: TeacherPreferenceSettings) {
  settings.value = next
  grids.value = Object.fromEntries(next.slots.map(slot => [slotKey(slot.dayOfWeek, slot.period), slot.preference]))
  saveError.value = ''
}
async function discardChanges() {
  if (saving.value) { ElMessage.info('正在保存教师偏好，请稍候'); return false }
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm('尚有未保存的教师偏好，是否放弃这些修改？', '未保存的修改', {
      confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning', autofocus: false,
    })
    return true
  } catch { return false }
}
async function loadTeacher(id: number) {
  resetMultiSelect()
  const sequence = ++generation
  const semester = props.semester
  selectedTeacher.value = id
  settings.value = null
  grids.value = {}
  loading.value = true
  loadError.value = ''
  saveError.value = ''
  try {
    const response = await teacherApi.getTeacherPreference(semester, id)
    if (sequence !== generation || !props.modelValue || semester !== props.semester) return
    if (response.code !== 0) throw new Error(response.message || '教师偏好读取失败')
    apply(checkedSettings(response.data, semester, id))
  } catch (error) {
    if (sequence === generation) loadError.value = message(error)
  } finally { if (sequence === generation) loading.value = false }
}
async function reload() {
  if (!await discardChanges()) return
  resetMultiSelect()
  const sequence = ++generation
  const semester = props.semester
  loading.value = true
  settings.value = null
  loadError.value = ''
  saveError.value = ''
  teachers.value = []
  try {
    const response = await teacherApi.listTeachers(semester)
    if (sequence !== generation || !props.modelValue || semester !== props.semester) return
    if (response.code !== 0 || !Array.isArray(response.data) || !response.data.every(teacher =>
      Number.isSafeInteger(teacher?.id) && teacher.id > 0 && typeof teacher.name === 'string' && teacher.name.trim()))
      throw new Error(response.message || '教师名单加载失败')
    teachers.value = response.data
    const id = response.data.find(t => t.id === selectedTeacher.value)?.id ?? response.data[0]?.id
    selectedTeacher.value = id
    if (id !== undefined) await loadTeacher(id)
  } catch (error) {
    if (sequence === generation) loadError.value = message(error)
  } finally { if (sequence === generation) loading.value = false }
}
async function changeTeacher(id: number) {
  if (id === selectedTeacher.value || !await discardChanges()) return
  await loadTeacher(id)
}
function cycle(day: number, period: number) {
  if (!canEdit.value) return
  const current = value(day, period)
  grids.value[slotKey(day, period)] = current === 0 ? 1 : current === 1 ? -1 : 0
}
async function save() {
  if (!settings.value || !canEdit.value || !dirty.value) return
  const scope = settings.value
  const sequence = generation
  saving.value = true
  saveError.value = ''
  try {
    const response = await teacherApi.saveTeacherPreference({ semester: scope.semester, teacherId: scope.teacher.id,
      version: scope.version, slots: draftSlots().filter(slot => slot.preference !== 0) })
    if (sequence !== generation || !props.modelValue || scope.semester !== props.semester) return
    if (response.code !== 0) throw new Error(response.message || '保存教师偏好失败')
    apply(checkedSettings(response.data, scope.semester, scope.teacher.id))
    ElMessage.success(`已保存 ${scope.teacher.name} 的教师偏好`)
  } catch (error) {
    if (sequence === generation) saveError.value = message(error)
  } finally { if (sequence === generation) saving.value = false }
}
async function close(done?: () => void) {
  if (!await discardChanges()) return
  if (done) done()
  else emit('update:modelValue', false)
}
watch(() => [props.modelValue, props.semester] as const, ([visible]) => {
  resetMultiSelect()
  generation++
  loading.value = false
  saving.value = false
  settings.value = null
  grids.value = {}
  if (visible) void reload()
}, { immediate: true })
watch(canEdit, editable => { if (!editable) resetMultiSelect() })
onBeforeUnmount(() => { generation++; resetMultiSelect() })
onBeforeRouteLeave(() => props.modelValue ? discardChanges() : true)
</script>

<template>
  <el-dialog :model-value="modelValue" title="教师偏好设置" width="760px" append-to-body
    :before-close="close" @update:model-value="emit('update:modelValue', $event)">
    <div class="preference-toolbar">
      <el-select :model-value="selectedTeacher" aria-label="选择教师" filterable
        placeholder="输入教师姓名搜索" no-match-text="未找到匹配的教师"
        :disabled="loading || saving || teachers.length === 0" @change="changeTeacher">
        <el-option v-for="teacher in teachers" :key="teacher.id" :label="teacher.name" :value="teacher.id" />
      </el-select>
      <el-button :disabled="loading || saving" @click="reload">重新加载</el-button>
      <el-button v-if="auth.roles.includes('ADMIN')" :disabled="!canEdit || !hasPreferences" @click="clearPreferences">清空已设置偏好</el-button>
    </div>
    <div class="preference-controls">
      <div class="preference-legend">
        <span class="prefer">绿色：尽量安排</span><span class="neutral">灰色：无偏好</span><span class="forbid">红色：避开</span>
      </div>
      <el-button :type="multiSelect ? 'primary' : undefined" :aria-pressed="multiSelect" :disabled="!canEdit" @click="toggleMultiSelect">
        {{ multiSelect ? '退出多选' : '多选' }}
      </el-button>
    </div>
    <p class="preference-hint">{{ multiSelect ? '拖动框选时段，松开后选择尽量安排或避开。' : '点击格子依次切换。' }}绿色尽量满足，红色时段不能排课。保存后不会自动移动已排课程，后续排课将使用这些设置。</p>
    <p v-if="!auth.roles.includes('ADMIN')" class="preference-hint">当前账号仅可查看教师偏好。</p>
    <p v-else-if="settings && !settings.writable" class="preference-hint">历史学期的教师偏好仅供查看。</p>
    <p v-if="scheduling" class="preference-hint">当前正在排课，完成后可修改教师偏好。</p>
    <p v-if="settings?.retainedSlotCount" class="preference-hint">另有 {{ settings.retainedSlotCount }} 个不在当前课表范围内的偏好，保存时将保留。</p>
    <p v-if="loading" role="status">正在加载教师偏好…</p>
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" role="alert" />
    <el-empty v-else-if="!loading && teachers.length === 0" description="该学期暂无可设置偏好的教师" :image-size="70" />
    <div v-if="settings" ref="gridWrap" class="preference-grid-wrap" :aria-busy="loading || saving">
      <div ref="gridElement" class="preference-grid" :class="{ 'multi-select': multiSelect }" aria-label="教师时间偏好"
        @pointermove="moveSelection" @pointerup="finishSelection" @pointercancel="cancelPointerSelection"
        @lostpointercapture="cancelPointerSelection" @keydown.esc="cancelSelectionWithKeyboard">
        <div class="pref-header">节次</div><div v-for="day in DAYS" :key="day" class="pref-header">{{ day }}</div>
        <template v-for="period in periods" :key="period">
          <div class="pref-period">第{{ period }}节</div>
          <button v-for="(day, index) in DAYS" :key="slotKey(index + 1, period)" type="button" class="pref-cell"
            :class="[value(index + 1, period) === 1 ? 'prefer' : value(index + 1, period) === -1 ? 'forbid' : 'neutral',
              { 'is-selected': selectedSlots.has(slotKey(index + 1, period)) }]"
            :data-day="index + 1" :data-period="period" :aria-pressed="multiSelect ? selectedSlots.has(slotKey(index + 1, period)) : undefined"
            :aria-label="`${day}第${period}节：${labels[value(index + 1, period)]}`" :disabled="!canEdit"
            @pointerdown="startSelection($event, index + 1, period)" @click="clickCell($event, index + 1, period)">
            {{ value(index + 1, period) === 0 ? '—' : labels[value(index + 1, period)] }}
          </button>
        </template>
      </div>
    </div>
    <el-alert v-if="saveError" class="preference-error" :title="saveError" type="error" :closable="false" role="alert" />
    <template #footer>
      <span v-if="dirty" class="preference-unsaved">有未保存的修改</span>
      <el-button :disabled="saving" @click="close()">关闭</el-button>
      <el-button v-if="auth.roles.includes('ADMIN')" type="primary" :loading="saving" :disabled="!canEdit || !dirty" @click="save">保存偏好</el-button>
    </template>
    <el-dialog v-model="batchDialogVisible" title="批量设置偏好" width="360px" append-to-body :close-on-click-modal="false" @close="cancelBatch">
      <p class="batch-hint">已选 {{ selectedSlots.size }} 个时段，统一设置为：</p>
      <div class="batch-actions">
        <el-button class="prefer" :disabled="!canEdit" @click="applyBatch(1)">尽量安排</el-button>
        <el-button class="forbid" :disabled="!canEdit" @click="applyBatch(-1)">避开</el-button>
      </div>
      <template #footer><el-button @click="cancelBatch">取消</el-button></template>
    </el-dialog>
  </el-dialog>
</template>

<style scoped>
.preference-toolbar { display: flex; gap: 12px; align-items: center; margin-bottom: 14px; }
.preference-toolbar .el-select { width: 240px; }
.preference-toolbar .el-button { margin-left: 0; }
.preference-controls { display: flex; justify-content: space-between; gap: 12px; align-items: center; }
.preference-legend { display: flex; gap: 12px; flex-wrap: wrap; }
.preference-legend span { padding: 5px 10px; border-radius: 6px; font-size: 12px; }
.preference-hint { color: #475569; font-size: 13px; line-height: 1.6; }
.preference-grid-wrap { max-height: clamp(152px, calc(70vh - 180px), 430px); overflow: auto; border: 1px solid #cbd5e1; border-radius: 8px; }
.preference-grid { display: grid; grid-template-columns: 76px repeat(5, minmax(0, 1fr)); }
.pref-header, .pref-period, .pref-cell { min-height: 38px; display: flex; justify-content: center; align-items: center; border: 0; border-right: 1px solid #e2e8f0; border-bottom: 1px solid #e2e8f0; font-size: 12px; }
.pref-header { position: sticky; top: 0; z-index: 1; background: #f1f5f9; color: #334155; font-weight: 600; }
.pref-period { background: #f8fafc; color: #334155; }
.pref-cell { cursor: pointer; font-family: inherit; }
.pref-cell:hover:enabled { box-shadow: inset 0 0 0 2px #64748b; }
.pref-cell:focus-visible { outline: 2px solid #2563eb; outline-offset: -3px; }
.pref-cell:disabled { cursor: default; }
.multi-select { user-select: none; touch-action: none; }
.multi-select .pref-cell:enabled { cursor: crosshair; }
.pref-cell.is-selected, .pref-cell.is-selected:hover:enabled { position: relative; box-shadow: inset 0 0 0 2px var(--el-color-primary); }
.pref-cell.is-selected::after { content: ''; position: absolute; inset: 0; background: var(--el-color-primary-light-8); opacity: .45; pointer-events: none; }
.batch-hint { margin: 0 0 16px; color: var(--el-text-color-regular); }
.batch-actions { display: flex; gap: 12px; }
.batch-actions .el-button { flex: 1; min-height: 40px; margin: 0; }
.prefer { background: #dcfce7; color: #166534; }
.neutral { background: #f1f5f9; color: #475569; }
.forbid { background: #fee2e2; color: #991b1b; }
.preference-error { margin-top: 12px; }
.preference-unsaved { margin-right: 12px; color: #92400e; font-size: 13px; }
</style>
