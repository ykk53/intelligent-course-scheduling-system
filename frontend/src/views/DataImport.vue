<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { onBeforeRouteLeave, useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import type { TooltipInstance, UploadFile } from 'element-plus'
import { QuestionFilled } from '@element-plus/icons-vue'
import { HttpError } from '@/api/http'
import { useScheduleStore } from '@/stores/scheduleStore'
import { courseApi } from '@/api'
import { useSemesterStore } from '@/stores/semesters'
import { onBeforeUnmount } from 'vue'
import { useCourseImportSettings } from '@/composables/useCourseImportSettings'
import PublicCourseImportPanel from '@/components/PublicCourseImportPanel.vue'

const router = useRouter()
const store = useScheduleStore()
const semesters = useSemesterStore()
let pageActive = true
const pageSemester = semesters.selectedCode
store.activateSemester(pageSemester)
onBeforeUnmount(() => { pageActive = false; store.semesterBusy = false })
onBeforeRouteLeave(() => { if (store.semesterBusy) { ElMessage.warning('请等待课程导入完成后再离开'); return false } return true })
const selectedFile = ref<File | null>(null)
const importHelp = ref<TooltipInstance>()
const { excludeInternationalStudents, autoFillCampusByGrade, campusGrade } = useCourseImportSettings(() => pageSemester)

function errorMessage(error: unknown, fallback: string) {
  if (error instanceof Error && ['AbortError', 'TimeoutError'].includes(error.name)) {
    return '请求超时或已取消，请刷新页面核对后重试'
  }
  if (error instanceof TypeError && /fetch|network|load failed/i.test(error.message)) {
    return '网络连接失败，请检查后端服务状态后重试'
  }
  if (error instanceof HttpError && typeof error.data === 'object' && error.data !== null
      && 'message' in error.data && typeof error.data.message === 'string') return error.data.message
  return error instanceof Error ? error.message : fallback
}

const currentPage = ref(1)
const pageSize = ref(50)
const coursesLoading = ref(false)
const coursesError = ref('')
let coursesLoadSequence = 0

const route = useRoute()
const focusedCourse = computed(() => route.query.taskSemester === pageSemester ? Number(route.query.taskCourse) : 0)
watch([focusedCourse, () => store.courses, coursesLoading], async ([id, courses, loading]) => {
  if (!id || loading || !pageActive) return
  const index = courses.findIndex(row => Number(row.id) === id)
  if (index < 0) return
  currentPage.value = Math.floor(index / pageSize.value) + 1
  await nextTick()
  document.querySelector('.task-course-focus')?.scrollIntoView({ block: 'center' })
}, { immediate: true })

const previewCourses = computed(() => {
  const start = (currentPage.value - 1) * pageSize.value
  return store.courses.slice(start, start + pageSize.value)
})

function currentSemester() {
  return pageSemester
}

async function loadCoursesBySemester(semester: string) {
  const sequence = ++coursesLoadSequence
  const isCurrent = () => pageActive && store.semesterCode === semester && sequence === coursesLoadSequence
  coursesLoading.value = true
  coursesError.value = ''
  try {
    const records = await courseApi.getAllCourses(semester)
    if (!isCurrent()) return
    store.setImportedCourses(records)
    store.setImportDone(records.length > 0)
  } catch (error) {
    if (!isCurrent()) return
    coursesError.value = errorMessage(error, '完整课程名单加载失败，请重试')
    store.setImportDone(false)
    throw error
  } finally { if (isCurrent()) coursesLoading.value = false }
}

function onOperation(event: Event) {
  const detail = (event as CustomEvent<{semester?: string; operation?: string}>).detail
  if (detail?.operation && detail.semester === currentSemester() && !store.workbenchDirty) void retryCourses()
}
onMounted(() => window.addEventListener('agent-schedule-updated', onOperation))
onBeforeUnmount(() => window.removeEventListener('agent-schedule-updated', onOperation))

async function retryCourses() {
  try { await loadCoursesBySemester(currentSemester()) } catch { /* Visible error remains for retry. */ }
}

function beforeUpload() {
  return false
}

function onFileChange(uploadFile: UploadFile) {
  const raw = uploadFile.raw
  if (!raw) return
  if (!/\.(xls|xlsx)$/i.test(raw.name)) {
    selectedFile.value = null
    ElMessage.warning('请选择 .xls 或 .xlsx 格式的 Excel 文件')
    return
  }
  selectedFile.value = raw
  ElMessage.info(`已选择文件：${raw.name}`)
}

async function parseAndValidate() {
  if (store.semesterBusy) return
  const semester = currentSemester()
  if (!selectedFile.value) {
    ElMessage.warning('请先选择《教学任务》Excel 文件')
    return
  }

  store.semesterBusy = true
  coursesLoadSequence++
  coursesLoading.value = false
  coursesError.value = ''
  try {
    // Read the same per-account/semester preference used by the settings switch.
    const res = await courseApi.importCourseTask(selectedFile.value, semester, excludeInternationalStudents.value, autoFillCampusByGrade.value, campusGrade.value)
    if (!res || res.code !== 0) {
      throw new Error(res?.message || '导入失败')
    }

    if (!pageActive || store.semesterCode !== semester) return
    const preview = res?.data?.previewCourses || []
    currentPage.value = 1
    store.setImportedCourses(preview)
    store.setImportDone(false)
    const excluded = res.data?.excludedRows ?? 0
    ElMessage.success(`导入完成，共 ${res.data?.successRows ?? preview.length} 条任务${excluded > 0 ? `，已排除 ${excluded} 条留学生任务` : ''}`)
    try { await loadCoursesBySemester(semester) } catch {
      ElMessage.warning('导入已完成，完整课程列表刷新失败，请刷新页面；无需重复导入')
    }
  } catch (error: unknown) {
    ElMessage.error(errorMessage(error, '导入失败，请检查文件内容'))
  } finally { if (pageActive) store.semesterBusy = false }
}

function goNextStep() {
  if (coursesLoading.value || coursesError.value) {
    ElMessage.warning('完整课程名单尚未加载，请先重新加载课程')
    return
  }
  if (!store.workflow.importDone) {
    ElMessage.warning('请先完成导入数据')
    return
  }
  router.push('/schedule')
}

onMounted(async () => {
  try {
    await loadCoursesBySemester(currentSemester())
  } catch {
    // ignore bootstrap error
  }
})
</script>

<template>
  <section class="page-section import-page">
    <div class="content-wrapper">
      <div class="bento-card upload-card">
        <header class="card-header">
          <div>
            <div class="import-title">
              <h2>基础数据导入</h2>
              <el-tooltip
                ref="importHelp"
                content="课程名称、课程代码、教学班组成、教学班必填；优先按任务总学时计算节数，课程总学时用于展示。兼容旧表总学时及理论/实验/实践分项；教师、周次可选。排课规则中可设置留学生过滤和无校区列时按年级填充校区：所设年级下沙，其余仓前，默认26级且开启。"
                placement="bottom-start"
                effect="light"
                :trigger="['hover', 'focus']"
                :trigger-keys="[]"
                :show-after="0"
                :hide-after="100"
                :popper-style="{ maxWidth: 'min(360px, calc(100vw - 32px))', lineHeight: '1.8' }"
              >
                <button type="button" class="import-help-button" aria-label="查看导入字段要求" @click="importHelp?.onOpen()" @keydown.esc.stop="importHelp?.onClose()">
                  <el-icon><QuestionFilled /></el-icon>
                </button>
              </el-tooltip>
            </div>
            <p>支持按列名识别、调整列顺序及额外字段；悬停或点击问号查看必填字段</p>
          </div>
        </header>

        <div class="upload-area">
          <el-upload
            class="custom-upload"
            drag
            action="#"
            accept=".xls,.xlsx"
            :disabled="store.semesterBusy"
            :show-file-list="false"
            :auto-upload="false"
            :multiple="false"
            :before-upload="beforeUpload"
            :on-change="onFileChange"
          >
            <div class="el-upload__text">
              <span v-if="selectedFile" class="file-selected">📄 {{ selectedFile.name }}</span>
              <span v-else>将文件拖到此处，或 <em>点击上传</em></span>
            </div>
          </el-upload>
        </div>

        <div class="actions">
          <el-button :loading="store.semesterBusy" @click="parseAndValidate">解析并校验数据</el-button>
          <el-button type="primary" :disabled="!store.workflow.importDone || store.semesterBusy || coursesLoading || !!coursesError" @click="goNextStep">
            下一步：智能排课
          </el-button>
        </div>
      </div>

      <PublicCourseImportPanel :semester="pageSemester" @changed="retryCourses" />

      <div class="bento-card preview-card">
        <el-alert v-if="coursesError" :title="coursesError" type="error" :closable="false">
          <el-button link type="primary" :disabled="coursesLoading || store.semesterBusy" @click="retryCourses">重新加载课程</el-button>
        </el-alert>
        <header class="card-header">
          <h2>数据预览</h2>
          <span class="count-badge" v-if="store.courses.length > 0">
            已解析 {{ store.courses.length }} 门课程
          </span>
        </header>
        
        <div class="preview-table-shell">
          <table class="native-preview-table">
            <thead>
              <tr>
                <th style="width: 23%;">课程名称</th>
                <th style="width: 15%;">教师</th>
                <th style="width: 24%;">教学班组成</th>
                <th style="width: 8%;">校区</th>
                <th style="width: 10%;">总学时</th>
                <th style="width: 12%;">周次</th>
                <th style="width: 8%;">节数</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="(row, index) in previewCourses" :key="index" :class="{ 'task-course-focus': focusedCourse === Number(row.id) }">
                <td><div class="truncate" :title="row.name">{{ row.name }}</div></td>
                <td><div class="truncate" :title="row.teacher">{{ row.teacher }}</div></td>
                <td><div class="truncate" :title="row.classGroup">{{ row.classGroup }}</div></td>
                <td>{{ row.campus || '—' }}</td>
                <td>{{ row.duration }}</td>
                <td><div class="truncate" :title="row.weeks">{{ row.weeks }}</div></td>
                <td>{{ row.lessonCount }}</td>
              </tr>
              <tr v-if="previewCourses.length === 0">
                <td colspan="7" class="empty-text">
                  <div class="empty-state">
                    暂无预览数据，请先上传并解析 Excel 文件
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
          <div class="pagination-wrapper" v-if="store.courses.length > 0">
            <el-pagination
              v-model:current-page="currentPage"
              v-model:page-size="pageSize"
              :page-sizes="[50, 100, 200]"
              layout="total, sizes, prev, pager, next"
              :total="store.courses.length"
            />
          </div>
        </div>
      </div>
    </div>
  </section>
</template>

<style scoped>
.import-title { display: flex; align-items: center; gap: 8px; }
.import-help-button { display: inline-flex; align-items: center; justify-content: center; width: 32px; height: 32px; padding: 0; border: 0; border-radius: 50%; background: transparent; color: var(--app-text-secondary); cursor: pointer; font-size: 19px; }
.import-help-button:hover { color: var(--app-primary); background: var(--app-primary-soft); }
.import-help-button:focus-visible { outline: 2px solid var(--app-primary); outline-offset: 2px; }

.pagination-wrapper {
  padding: 16px;
  display: flex;
  justify-content: flex-end;
  border-top: 1px solid #f1f5f9;
}

.import-page {
  width: 100%;
  box-sizing: border-box;
  position: relative;
  min-height: 100vh;
  padding: 0;
  background: #ffffff;
  overflow: hidden;
}

.content-wrapper {
  width: 100%;
  box-sizing: border-box;
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  gap: 24px;
}

.bento-card {
  background: rgba(255, 255, 255, 0.9);
  border: 1px solid rgba(226, 232, 240, 0.8);
  border-radius: 20px;
  padding: 16px;
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.03);
  backdrop-filter: blur(12px);
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 20px;
}

