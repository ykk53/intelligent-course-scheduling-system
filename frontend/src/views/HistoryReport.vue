<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { onBeforeRouteLeave } from 'vue-router'
import { reportApi, scheduleApi } from '@/api'
import { printTimetable } from '@/utils/printTimetable'
import { useSemesterStore } from '@/stores/semesters'
import { useScheduleStore } from '@/stores/scheduleStore'
import TimetablePaper from '@/components/TimetablePaper.vue'
import { formatSemesterName } from '@/utils/semesterName'
import type { HistoricalTimetableEntry } from '@/api/services/report.service'
import type { ScheduleRules, TimetablePeriod } from '@/types/systemSettings'

const semesters = useSemesterStore()
const scheduleStore = useScheduleStore()
const savedRules = ref<ScheduleRules>()
let alive = true
let timetableRequest = 0
const selectedClass = ref('')
const importing = ref(false)
const fileInputRef = ref<HTMLInputElement | null>(null)
const historicalClassGroups = ref<string[]>([])
const historicalEntries = ref<HistoricalTimetableEntry[]>([])
const currentSemesterCode = ref(semesters.selectedCode)

const semester = computed(() => currentSemesterCode.value ? formatSemesterName(currentSemesterCode.value) : '历史课表')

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
const classOptions = computed(() => historicalClassGroups.value)
const hasHistoricalData = computed(() => historicalClassGroups.value.length > 0)
const emptyText = computed(() => {
  if (!currentSemesterCode.value) return '请先在右上角选择学期'
  return `${semester.value} 暂无导入的历史课表数据`
})

const DAY_TO_NUM: Record<string, number> = {
  周一: 1,
  周二: 2,
  周三: 3,
  周四: 4,
  周五: 5,
  周六: 6,
  周日: 7,
}

const major = computed(() => {
  const cls = selectedClass.value
  if (cls.includes('地信')) return '地理信息科学'
  if (cls.includes('软工')) return '软件工程'
  if (cls.includes('计科')) return '计算机科学与技术'
  return '未知专业'
})

function getCell(day: string, period: TimetablePeriod) {
  const dayNum = DAY_TO_NUM[day]
  const historicalCellItems = historicalEntries.value.filter((item) => {
    if (item.dayOfWeek !== dayNum) return false
    const itemEnd = item.startUnit + item.spanUnits - 1
    return item.startUnit <= period.end && itemEnd >= period.start
  })
  if (historicalCellItems.length > 0) {
    const info = historicalCellItems
      .map((item) => {
        const weeks = item.weeksText || '周次未标注'
        const location = item.location || '地点未标注'
        const teacher = item.teacherName || '教师未标注'
        return `${item.courseName} / ${weeks} / ${location} / ${teacher}`
      })
      .join('\n')
    const conflict = savedRules.value !== undefined && historicalCellItems.some((left, i) => historicalCellItems.some((right, j) => j > i
      && Math.max(left.startUnit, right.startUnit, period.start) <= Math.min(left.startUnit + left.spanUnits - 1, right.startUnit + right.spanUnits - 1, period.end)))
    return { info, conflict }
  }
  return null
}

async function loadHistoricalClasses() {
  if (!currentSemesterCode.value) {
    historicalClassGroups.value = []
    selectedClass.value = ''
    historicalEntries.value = []
    return
  }
  const code = currentSemesterCode.value
  const res = await reportApi.listHistoricalClasses(code)
  if (!alive || code !== currentSemesterCode.value) return
  if (!res || res.code !== 0) {
    throw new Error(res?.message || '历史班级加载失败')
  }
  historicalClassGroups.value = res.data?.classGroups || []
  if (res.data?.semesterCode && res.data.semesterCode !== currentSemesterCode.value) {
    currentSemesterCode.value = res.data.semesterCode
    localStorage.setItem('schedule-semester-selection', res.data.semesterCode)
  }

  if (!selectedClass.value && historicalClassGroups.value.length > 0) {
    selectedClass.value = historicalClassGroups.value[0] || ''
  } else if (
    historicalClassGroups.value.length > 0 &&
    !historicalClassGroups.value.includes(selectedClass.value)
  ) {
    selectedClass.value = historicalClassGroups.value[0] || ''
  } else if (historicalClassGroups.value.length === 0) {
    selectedClass.value = ''
    historicalEntries.value = []
  }
}

async function loadHistoricalTimetable() {
  if (!currentSemesterCode.value || !selectedClass.value) {
    historicalEntries.value = []
    return
  }

  const code = currentSemesterCode.value
  const cls = selectedClass.value
  const request = ++timetableRequest
  const res = await reportApi.listHistoricalTimetable(code, cls)
  if (!alive || code !== currentSemesterCode.value || cls !== selectedClass.value || request !== timetableRequest) return
  if (!res || res.code !== 0) {
    throw new Error(res?.message || '历史课表加载失败')
  }
  historicalEntries.value = res.data || []
}

