<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { Course } from '@/types/domain'
import { courseClasses } from '@/utils/coursePlacements'

const props = defineProps<{
  modelValue: boolean
  courses: Course[]
  semesterCode: string
  semesterName?: string
  canAsk?: boolean
  canDelete?: boolean
  busy?: boolean
  canChangeLock?: boolean
}>()
const emit = defineEmits<{ 'update:modelValue': [value: boolean]; delete: [ids: number[]]; ask: [course: Course]; lock: [course: Course] }>()
const selectedIds = ref<number[]>([])
const deletionIds = computed(() => props.courses.length === 1 ? props.courses.map(c => c.id) : selectedIds.value)
watch(() => [props.modelValue, props.courses.map(c => c.id).join(',')], () => { selectedIds.value = [] })

function text(value: string | number | null | undefined) {
  return value == null || (typeof value === 'string' && !value.trim()) ? '—' : String(value)
}

function fields(course: Course) {
  const semesterCode = course.semesterCode || props.semesterCode
  const semesterName = course.semesterName || (semesterCode === props.semesterCode ? props.semesterName : undefined)
  return [
    ['课程名称', text(course.name)],
    ['课程代码', text(course.courseCode)],
    ['教学班', text(course.teachingClass)],
    ['教学班组成', text(courseClasses(course).join('；'))],
    ['教师姓名', text(course.teacher)],
    ['学期名称', text(semesterName)],
    ['学期代码', text(semesterCode)],
    ['总学时', course.duration == null ? '—' : `${course.duration} 学时`],
    ['上课周次', text(course.weeks)],
    ['单次节数', course.lessonCount == null ? '—' : `${course.lessonCount} 节`],
    ['校区', text(course.campus)],
    ['课程类型', course.experimental == null ? '—' : course.experimental ? '实验/实践课' : '理论课'],
    ...(course.taskScheduled ? [['来源上课时间', text(course.taskTimeText)]] : []),
    ...(course.importedCourse || course.publicCourse ? [
      ['导入来源', course.taskScheduled ? '任务表 · 已排安排' : '公共课表导入 · 公共课'],
      ['位置状态', course.importPositionLocked === false ? '已解锁' : '已锁定'],
    ] : []),
  ]
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="教学任务详情" width="720px" append-to-body align-center
    class="course-task-detail-dialog" modal-class="course-task-detail-overlay" destroy-on-close
    :close-on-click-modal="!busy" :close-on-press-escape="!busy" :show-close="!busy"
    @update:model-value="emit('update:modelValue', $event)">
    <p v-if="canDelete && courses.length > 1" class="delete-selection-hint">此卡片包含多个教学任务，请勾选要删除的任务。</p>
    <section v-for="course in courses" :key="course.id" class="course-task-section"
      :aria-label="courses.length > 1 ? (course.experimental ? '实验/实践教学任务' : '理论教学任务') : '课程教学任务'">
      <h3 v-if="courses.length > 1" class="course-task-heading">{{ course.experimental ? '实验/实践教学任务' : '理论教学任务' }}</h3>
      <el-checkbox v-if="canDelete && courses.length > 1" :model-value="selectedIds.includes(course.id)" :disabled="busy"
        :aria-label="`删除${course.experimental ? '实验/实践' : '理论'}教学任务`"
        @change="(checked: boolean | string | number) => { selectedIds = checked ? [...selectedIds, course.id] : selectedIds.filter(id => id !== course.id) }">删除此教学任务</el-checkbox>
      <table class="course-task-fields" :aria-label="`${course.name}教学任务信息`">
        <tbody>
          <tr v-for="[label, value] in fields(course)" :key="label">
            <th scope="row">{{ label }}</th>
            <td>{{ value }}</td>
          </tr>
        </tbody>
      </table>
    </section>
    <template #footer>
      <div class="course-task-footer">
        <div v-if="canAsk" class="course-task-assistant-actions">
          <el-button v-for="course in courses" :key="course.id" type="primary" :disabled="busy"
            @click="emit('ask', course)">{{ courses.length > 1 ? (course.experimental ? '问助手（实验/实践课）' : '问助手（理论课）') : '问助手' }}</el-button>
        </div>
        <div class="course-task-footer-actions">
          <el-button v-for="course in canChangeLock ? courses.filter(c => c.importedCourse || c.publicCourse) : []"
            :key="course.id" :disabled="busy" @click="emit('lock', course)">
            {{ course.importPositionLocked === false ? '锁定位置' : '解锁位置' }}
          </el-button>
          <el-button v-if="canDelete" type="danger" plain :loading="busy" :disabled="!deletionIds.length || busy"
            @click="emit('delete', deletionIds)">删除课程</el-button>
          <el-button :disabled="busy" @click="emit('update:modelValue', false)">关闭</el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
:global(.course-task-detail-dialog) {
  display: flex;
  flex-direction: column;
  max-width: calc(100vw - 32px);
  max-height: calc(100dvh - 32px);
}

:global(.course-task-detail-dialog .el-dialog__header),
:global(.course-task-detail-dialog .el-dialog__footer) {
  flex-shrink: 0;
}

:global(.course-task-detail-dialog .el-dialog__body) {
  min-height: 0;
  overflow-y: auto;
  overscroll-behavior: contain;
}

:global(.app-main:has(.course-task-detail-host[data-open='true'])) {
  overflow: hidden;
}

.course-task-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
}

.course-task-assistant-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.course-task-assistant-actions .el-button {
  margin-left: 0;
}

.course-task-footer-actions {
  display: flex;
  margin-left: auto;
}

.course-task-section + .course-task-section {
  margin-top: 24px;
}

.delete-selection-hint { margin: 0 0 16px; color: var(--app-text-secondary); }

.course-task-heading {
  margin: 0 0 12px;
  color: var(--app-text-main);
  font-size: 15px;
  font-weight: 600;
}

.course-task-fields {
  width: 100%;
  table-layout: fixed;
  border-collapse: collapse;
  color: var(--app-text-regular);
  font-size: 14px;
  line-height: 1.65;
  user-select: text;
}

.course-task-fields th,
.course-task-fields td {
  padding: 10px 14px;
  border: 1px solid var(--app-border);
  text-align: left;
  vertical-align: top;
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.course-task-fields th {
  width: 138px;
  background: var(--app-bg-start);
  color: var(--app-text-secondary);
  font-weight: 500;
}
</style>