.card-header h2 {
  margin: 0;
  color: #0f172a;
  font-size: 15px;
  font-weight: 700;
  letter-spacing: -0.5px;
}

.card-header p {
  margin: 6px 0 0;
  color: #64748b;
  font-size: 12px;
}

.count-badge {
  padding: 6px 12px;
  background: #eff6ff;
  color: #3b82f6;
  border-radius: 999px;
  font-size: 13px;
  font-weight: 600;
}

.upload-area {
  margin-bottom: 24px;
}

:deep(.custom-upload .el-upload-dragger) {
  border: 2px dashed #cbd5e1;
  border-radius: 16px;
  background: #f8fafc;
  transition: all 0.2s;
}

:deep(.custom-upload .el-upload-dragger:hover) {
  border-color: #3b82f6;
  background: #eff6ff;
}

.file-selected {
  color: #10b981;
  font-weight: 600;
  font-size: 14px;
}

.actions {
  display: flex;
  justify-content: flex-end;
  gap: 16px;
}

.bento-btn {
  height: 44px;
  padding: 0 24px;
  border-radius: 12px;
  border: 1px solid #e2e8f0;
  background: #fff;
  color: #475569;
  font-size: 14px;
  font-weight: 700;
  display: inline-flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
  transition: all 0.2s;
}

