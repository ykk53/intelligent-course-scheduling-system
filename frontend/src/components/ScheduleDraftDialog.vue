<script setup lang="ts">
import { ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { scheduleApi } from '@/api'
import { useAuthStore } from '@/stores/auth'
import type { SaveSchedulePayload, ScheduleDraft, ScheduleDraftDetail } from '@/api/services/schedule.service'
import { confirmParticipationRestore } from '@/utils/confirmParticipationRestore'

const props = defineProps<{
  modelValue: boolean
  mode: 'save' | 'apply'
  semester: string
  payload: SaveSchedulePayload
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  saved: [draft: ScheduleDraft, restoredIds: number[]]
  apply: [draft: ScheduleDraftDetail]
  deleted: [previous: ScheduleDraft[], current: ScheduleDraft[]]
}>()
const auth = useAuthStore()
const rows = ref<ScheduleDraft[]>([])
const loading = ref(false)
const busySlot = ref<number | null>(null)
const busyAction = ref<'select' | 'delete'>('select')
const errorMessage = ref('')
let loadVersion = 0

async function load() {
  const version = ++loadVersion
  loading.value = true
  errorMessage.value = ''
  rows.value = []
  try {
    const res = await scheduleApi.getScheduleDrafts(props.semester)
    if (res.code !== 0 || !Array.isArray(res.data) || res.data.length !== 3) throw new Error(res.message || '方案列表加载失败')
    if (version === loadVersion) rows.value = res.data
  } catch (error) {
    if (version === loadVersion) errorMessage.value = error instanceof Error ? error.message : '方案列表加载失败'
  } finally { if (version === loadVersion) loading.value = false }
}

async function select(row: ScheduleDraft) {
  if (busySlot.value !== null || loading.value) return
  busySlot.value = row.slot
  busyAction.value = 'select'
  try {
    if (props.mode === 'apply') {
      const res = await scheduleApi.getScheduleDraft(props.semester, row.slot)
      if (res.code !== 0 || !res.data?.rules || !Array.isArray(res.data.placements)) throw new Error(res.message || '方案读取失败')
      emit('apply', res.data)
      return
    }
    if (row.name !== null) {
      await ElMessageBox.confirm(`是否覆盖方案 ${row.slot}「${row.name}」？原方案将被替换。`, '覆盖方案', {
        type: 'warning', confirmButtonText: '确认覆盖', cancelButtonText: '取消',
      })
    }
    const { value } = await ElMessageBox.prompt('请输入方案名称', '命名方案', {
      inputValue: '', inputPlaceholder: '1–50字，不能为空',
      inputValidator: value => !!value?.trim() && value.trim().length <= 50 || '请输入1–50字的方案名称',
      confirmButtonText: '保存方案', cancelButtonText: '取消', closeOnClickModal: false,
    })
    const payload = await confirmParticipationRestore(props.payload)
    const res = await scheduleApi.saveScheduleDraft(props.semester, row.slot, {
      ...payload, name: value.trim(), expectedVersion: row.version, expectedDraftId: row.id ?? undefined,
    })
    if (res.code !== 0 || !res.data) throw new Error(res.message || '方案保存失败')
    emit('saved', res.data, payload.participatingCourseIds || [...new Set(payload.placements.map(item => item.courseId))])
    ElMessage.success(`已保存到方案 ${row.slot}「${res.data.name}」`)
    await load()
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(error instanceof Error ? error.message : '方案操作失败，请重试')
      await load()
    }
  } finally { busySlot.value = null }
}

async function deleteDraft(row: ScheduleDraft) {
  if (busySlot.value !== null || loading.value || row.name === null) return
  busySlot.value = row.slot
  busyAction.value = 'delete'
  const previous = [...rows.value]
  try {
    if (!row.id) throw new Error('请刷新方案列表后重试')
    const res = await scheduleApi.deleteScheduleDraft(props.semester, row)
    if (res.code !== 0 || !Array.isArray(res.data) || res.data.length !== 3) throw new Error(res.message || '删除方案失败')
    rows.value = res.data
    emit('deleted', previous, res.data)
    ElMessage.success(`已删除「${row.name}」，后续方案已前移`)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除方案失败，请重试')
    await load()
  } finally { busySlot.value = null }
}

watch(() => props.modelValue, visible => { if (visible) void load() })
</script>

<template>
  <el-dialog :model-value="modelValue" title="方案草稿" width="620px" class="schedule-draft-dialog"
    append-to-body align-center :lock-scroll="true"
    :close-on-click-modal="busySlot === null" :close-on-press-escape="busySlot === null"
    :show-close="busySlot === null" @update:model-value="emit('update:modelValue', $event)">
    <p class="draft-description">{{ mode === 'save' ? '将当前学期所有班级的工作台安排保存到一个方案，当前已保存课表不变。' : '应用后仅替换工作台内容，需点击“保存修改”才能保存为当前课表。' }}</p>
    <div v-if="errorMessage" role="alert" class="draft-error">
      {{ errorMessage }} <el-button link type="primary" @click="load">重试</el-button>
    </div>
    <el-table v-else v-loading="loading" :data="rows" class="draft-table" empty-text="正在加载方案…">
      <el-table-column label="位置" width="90"><template #default="{ row }">方案 {{ row.slot }}</template></el-table-column>
      <el-table-column label="方案名称" min-width="260">
        <template #default="{ row }">
          <div class="draft-name">{{ row.name === null ? '空' : row.name }}</div>
          <div v-if="row.name !== null" class="draft-meta">{{ row.courseCount }} 门已排课程 · {{ row.updatedAt?.replace('T', ' ').slice(0, 19) }}</div>
          <div v-if="row.name !== null && !row.valid && row.invalidReason" class="draft-error">{{ row.invalidReason }}</div>
        </template>
      </el-table-column>
      <el-table-column label="操作" :width="mode === 'apply' ? 190 : 140" align="right">
        <template #default="{ row }">
          <el-button type="primary" plain :loading="busySlot === row.slot && busyAction === 'select'" :disabled="busySlot !== null || mode === 'apply' && (row.name === null || !row.valid)"
            @click="select(row)">{{ mode === 'save' ? '保存到此方案' : '应用' }}</el-button>
          <el-button v-if="mode === 'apply'" type="danger" plain :loading="busySlot === row.slot && busyAction === 'delete'"
            :disabled="busySlot !== null || row.name === null || !auth.roles.includes('ADMIN')" @click="deleteDraft(row)">删除</el-button>
        </template>
      </el-table-column>
    </el-table>
    <template #footer><el-button :disabled="busySlot !== null" @click="emit('update:modelValue', false)">关闭</el-button></template>
  </el-dialog>
</template>

<style scoped>
.draft-description { margin: 0 0 18px; color: var(--app-text-secondary); line-height: 1.7; }
.draft-name { color: var(--app-text-main); overflow-wrap: anywhere; }
.draft-meta { margin-top: 5px; color: var(--app-text-secondary); font-size: 12px; }
.draft-error { color: var(--el-color-danger); font-size: 12px; line-height: 1.6; }
</style>
