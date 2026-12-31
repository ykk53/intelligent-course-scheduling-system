<script setup lang="ts">
import { getAllCourses } from '@/api/services/course.service'
import { getScheduleBySemester } from '@/api/services/schedule.service'
import { computed, nextTick, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useRouter } from 'vue-router'
import { useScheduleStore } from '@/stores/scheduleStore'
import { useSemesterStore } from '@/stores/semesters'
import { openPrintWindow, printPapers, printTimetable } from '@/utils/printTimetable'
import TimetablePaper from '@/components/TimetablePaper.vue'
import { disjointPublicWeeks } from '@/utils/coursePlacements'
import { formatSemesterName } from '@/utils/semesterName'
import type { TimetablePeriod } from '@/types/systemSettings'

const router = useRouter()
const store = useScheduleStore()
const semesters = useSemesterStore()
const selectedClass = ref(store.classGroups[0] || '')

const currentSemesterCode = computed(() => semesters.selectedCode)
const loading = ref(false)
const loadError = ref('')
const reload = ref(0)

const semester = computed(() => currentSemesterCode.value ? formatSemesterName(currentSemesterCode.value) : '课表导出')

const termStart = computed(() => {
  const matched = currentSemesterCode.value.match(/(20\d{2})-(20\d{2})-([12])/)
  if (semesters.selected?.startDate) return semesters.selected.startDate
  if (!matched) return '--'
  const startYear = Number.parseInt(matched[1]!, 10)
  const endYear = Number.parseInt(matched[2]!, 10)
  const term = matched[3]
  return term === '1' ? `${startYear}-09-01` : `${endYear}-02-01`
})
const termEnd = computed(() => {
  const matched = currentSemesterCode.value.match(/(20\d{2})-(20\d{2})-([12])/)
  if (semesters.selected?.endDate) return semesters.selected.endDate
  if (!matched) return '--'
  const endYear = Number.parseInt(matched[2]!, 10)
  const term = matched[3]
  return term === '1' ? `${endYear}-01-31` : `${endYear}-07-31`
})
const printTime = computed(() => {
  const now = new Date()
  const y = now.getFullYear()
  const m = `${now.getMonth() + 1}`.padStart(2, '0')
  const d = `${now.getDate()}`.padStart(2, '0')
  return `${y}-${m}-${d}`
})

function majorOf(className: string) {
  if (className.includes('地信')) return '地理信息科学'
  if (className.includes('软工')) return '软件工程'
  if (className.includes('计科')) return '计算机科学与技术'
  return '未知专业'
}
const major = computed(() => majorOf(selectedClass.value))

type Placement = (typeof store.savedPlacements)[number]

const placementsByClass = computed(() => {
  const map = new Map<string, Placement[]>()
  for (const placement of store.savedPlacements) {
    const list = map.get(placement.className)
    if (list) list.push(placement)
    else map.set(placement.className, [placement])
  }
  return map
})

function getCellFor(className: string, day: string, period: TimetablePeriod) {
  const placements = (placementsByClass.value.get(className) || []).filter(item => item.day === day
    && item.startUnit <= period.end && item.startUnit + item.span - 1 >= period.start)
  const lines = placements.map(placement => {
    const course = store.courses.find(item => item.id === placement.courseId)
    if (!course) return `课程 ${placement.courseId} / 第${placement.startUnit}–${placement.startUnit + placement.span - 1}节`
    const range = `(${placement.startUnit}–${placement.startUnit + placement.span - 1}节) ${course.weeks || '1-16周'}`
    return `${course.name} / ${range} / ${course.teacher}`
  })
  if (!lines.length) return null
  const conflict = placements.some((left, i) => placements.some((right, j) => j > i
    && !disjointPublicWeeks(store.courses.find(c => c.id === left.courseId), store.courses.find(c => c.id === right.courseId))
    && Math.max(left.startUnit, right.startUnit, period.start)
      <= Math.min(left.startUnit + left.span - 1, right.startUnit + right.span - 1, period.end)))
  return { info: lines.join('\n'), conflict }
}

function getCell(day: string, period: TimetablePeriod) {
  return getCellFor(selectedClass.value, day, period)
}

const singlePaperHost = ref<HTMLElement | null>(null)
const batchContainer = ref<HTMLElement | null>(null)
const batchRendering = ref(false)
const batchPreparing = ref(false)
const batchClasses = computed(() => {
  const withPlacements = new Set(placementsByClass.value.keys())
  return store.classGroups.filter(className => withPlacements.has(className))
})