.bento-btn:hover:not(:disabled) {
  background: #f1f5f9;
  border-color: #cbd5e1;
  color: #0f172a;
}

.bento-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.bento-btn.primary {
  background: #3b82f6;
  border-color: #3b82f6;
  color: #fff;
  box-shadow: 0 4px 12px rgba(59, 130, 246, 0.25);
}

.bento-btn.primary:hover:not(:disabled) {
  background: #2563eb;
  border-color: #2563eb;
  box-shadow: 0 6px 16px rgba(59, 130, 246, 0.35);
}

.bento-btn.primary .arrow {
  transition: transform 0.2s;
}

.bento-btn.primary:hover:not(:disabled) .arrow {
  transform: translateX(4px);
}

.preview-table-shell {
  height: 400px;
  overflow-y: auto;
  overflow-x: auto;
  border-radius: 12px;
  border: 1px solid #e2e8f0;
  background: #fff;
}

/* 原生表格优化，避免 flex 推挤时的 JS 布局抖动卡顿 */
.native-preview-table {
  width: 100%;
  min-width: 1000px;
  border-collapse: collapse;
  table-layout: fixed;
}

.native-preview-table th,
.native-preview-table td {
  border-bottom: 1px solid #e2e8f0;
  padding: 14px 16px;
  text-align: left;
  font-size: 13px;
  color: #334155;
  white-space: nowrap;
}

.native-preview-table th {
  background: #f8fafc;
  font-weight: 600;
  position: sticky;
  top: 0;
  z-index: 10;
}

.native-preview-table th::after {
  content: '';
  position: absolute;
  left: 0;
  right: 0;
  bottom: 0;
  height: 1px;
  background: #e2e8f0;
}

.native-preview-table tr:hover td {
  background: #f1f5f9;
}

.truncate {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.empty-text {
  text-align: center !important;
  padding: 60px !important;
}

.empty-state {
  color: #94a3b8;
  font-size: 14px;
}

@media (max-width: 768px) {
  .import-page {
  width: 100%;
  box-sizing: border-box;
    padding: 16px;
  }
  .bento-card {
    padding: 20px;
  }
  .actions {
    flex-direction: column;
  }
  .bento-btn {
    width: 100%;
    justify-content: center;
  }
}
.task-course-focus td { background: #e3f0ff; color: #134987; font-weight: 600; }
</style>
