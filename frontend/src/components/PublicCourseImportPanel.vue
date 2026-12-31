<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import type { UploadFile } from 'element-plus'
import { getPublicCourseImport, importPublicCourses, deletePublicCourseImport } from '@/api/services/publicCourse.service'
import type { PublicCourseImportStatus } from '@/api/services/publicCourse.service'
import { useScheduleStore } from '@/stores/scheduleStore'
import { useAuthStore } from '@/stores/auth'
import { useCourseImportSettings } from '@/composables/useCourseImportSettings'

const props = defineProps<{ semester: string }>()
const emit = defineEmits<{ changed: [] }>()
const store = useScheduleStore()
const auth = useAuthStore()
const { excludeInternationalStudents } = useCourseImportSettings(() => props.semester)
const status = ref<PublicCourseImportStatus | null>(null)
const selected = ref<File | null>(null)
const loading = ref(true)
const error = ref('')
let active = true
onBeforeUnmount(() => { active = false })

async function load() {
  loading.value = true
  error.value = ''
  try {
    const res = await getPublicCourseImport(props.semester)
    if (res.code !== 0) throw new Error(res.message || '公共课导入记录加载失败')
    if (active) status.value = res.data
  } catch (e) {
    if (active) error.value = e instanceof Error ? e.message : '公共课导入记录加载失败'
  } finally { if (active) loading.value = false }
}
function select(file: UploadFile) {
  if (!file.raw) return
  if (!/\.xlsx?$/i.test(file.raw.name) || file.raw.size > 10 * 1024 * 1024) {
    ElMessage.warning('请选择10MB以内的.xls或.xlsx文件')
    selected.value = null
    return
  }
  selected.value = file.raw
}
async function parse() {
  if (store.semesterBusy || !selected.value || status.value) return
  store.semesterBusy = true
  try {
    const res = await importPublicCourses(selected.value, props.semester, excludeInternationalStudents.value)
    if (res.code !== 0) throw new Error(res.message || '公共课解析失败')
    if (!active) return
    status.value = res.data
    selected.value = null
    const filtered = res.data.filteredEntries?.length
    ElMessage.success(`公共课解析并校验成功，已固定 ${res.data.courseCount} 个课程卡片${filtered ? `，已过滤 ${filtered} 条专业课内容` : ''}`)
    emit('changed')
  } catch (e) { ElMessage.error(e instanceof Error ? e.message : '公共课导入失败，请刷新核对后重试') }
  finally { store.semesterBusy = false }
}
async function remove() {
  if (!status.value || store.semesterBusy) return
  try {
    await ElMessageBox.confirm('删除这份公共课导入数据及其全部固定卡片？普通教学任务和已排位置将保留。', '删除公共课导入', { type: 'warning', confirmButtonText: '删除公共课', cancelButtonText: '取消' })
    if (!active || !status.value) return
    store.semesterBusy = true
    const res = await deletePublicCourseImport(props.semester, status.value.id)
    if (res.code !== 0) throw new Error(res.message || '删除失败')
    if (!active) return
    status.value = null
    ElMessage.success('已删除公共课导入数据及对应课程卡片')
    emit('changed')
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') ElMessage.error(e instanceof Error ? e.message : '删除失败，请刷新核对')
  } finally { store.semesterBusy = false }
}
onMounted(load)
</script>

<template>
  <div class="bento-card public-import-card" v-loading="loading">
    <header class="card-header">
      <div>
        <div class="import-title">
          <h2>公共课导入</h2>
          <span class="optional-label">可选</span>
        </div>
        <p>请先导入当前学期的教学任务表。公共课表中与任务表课程名相同的条目会自动过滤，教师、班级和时间不参与比对。已有课表时也可导入，保留已保存位置；新增公共课校验成功后锁定占位，可在卡片详情中解锁。</p>
      </div>
    </header>
    <el-alert v-if="error" :title="error" type="warning" :closable="false">
      <el-button link @click="load">重新加载</el-button>
    </el-alert>
    <template v-else-if="status">
      <div class="imported-file" role="status">
        <div><strong>{{ status.fileName }}</strong><p>解析并校验成功 · {{ status.courseCount }} 个课程卡片 · {{ status.classCount }} 个班级 · {{ status.occupiedUnits }} 节班级占位</p></div>
        <el-button v-if="auth.roles.includes('ADMIN')" type="danger" plain :disabled="store.semesterBusy" @click="remove">删除公共课导入</el-button>
      </div>
      <p v-if="status.filteredEntries" class="filter-receipt" role="status">本次按任务表课程名过滤了 {{ status.filteredEntries.length }} 条专业课内容（按源表单元格内条目计数）。</p>
      <details v-if="status.filteredEntries?.length" class="filtered-details">
        <summary>查看过滤明细（{{ status.filteredEntries.length }} 条）</summary>
        <ul><li v-for="(entry, index) in status.filteredEntries" :key="index">{{ entry.courseName }} · {{ entry.sheetName }}!{{ entry.cell }}</li></ul>
      </details>
    </template>
    <template v-else>
      <div class="upload-area">
        <el-upload class="custom-upload" drag action="#" accept=".xls,.xlsx" :auto-upload="false" :show-file-list="false" :multiple="false"
          :disabled="store.semesterBusy || !auth.roles.includes('ADMIN')" :on-change="select">
          <div class="el-upload__text">
            <span v-if="selected" class="file-selected">📄 {{ selected.name }}</span>
            <span v-else>将公共课表拖到此处，或 <em>点击上传</em></span>
          </div>
        </el-upload>
      </div>
      <div class="public-import-actions"><el-button :disabled="!selected || store.semesterBusy" @click="parse">解析并校验公共课</el-button></div>
    </template>
  </div>
</template>

<style scoped>
.public-import-card { padding: 16px; }
.card-header { display: flex; align-items: center; justify-content: space-between; margin-bottom: 20px; }
.import-title { display: flex; align-items: center; gap: 8px; }
.card-header h2 { margin: 0; color: #0f172a; font-size: 15px; font-weight: 700; letter-spacing: -0.5px; }
.optional-label { font-size: 12px; font-weight: 400; color: #94a3b8; }
.card-header p, .imported-file p { margin: 6px 0 0; color: #64748b; font-size: 12px; }
.imported-file { display: flex; justify-content: space-between; align-items: center; gap: 20px; padding: 18px; border: 1px solid #e2e8f0; border-radius: 12px; }
.imported-file strong { font-size: 14px; }
.filter-receipt, .filtered-details { margin: 12px 0 0; font-size: 12px; color: var(--app-text-secondary, #64748b); }
.filtered-details summary { cursor: pointer; }
.filtered-details ul { max-height: 240px; overflow-y: auto; padding-left: 20px; }
.upload-area { margin-bottom: 24px; }
:deep(.custom-upload .el-upload-dragger) { border: 2px dashed #cbd5e1; border-radius: 16px; background: #f8fafc; transition: all 0.2s; }
:deep(.custom-upload .el-upload-dragger:hover) { border-color: #3b82f6; background: #eff6ff; }
.file-selected { color: #10b981; font-weight: 600; font-size: 14px; }
.public-import-actions { display: flex; justify-content: flex-end; }
em { color: var(--el-color-primary); font-style: normal; }
</style>