watch([currentSemesterCode, reload], async ([code], _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  loadError.value = ''
  if (!code || store.semesterCode !== code) return
  if (store.savedRules && store.savedPlacements.length && store.courses.length) {
    loading.value = false
    return
  }
  loading.value = true
  try {
    const [courses, response] = await Promise.all([getAllCourses(code), getScheduleBySemester(code)])
    if (!active || store.semesterCode !== code) return
    if (response.code !== 0 || !response.data?.rules) throw new Error(response.message || '课表加载失败')
    const data = response.data
    store.setCourses(courses)
    store.publicClassNames = data.publicClassNames ?? []
    store.savedRules = data.rules
    store.savedSourceTaskId = data.sourceTaskId || ''
    store.savedPlacements = data.placements
    store.setImportDone(!!courses.length)
    store.setScheduleDone(!!data.placements.length)
    if (!data.placements.length) loadError.value = '当前学期没有已保存的课表'
  } catch (error) {
    if (active) loadError.value = error instanceof Error ? error.message : '课表恢复失败'
  } finally {
    if (active) loading.value = false
  }
}, { immediate: true })

watch(batchClasses, classes => {
  if (!classes.includes(selectedClass.value)) selectedClass.value = classes[0] ?? ''
}, { immediate: true })

function batchGetCell(className: string) {
  return (day: string, period: TimetablePeriod) => getCellFor(className, day, period)
}

function goPrevStep() {
  router.push('/schedule')
}

function exportPdf() {
  try {
    const paper = singlePaperHost.value?.querySelector('.paper')
    if (!paper) throw new Error('请先选择有课表的班级')
    // Pass the visible paper explicitly so a hidden batch render can never be printed by mistake.
    printTimetable(`${semester.value} ${selectedClass.value}课表`, [paper])
  } catch (error) { ElMessage.error(error instanceof Error ? error.message : '课表打印失败') }
}

async function exportPdfBatch() {
  if (batchPreparing.value || batchClasses.value.length === 0) return
  let target: Window | null = null
  try {
    // Open the window while the click is still the active user gesture.
    target = openPrintWindow(`${semester.value} 全部班级课表`)
    batchPreparing.value = true
    batchRendering.value = true
    await nextTick()
    const papers = Array.from(batchContainer.value?.querySelectorAll('.paper') || [])
    printPapers(target, papers)
    ElMessage.success(`已生成 ${papers.length} 个班级的课表，请在打印窗口保存 PDF`)
  } catch (error) {
    target?.close()
    ElMessage.error(error instanceof Error ? error.message : '课表打印失败')
  } finally {
    batchRendering.value = false
    batchPreparing.value = false
  }
}
</script>

<template>
  <section v-loading="loading" class="page-section export-page">
    <el-alert v-if="loadError" type="warning" :closable="false" :title="loadError">
      <el-button @click="reload++">重新加载</el-button>
    </el-alert>
    <el-card class="workspace-shell" shadow="never">
      <div class="toolbar page-toolbar">
        <div class="left-tools">
          <el-select v-model="selectedClass" placeholder="请选择班级" style="width: 220px">
            <el-option v-for="item in batchClasses" :key="item" :label="item" :value="item" />
          </el-select>
          <el-button @click="goPrevStep">上一步：智能排课</el-button>
        </div>
        <div class="right-tools">
          <el-button :loading="batchPreparing" :disabled="batchClasses.length === 0 || batchPreparing"
            @click="exportPdfBatch">批量生成 PDF（{{ batchClasses.length }} 个班）</el-button>
          <el-button type="primary" :disabled="loading || !selectedClass" @click="exportPdf">生成标准格式 PDF</el-button>
        </div>
      </div>
    </el-card>

    <div ref="singlePaperHost" class="scroll-container workspace-shell">
      <TimetablePaper
        :class-name="selectedClass"
        :major="major"
        :semester="semester"
        :term-start="termStart"
        :term-end="termEnd"
        :print-time="printTime"
        :get-cell="getCell"
        :rules="store.savedRules || undefined"
      />
    </div>
    <div v-if="batchRendering" ref="batchContainer" class="batch-render" aria-hidden="true">
      <TimetablePaper
        v-for="className in batchClasses"
        :key="className"
        :class-name="className"
        :major="majorOf(className)"
        :semester="semester"
        :term-start="termStart"
        :term-end="termEnd"
        :print-time="printTime"
        :get-cell="batchGetCell(className)"
        :rules="store.savedRules || undefined"
      />
    </div>
  </section>
</template>

<style scoped>
.export-page {
  max-width: 100%;
  overflow: hidden;
}

.toolbar {
  align-items: center;
}

.left-tools {
  display: flex;
  align-items: center;
  gap: 10px;
}

.right-tools {
  display: flex;
  align-items: center;
  gap: 10px;
}

.batch-render {
  display: none;
}

.scroll-container {
  width: 100%;
  max-height: calc(100vh - 210px);
  overflow-y: auto;
  padding: 10px;
}

</style>