function exportPdf() {
  try { printTimetable(`${semester.value} ${selectedClass.value}课表`) }
  catch (error) { ElMessage.error(error instanceof Error ? error.message : '课表打印失败') }
}

async function reloadBySemester(semesterCode: string) {
  currentSemesterCode.value = semesterCode || ''
  selectedClass.value = ''
  historicalEntries.value = []
  savedRules.value = undefined

  try {
    if (semesters.selected?.hasSavedSchedule) {
      const response = await scheduleApi.getScheduleBySemester(semesterCode)
      if (!alive || semesterCode !== currentSemesterCode.value) return
      if (response.code !== 0) throw new Error(response.message)
      savedRules.value = response.data?.rules
    }
    await loadHistoricalClasses()
    await loadHistoricalTimetable()
  } catch (error) {
    if (!alive || semesterCode !== currentSemesterCode.value) return
    historicalClassGroups.value = []
    historicalEntries.value = []
  }
}

function handleSemesterChange(event: Event) {
  const nextSemester = (event as CustomEvent<{ semester?: string }>).detail?.semester || semesters.selectedCode
  if (nextSemester === currentSemesterCode.value) return
  void reloadBySemester(nextSemester)
}

function triggerImportFilePicker() {
  if (importing.value) return
  fileInputRef.value?.click()
}

async function handleFileChange(event: Event) {
  const input = event.target
  if (!(input instanceof HTMLInputElement)) return
  const file = input?.files?.[0]
  if (!file) return

  const lowerName = file.name.toLowerCase()
  if (!lowerName.endsWith('.xls') && !lowerName.endsWith('.xlsx')) {
    ElMessage.error('只支持 .xls 或 .xlsx 文件')
    input.value = ''
    return
  }

  importing.value = true
  scheduleStore.semesterBusy = true
  try {
    const semesterCode = currentSemesterCode.value.trim()
    if (!semesterCode) {
      throw new Error('请先在右上角选择学期后再导入')
    }

    const res = await reportApi.importHistoricalTimetable(file, semesterCode)
    if (!res || res.code !== 0) {
      throw new Error(res?.message || '导入失败')
    }
    const data = res?.data
    if (data?.semesterCode) {
      currentSemesterCode.value = data.semesterCode
      localStorage.setItem('schedule-semester-selection', data.semesterCode)
    }
    await loadHistoricalClasses()
    await loadHistoricalTimetable()
    ElMessage.success(
      `导入成功：${data?.semesterCode || '-'}，共 ${data?.successRows || 0} 条（${data?.sheetCount || 0} 个工作表）`,
    )
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '导入失败，请检查课表格式后重试')
  } finally {
    importing.value = false
    if (alive) scheduleStore.semesterBusy = false
    input.value = ''
  }
}

watch(selectedClass, async () => {
  try {
    await loadHistoricalTimetable()
  } catch (error) {
    historicalEntries.value = []
  }
})

onMounted(async () => {
  window.addEventListener('schedule-semester-change', handleSemesterChange)
  await reloadBySemester(semesters.selectedCode)
})

onBeforeRouteLeave(() => { if (importing.value) { ElMessage.warning('请等待历史课表导入完成后再离开'); return false } return true })
onBeforeUnmount(() => {
  alive = false; scheduleStore.semesterBusy = false
  window.removeEventListener('schedule-semester-change', handleSemesterChange)
})
</script>

<template>
  <section class="page-section export-page">
    <el-card class="workspace-shell" shadow="never">
      <div class="toolbar page-toolbar">
        <div class="left-tools">
          <el-select v-model="selectedClass" placeholder="请选择班级" style="width: 220px">
            <el-option v-for="item in classOptions" :key="item" :label="item" :value="item" />
          </el-select>
        </div>
        <div class="right-tools">
          <input
            ref="fileInputRef"
            type="file"
            accept=".xls,.xlsx"
            style="display: none"
            @change="handleFileChange"
          />
          <el-button v-if="!semesters.selected?.hasSavedSchedule" :loading="importing" @click="triggerImportFilePicker">导入课表</el-button>
          <el-button type="primary" @click="exportPdf">生成标准格式 PDF</el-button>
        </div>
      </div>
    </el-card>

    <div class="scroll-container workspace-shell">
      <el-empty v-if="!hasHistoricalData" class="history-empty" :description="emptyText" />
      <TimetablePaper
        v-else
        :class-name="selectedClass"
        :major="major"
        :semester="semester"
        :term-start="termStart"
        :term-end="termEnd"
        :print-time="printTime"
        :get-cell="getCell"
        :rules="savedRules"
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

.scroll-container {
  width: 100%;
  max-height: calc(100vh - 210px);
  overflow-y: auto;
  padding: 10px;
}

.history-empty {
  min-height: 360px;
  background: #fff;
}

</style>
