<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { DAYS } from '@/constants/schedule'
import { useWorkbenchAssistant } from '@/composables/assistantFocus'
import type { Course } from '@/types/domain'
import type { ScheduleRules } from '@/types/systemSettings'
import type { SaveSchedulePayload, ScheduleDraft, ScheduleDraftDetail, ScheduleTaskResult } from '@/api/services/schedule.service'
import ScheduleDraftDialog from '@/components/ScheduleDraftDialog.vue'
import { confirmParticipationRestore } from '@/utils/confirmParticipationRestore'
import { FIX_IMPORTED_POSITION, PRESERVE_IMPORTED_POSITION, priorityConstraints, type SchedulePriority } from '@/utils/schedulePriority'
import CourseCreateDialog from '@/components/CourseCreateDialog.vue'
import TeacherPreferenceDialog from '@/components/TeacherPreferenceDialog.vue'
import ScheduleRequirementsDialog from '@/components/ScheduleRequirementsDialog.vue'
import { optimizationWorkbenchKey } from '@/api/services/optimization.service'
import { setImportedCourseLock } from '@/api/services/publicCourse.service'
import { getRequirementsReport } from '@/api/services/requirements.service'
import type { PreparePayload, RequirementPreparation, RequirementReport } from '@/api/services/requirements.service'
import CourseTaskDetailDialog from '@/components/CourseTaskDetailDialog.vue'
import type { CourseDeletePreview } from '@/api/services/course.service'
import { Plus, Search, Setting } from '@element-plus/icons-vue'
import { useSemesterStore } from '@/stores/semesters'
import { useAuthStore } from '@/stores/auth'
import { isLegalStart, totalPeriods } from '@/utils/scheduleRules'
import { completeCoursePlacements, courseClasses, disjointPublicWeeks } from '@/utils/coursePlacements'
import { assertExclusionScope } from '@/utils/exclusionScope'
import { getCourseWeekInfo } from '@/utils/courseWeeks'
import { bindingCourseIds, bindingDrop, bindingFor, isBindingLegalStart, validateBindingPlacements } from '@/utils/theoryLabPlacements'
import { sortClassGroups } from '@/utils/classGroupOrder'
import type { TheoryLabBinding, TheoryLabBindingSettings, ScheduleExclusionSettings } from '@/api/services/schedule.service'
import { useScheduleStore } from '@/stores/scheduleStore'
import { courseApi, scheduleApi } from '@/api'

const router = useRouter()
const store = useScheduleStore()
const optimizationConfirming = ref(false)
function onOptimizationApplying(event: Event) { optimizationConfirming.value = (event as CustomEvent<boolean>).detail === true }
const semesters = useSemesterStore()
const auth = useAuthStore()
const workbenchCourses = computed(() => store.courses.map(course => store.workbenchParticipationIds.includes(course.id)
  ? { ...course, weeklyScheduled: true } : course))
const pendingParticipationCount = computed(() => store.courses.filter(course => course.weeklyScheduled === false
  && store.workbenchParticipationIds.includes(course.id)).length)
let workbenchActive = true
const workbenchSemester = semesters.selectedCode
const draftsAvailable = computed(() => semesters.records.find(s => s.code === workbenchSemester)?.needsSchedule === true)
const savingSchedule = ref(false)
const draftDialogVisible = ref(false)
const courseCreateVisible = ref(false)
const courseTaskDetailVisible = ref(false)
const courseTaskDetailIds = ref<number[]>([])
const courseDeletionBusy = ref(false)
const courseLockBusy = ref(false)
const importedCourseChanges = ref<NonNullable<ScheduleTaskResult['importedCourseChanges']>>([])
const importedChangesVisible = ref(false)
const courseDeletePreview = ref<CourseDeletePreview | null>(null)
const courseDeleteCancel = ref<{ $el: HTMLButtonElement } | null>(null)
const courseTaskDetailCourses = computed(() => courseTaskDetailIds.value
  .map(id => store.courses.find(course => course.id === id))
  .filter((course): course is Course => !!course))
const poolKeyword = ref('')
const draftMode = ref<'save' | 'apply'>('apply')
const draftApplying = ref(false)
const draftPayload = computed<SaveSchedulePayload>(() => ({
  semester: currentSemester(), placements: placementList.value,
  sourceTaskId: store.workbenchSourceTaskId || undefined, rulesVersion: store.workbenchRules?.version,
  sourceDraftSlot: store.appliedDraft?.slot, sourceDraftVersion: store.appliedDraft?.version,
  sourceDraftId: store.appliedDraft?.id,
  participatingCourseIds: store.workbenchParticipationIds.length ? [...store.workbenchParticipationIds] : undefined,
}))

const LESSON_UNITS = computed(() => Array.from({ length: store.workbenchRules ? totalPeriods(store.workbenchRules) : 0 }, (_, index) => index + 1))

type Placement = {
  id: number
  courseId: number
  className: string
  day: string
  startUnit: number
  span: number
  roomName?: string
}

type WorkbenchSnapshot = {
  placements: Placement[]
  lockedCourseIds: number[]
  rules: ScheduleRules | null
  sourceTaskId: string
  participationIds: number[]
  draftBindings: TheoryLabBindingSettings | null
  appliedDraft: { id?: number; slot: number; version: number; name: string } | null
}

const classOptions = computed(() => sortClassGroups(store.classGroups))
const selectedClass = ref('')
const assistant = useWorkbenchAssistant()
const detailPosition = ref<Placement>()
watch(selectedClass, className => {
  if (assistant) assistant.focus.value = className ? { semester: workbenchSemester, className } : undefined
}, { immediate: true })

function askAboutCourse(course: Course) {
  const position = detailPosition.value
  courseTaskDetailVisible.value = false
  assistant?.ask({ semester: workbenchSemester, className: selectedClass.value, courseId: course.id,
    courseName: course.name, kind: course.experimental == null ? undefined : course.experimental ? '实验/实践' : '理论',
    ...(position && { day: position.day, startUnit: position.startUnit, span: position.span }) })
}

const placementList = ref<Placement[]>(JSON.parse(JSON.stringify(store.workbenchPlacements || [])))
const conflictLogs = ref<string[]>([])
const draggingCourseId = ref<number | null>(null)
const draggingPlacementId = ref<number | null>(null)
const hoverCell = ref<{ day: string; lessonUnit: number } | null>(null)
const dragPreviewStyle = ref<{ top: string; left: string; width: string; height: string } | null>(null)
const poolListRef = ref<HTMLDivElement | null>(null)
const dragPointerPosition = { x: 0, y: 0 }
let dragScrollFrame = 0
let dragScrollPage: HTMLElement | null = null
let lastDragTarget: { cell: HTMLTableCellElement; day: string; lessonUnit: number } | null = null
const nextPlacementId = ref(1)
const lockedCourseIds = ref<number[]>([])
// 锁定功能暂停，下一版重做后启用
const lockFeatureEnabled = false
const preparingSchedule = ref(false)
const requirementsDialogVisible = ref(false)
const requirementsPayload = ref<PreparePayload | null>(null)
const requirementsResume = ref(false)
const requirementsStorageKey = computed(() => `schedule-requirements:${auth.username}:${workbenchSemester}`)
const requirementsReportKey = computed(() => `${requirementsStorageKey.value}:report`)
const requirementsReportTaskId = ref('')
const requirementsReport = ref<RequirementReport | null>(null)
const requirementsReportLoading = ref(false)
const requirementsReportError = ref('')
const requirementsResultSignature = ref('')
const requirementsLocallyChanged = computed(() => !!requirementsResultSignature.value
  && requirementsResultSignature.value !== placementSignature())
let requirementsReportSequence = 0

function placementSignature() {
  return JSON.stringify({ placements: placementList.value.map(p => [p.courseId, p.className, p.day, p.startUnit, p.span].join('|')).sort(),
    rules: store.workbenchRules, sourceTaskId: store.workbenchSourceTaskId, draft: store.appliedDraft,
    participation: [...store.workbenchParticipationIds].sort((a, b) => a - b), draftBindings: store.workbenchDraftBindings })
}

function rememberRequirementsReport(taskId: string) {
  requirementsReportTaskId.value = taskId
  requirementsResultSignature.value = taskId ? placementSignature() : ''
  if (taskId) sessionStorage.setItem(requirementsReportKey.value, JSON.stringify({ taskId, signature: requirementsResultSignature.value }))
  else sessionStorage.removeItem(requirementsReportKey.value)
}

function restoreRequirementsReport() {
  const raw = sessionStorage.getItem(requirementsReportKey.value)
  if (!raw) return
  try {
    // Older pages stored just the task ID.
    if (/^\d+$/.test(raw)) { requirementsReportTaskId.value = raw; return }
    const saved: unknown = JSON.parse(raw)
    if (saved && typeof saved === 'object' && 'taskId' in saved && typeof saved.taskId === 'string') {
      requirementsReportTaskId.value = saved.taskId
      requirementsResultSignature.value = 'signature' in saved && typeof saved.signature === 'string' ? saved.signature : ''
    }
  } catch { sessionStorage.removeItem(requirementsReportKey.value) }
}
watch(requirementsDialogVisible, open => { preparingSchedule.value = open })

const workbenchLoading = ref(true)
const courseLoadError = ref('')
const undoStack = ref<WorkbenchSnapshot[]>([])
const redoStack = ref<WorkbenchSnapshot[]>([])
const scheduleTableRef = ref<HTMLTableElement | null>(null)
const workbenchCardHeight = ref(620)

const preferenceDialogVisible = ref(false)
watch(preferenceDialogVisible, (open, previous) => {
  if (!open && previous) void loadRequirementsReport()
})
const scheduleSettingsDialogVisible = ref(false)
const bindingSettings = ref<TheoryLabBindingSettings>({ courses: [], version: '' })
const workbenchBindings = computed(() => store.workbenchDraftBindings || bindingSettings.value)
const bindingDialogVisible = ref(false)
const bindingLoading = ref(false)
const bindingSaving = ref(false)
const bindingError = ref('')
const bindingDraft = ref<number[]>([])
const bindingCourseDraft = ref<TheoryLabBinding[]>([])
const bindingOptionVisible = ref(false)
const editingBinding = ref<TheoryLabBinding | null>(null)
const editingTheoryUnits = ref(1)
const editingDifferentDay = ref(false)
let bindingLoadSequence = 0
const canEditBindings = computed(() => auth.roles.includes('ADMIN') && !schedulingState.value.active && !preparingSchedule.value)
watch(bindingDialogVisible, visible => {
  if (!visible) { bindingLoadSequence++; bindingLoading.value = false; bindingOptionVisible.value = false }
})
const exclusionDialogVisible = ref(false)
const exclusionLoading = ref(false)
const exclusionSaving = ref(false)
const exclusionError = ref('')
const exclusionSettings = ref<ScheduleExclusionSettings>({ courses: [], version: '' })
const exclusionDraft = ref<number[]>([])
let exclusionLoadSequence = 0
watch(exclusionDialogVisible, visible => {
  if (!visible) { exclusionLoadSequence++; exclusionLoading.value = false }
})
const excludedCourseCount = computed(() => workbenchCourses.value.filter(course => course.weeklyScheduled === false).length)
const canEditExclusions = computed(() => auth.roles.includes('ADMIN'))
const exclusionTransferData = computed(() => exclusionSettings.value.courses.map(course => {
  const classLabel = [...new Set([course.teachingClass, course.classGroup].filter(Boolean))].join(' · ') || '未提供班级'
  return {
    key: course.courseId,
    label: `${course.courseCode || '未提供代码'} · ${course.courseName} · ${classLabel} · ${course.teacher || '未提供教师'}${course.automatic ? '（系统自动排除）' : ''}`,
    searchText: normalizeExclusionSearch([course.courseCode, course.courseName, course.teachingClass, course.classGroup, course.teacher].join('\0')),
    disabled: course.automatic || !!getCourseById(course.courseId)?.publicCourse || !canEditExclusions.value,
  }
}))

function normalizeExclusionSearch(value: string) {
  return value.normalize('NFKC').replace(/\s+/gu, '').toLowerCase()
}

function filterExclusionCourse(query: string, option: Record<string, unknown>) {
  return typeof option.searchText === 'string' && option.searchText.includes(normalizeExclusionSearch(query))
}

async function openExclusionDialog() {
  const sequence = ++exclusionLoadSequence
  const isCurrent = () => sequence === exclusionLoadSequence && exclusionDialogVisible.value
    && workbenchActive && store.semesterCode === workbenchSemester
  exclusionDialogVisible.value = true
  exclusionLoading.value = true
  exclusionError.value = ''
  exclusionSettings.value = { courses: [], version: '' }
  exclusionDraft.value = []
  try {
    const res = await scheduleApi.getScheduleExclusions(currentSemester())
    if (!isCurrent()) return
    if (res.code !== 0 || !Array.isArray(res.data?.courses) || !res.data.version) throw new Error(res.message || '排除课程加载失败')
    assertExclusionScope(store.courses, res.data)
    exclusionSettings.value = { ...res.data, courses: res.data.courses.map(course => store.workbenchParticipationIds.includes(course.courseId)
      ? { ...course, excluded: false } : course) }
    exclusionDraft.value = exclusionSettings.value.courses.filter(course => course.excluded).map(course => course.courseId)
  } catch (error) {
    if (!isCurrent()) return
    exclusionError.value = error instanceof Error ? error.message : '排除课程加载失败'
  } finally { if (isCurrent()) exclusionLoading.value = false }
}

async function saveExclusions() {
  if (!canEditExclusions.value || exclusionSaving.value || exclusionLoading.value || exclusionError.value) return
  if (store.appliedDraft) { ElMessage.warning('当前应用的方案尚未保存，请先保存修改，再设置排除课程'); return }
  exclusionSaving.value = true
  try {
    const automaticIds = new Set(exclusionSettings.value.courses.filter(course => course.automatic).map(course => course.courseId))
    const res = await scheduleApi.updateScheduleExclusions(currentSemester(),
      exclusionDraft.value.filter(id => !automaticIds.has(id)), exclusionSettings.value.version)
    if (res.code !== 0 || !Array.isArray(res.data?.courses) || !res.data.version) throw new Error(res.message || '排除课程保存失败')
    exclusionSettings.value = res.data
    const scope = new Map(res.data.courses.map(course => [course.courseId, !course.excluded]))
    store.setCourses(store.courses.map(course => ({ ...course, weeklyScheduled: scope.get(course.id) ?? course.weeklyScheduled })))
    store.savedPlacements = store.savedPlacements.filter(item => scope.get(item.courseId) !== false)
    store.setScheduleDone(store.savedPlacements.length > 0)
    setPlacementList(placementList.value)
    syncDirtyPlacement()
    undoStack.value = []
    redoStack.value = []
    exclusionDialogVisible.value = false
    ElMessage.success('排除课程已保存')
    await loadBindings().catch(() => ElMessage.error('排除设置已保存，理论实验绑定刷新失败，请重新加载'))
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '排除课程保存失败')
  } finally { exclusionSaving.value = false }
}
const boundCourseCount = computed(() => workbenchBindings.value.courses.filter(pair => pair.bound).length)
const bindingTransferData = computed(() => bindingCourseDraft.value.filter(pair => !pair.automatic).map(pair => ({
  key: pair.theoryCourseId,
  label: `${pair.courseName} · ${pair.teachingClass} · ${pair.teacher} · ${pair.classGroup} · 理论 ${pair.theoryUnits} 节＋实验 ${pair.labUnits} 节（共 ${pair.totalUnits} 节）${pair.forcedSeparate ? ' · 超过最大时段，须分开' : ''}${bindingDraft.value.includes(pair.theoryCourseId) && pair.differentDay ? ' · 不排在同天' : ''}`,
})))
function onBindingTransfer(value: number[], direction: string, moved: number[]) {
  if (direction !== 'left') return
  const blocked = bindingCourseDraft.value.filter(pair => pair.forcedSeparate && moved.includes(pair.theoryCourseId))
  if (!blocked.length) return
  bindingDraft.value = [...new Set([...value, ...blocked.map(pair => pair.theoryCourseId)])]
  ElMessage.error(`课程“${blocked.map(pair => pair.courseName).join('、')}”超过当前最大时段 ${bindingSettings.value.maxContinuousUnits} 节，无法移到默认连排`)
}
function openBindingOption(id: number) {
  const pair = bindingCourseDraft.value.find(item => item.theoryCourseId === id)
  if (!pair) return
  editingBinding.value = pair
  editingTheoryUnits.value = pair.theoryUnits
  editingDifferentDay.value = bindingDraft.value.includes(id) && !!pair.differentDay
  bindingOptionVisible.value = true
}
function applyBindingOption() {
  const pair = editingBinding.value
  if (!pair || !Number.isSafeInteger(editingTheoryUnits.value) || editingTheoryUnits.value < 1 || editingTheoryUnits.value >= pair.totalUnits) return
  pair.theoryUnits = editingTheoryUnits.value
  pair.labUnits = pair.totalUnits - pair.theoryUnits
  pair.differentDay = bindingDraft.value.includes(pair.theoryCourseId) && editingDifferentDay.value
  bindingOptionVisible.value = false
}

async function loadBindings() {
  const sequence = ++bindingLoadSequence
  const semester = currentSemester()
  bindingLoading.value = true
  bindingError.value = ''
  try {
    const res = await scheduleApi.getTheoryLabBindings(semester)
    if (sequence !== bindingLoadSequence || semester !== currentSemester()) return
    if (res.code !== 0 || !Array.isArray(res.data?.courses) || !res.data.version) throw new Error(res.message || '理论实验绑定加载失败')
    bindingSettings.value = res.data
  } catch (error) {
    if (sequence !== bindingLoadSequence) return
    bindingError.value = error instanceof Error ? error.message : '理论实验绑定加载失败'
    throw error
  } finally {
    if (sequence === bindingLoadSequence) bindingLoading.value = false
  }
}

async function openBindingDialog() {
  bindingDialogVisible.value = true
  try {
    await loadBindings()
    bindingCourseDraft.value = bindingSettings.value.courses.map(pair => ({ ...pair }))
    bindingDraft.value = bindingCourseDraft.value.filter(pair => !pair.automatic && !pair.bound).map(pair => pair.theoryCourseId)
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '理论实验绑定加载失败')
  }
}

async function saveBindings() {
  if (store.appliedDraft) { ElMessage.warning('当前应用的方案尚未保存，请先保存修改，再设置理论实验绑定'); return }
  if (!canEditBindings.value || bindingSaving.value || bindingLoading.value || bindingError.value || !store.workbenchRules) return
  bindingSaving.value = true
  try {
    const proposed = bindingCourseDraft.value.map(pair => ({ ...pair, bound: !bindingDraft.value.includes(pair.theoryCourseId),
      differentDay: bindingDraft.value.includes(pair.theoryCourseId) && !!pair.differentDay }))
    for (const pair of proposed) {
      const previous = bindingSettings.value.courses.find(item => item.theoryCourseId === pair.theoryCourseId)
      if (previous && (previous.theoryUnits !== pair.theoryUnits || previous.labUnits !== pair.labUnits || (!previous.differentDay && pair.differentDay))
        && placementList.value.some(p => p.courseId === pair.theoryCourseId || p.courseId === pair.labCourseId)) {
        throw new Error('请先将相关理论和实验课程移回待排池并保存，再调整节数或不排在同天')
      }
    }
    validateBindingPlacements(placementList.value, proposed, store.workbenchRules, false)
    const res = await scheduleApi.updateTheoryLabBindings(currentSemester(), proposed.filter(pair => !pair.automatic).map(pair => ({
      theoryCourseId: pair.theoryCourseId, theoryUnits: pair.theoryUnits, labUnits: pair.labUnits,
      separate: !pair.bound, differentDay: pair.differentDay,
    })), bindingSettings.value.version)
    if (res.code !== 0 || !Array.isArray(res.data?.courses) || !res.data.version) throw new Error(res.message || '理论实验绑定保存失败')
    bindingSettings.value = res.data
    const units = new Map(res.data.courses.flatMap(pair => [[pair.theoryCourseId, pair.theoryUnits], [pair.labCourseId, pair.labUnits]] as [number, number][]))
    store.setCourses(store.courses.map(course => ({ ...course, lessonCount: units.get(course.id) ?? course.lessonCount })))
    undoStack.value = []
    redoStack.value = []
    bindingDialogVisible.value = false
    ElMessage.success('理论实验绑定已保存')
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '理论实验绑定保存失败')
  } finally {
    bindingSaving.value = false
  }
}

const schedulingState = ref<{
  active: boolean
  status: string
  progress: number
  elapsed: number
  errorMessage?: string
  overlapUnits?: number
}>({
  active: false,
  status: '',
  progress: 0,
  elapsed: 0,
})

const statusTips = [
  '正在为每位教师匹配最优时间安排…',
  '正在检查教师与班级时间冲突…',
  '正在应用教师偏好设置…',
  '正在优化课表平衡性…',
  '正在搜索更好的课程安排…',
]
const currentTipIndex = ref(0)
let tipRotateTimer: ReturnType<typeof setInterval> | null = null
let pollTimer: ReturnType<typeof setInterval> | null = null
let completionTimer: ReturnType<typeof setTimeout> | null = null
let tableResizeObserver: ResizeObserver | null = null
let heightMeasureFrame: number | null = null

const SOLVER_TIMEOUT_SEC = 120
const solverTimeoutSec = ref(SOLVER_TIMEOUT_SEC)
const solverBudgetKnown = ref(false)
const solverBudgetLabel = computed(() => solverTimeoutSec.value % 60 === 0
  ? `${solverTimeoutSec.value / 60} 分钟` : `${solverTimeoutSec.value} 秒`)
const conflictCandidate = ref<{ taskId: string; result: ScheduleTaskResult; hasRequirements: boolean } | null>(null)
const AGENT_SCHEDULE_UPDATED_EVENT = 'agent-schedule-updated'

function updateWorkbenchCardHeight() {
  if (heightMeasureFrame !== null) {
    cancelAnimationFrame(heightMeasureFrame)
  }

  heightMeasureFrame = requestAnimationFrame(() => {
    const tableHeight = scheduleTableRef.value?.offsetHeight || 0
    workbenchCardHeight.value = Math.max(620, tableHeight + 20)
    heightMeasureFrame = null
  })
}

function cancelScheduling() {
  if (pollTimer) clearInterval(pollTimer)
  if (tipRotateTimer) clearInterval(tipRotateTimer)
  if (completionTimer) clearTimeout(completionTimer)
  schedulingState.value.active = false
  ElMessage.info('已取消排课')
}

const scheduleDateRange = ref<[Date, Date] | []>([])
const specialRequirements = ref('')
const selectedConstraints = ref<string[]>([])
const supportedConstraints = ref<string[]>([])
const schedulePriority = ref<SchedulePriority>('OVERLAP_FIRST')
const prioritySupported = computed(() => supportedConstraints.value.includes(PRESERVE_IMPORTED_POSITION))
const fixedPrioritySupported = computed(() => supportedConstraints.value.includes(FIX_IMPORTED_POSITION))
const effectiveSchedulePriority = computed({
  get: () => prioritySupported.value && (schedulePriority.value !== 'IMPORTED_POSITION_FIXED' || fixedPrioritySupported.value)
    ? schedulePriority.value : 'OVERLAP_FIRST',
  set: (value: SchedulePriority) => { schedulePriority.value = value },
})
function selectedSolveConstraints() {
  return priorityConstraints(selectedConstraints.value.filter(option => availableConstraintOptions.value.includes(option)),
    effectiveSchedulePriority.value, prioritySupported.value, fixedPrioritySupported.value)
}
const constraintOptions = [
  '同课程尽量同天',
  '连排课程优先',
  '同教师不同课程尽量相邻天',
  '尽量避免周五下午排课',
  '尽量和历史课表保持一致',
  '优先排课多的班级',
]
const availableConstraintOptions = computed(() => constraintOptions.filter(option =>
  option !== '同教师不同课程尽量相邻天' || supportedConstraints.value.includes(option)))
const scheduleSettingsStorageKey = computed(() => auth.username && workbenchSemester
  ? `schedule-settings:${auth.username}:${workbenchSemester}` : '')
let restoringScheduleSettings = false
let hasLocalRequirementsDraft = false

function readRememberedDateRange(value: unknown): [Date, Date] | [] {
  if (!Array.isArray(value) || value.length !== 2
    || typeof value[0] !== 'string' || typeof value[1] !== 'string') return []
  const start = new Date(value[0])
  const end = new Date(value[1])
  if (!Number.isFinite(start.getTime()) || !Number.isFinite(end.getTime())
    || start.toISOString() !== value[0] || end.toISOString() !== value[1] || start > end) return []
  return [start, end]
}

function scheduleDateRangePayload(): [string, string] | undefined {
  const range = scheduleDateRange.value
  if (!Array.isArray(range) || range.length !== 2) return undefined
  return [range[0].toISOString(), range[1].toISOString()]
}

function loadScheduleSettings(key: string) {
  let stored: { dateRange?: unknown; constraints?: unknown; specialRequirements?: unknown; priority?: unknown } | null = null
  try {
    const raw: unknown = key ? JSON.parse(localStorage.getItem(key) ?? 'null') : null
    if (raw && typeof raw === 'object' && !Array.isArray(raw)) stored = raw
  } catch {
    // The workbench can still use an in-memory draft.
  }
  const constraints = stored?.constraints
  const text = stored?.specialRequirements
  restoringScheduleSettings = true
  scheduleDateRange.value = readRememberedDateRange(stored?.dateRange)
  selectedConstraints.value = Array.isArray(constraints)
    ? [...new Set(constraints.filter((item): item is string => typeof item === 'string' && constraintOptions.includes(item)))]
    : []
  schedulePriority.value = stored?.priority === 'IMPORTED_POSITION_FIXED' ? 'IMPORTED_POSITION_FIXED'
    : stored?.priority === 'IMPORTED_POSITION_FIRST' ? 'IMPORTED_POSITION_FIRST' : 'OVERLAP_FIRST'
  hasLocalRequirementsDraft = typeof text === 'string'
  specialRequirements.value = typeof text === 'string' ? text : ''
  restoringScheduleSettings = false
}

function saveScheduleSettings() {
  const key = scheduleSettingsStorageKey.value
  if (!key) return
  try {
    localStorage.setItem(key, JSON.stringify({
      dateRange: scheduleDateRangePayload() ?? [],
      constraints: selectedConstraints.value,
      priority: schedulePriority.value,
      specialRequirements: specialRequirements.value,
    }))
  } catch {
    // The workbench can still use an in-memory draft.
  }
}

function restoreSpecialRequirements(text: string) {
  if (!requirementsResume.value || !hasLocalRequirementsDraft) specialRequirements.value = text
}

watch(scheduleSettingsStorageKey, loadScheduleSettings, { immediate: true, flush: 'sync' })
watch([scheduleDateRange, selectedConstraints, specialRequirements, schedulePriority], ([, , text], [, , previousText]) => {
  if (restoringScheduleSettings) return
  if (text !== previousText) hasLocalRequirementsDraft = true
  saveScheduleSettings()
}, { deep: true, flush: 'sync' })

const constraintDescriptions: Record<string, string> = {
  '同课程尽量同天': '相同课程在不同班级的安排尽量集中在同一天',
  '连排课程优先': '同一教师教授的相同课程，尽量安排在同一天的相邻节次',
  '同教师不同课程尽量相邻天': '同一教师教授不同课程时，尽量安排在同一天或相邻几天；间隔越远，优先程度越低。与同课程同天、连排等课程偏好同级权衡，教师偏好等更高优先级要求仍优先满足',
  '尽量避免周五下午排课': '在满足硬约束、减少重合、避免时段内空一节或从第二节开课、教师同日不跨校区（无校区信息时跳过）、未绑定理论与实验/实践尽量同段连续、其次同天、再理论在前、教师偏好、课程偏好及课量均衡后，尽量减少周五下午课节，最后减少晚课',
  '尽量和历史课表保持一致': '优先匹配历史课程和上课时间，无精确匹配时参考教师上课星期',
  '优先排课多的班级': '按班级每周总课节数，优先安排课量较大的班级',
}

const scheduleWeeks = computed(() => {
  if (!Array.isArray(scheduleDateRange.value) || scheduleDateRange.value.length !== 2) return 0
  const [start, end] = scheduleDateRange.value
  const diff = end.getTime() - start.getTime()
  if (diff < 0) return 0
  return Math.ceil((diff + 1) / (1000 * 60 * 60 * 24 * 7))
})
const canUndo = computed(() => undoStack.value.length > 0)
const diagnosisActive = ref<string[]>([])
const diagnosisExpanded = computed(() => diagnosisActive.value.includes('diagnosis'))
watch([diagnosisExpanded, requirementsReportTaskId], ([expanded, taskId]) => {
  requirementsReportSequence++
  requirementsReportLoading.value = false
  requirementsReportError.value = ''
  requirementsReport.value = null
  if (expanded && taskId) void loadRequirementsReport()
})

async function loadRequirementsReport() {
  const taskId = requirementsReportTaskId.value
  if (!diagnosisExpanded.value || !taskId || requirementsReportLoading.value) return
  const sequence = ++requirementsReportSequence
  const isCurrent = () => sequence === requirementsReportSequence && workbenchActive
    && diagnosisExpanded.value && requirementsReportTaskId.value === taskId && store.semesterCode === workbenchSemester
  requirementsReportLoading.value = true
  requirementsReportError.value = ''
  requirementsReport.value = null
  try {
    const response = await getRequirementsReport(taskId)
    if (!isCurrent()) return
    if (response.code !== 0 || !response.data || response.data.taskId !== taskId) {
      throw new Error(response.message || '要求满足报告读取失败，请重试')
    }
    requirementsReport.value = response.data
  } catch (error) {
    if (isCurrent()) requirementsReportError.value = error instanceof Error ? error.message : '要求满足报告读取失败，请重试'
  } finally {
    if (isCurrent()) requirementsReportLoading.value = false
  }
}

const courseById = computed(() => {
  const map = new Map<number, Course>()
  for (const course of workbenchCourses.value) {
    map.set(course.id, course)
  }
  return map
})

const courseWeeksById = computed(() => new Map(workbenchCourses.value.map(course => [course.id, getCourseWeekInfo(course.weeks)])))

function courseWeeks(courseId: number) {
  return courseWeeksById.value.get(courseId) ?? getCourseWeekInfo()
}

const placementByCover = computed(() => {
  const map = new Map<string, Placement[]>()
  for (const item of placementList.value) {
    for (let unit = item.startUnit; unit < item.startUnit + item.span; unit += 1) {
      const key = `${item.className}|${item.day}|${unit}`
      map.set(key, [...(map.get(key) || []), item])
    }
  }
  return map
})

const splitCellDays = computed(() => new Set(DAYS.filter(day =>
  LESSON_UNITS.value.some(unit => {
    const placements = placementByCover.value.get(`${selectedClass.value}|${day}|${unit}`) || []
    // Identical public slots in disjoint weeks can share one merged cell.
    return placements.some((left, index) => placements.slice(index + 1).some(right =>
      left.startUnit !== right.startUnit || left.span !== right.span
      || !disjointPublicWeeks(getCourseById(left.courseId), getCourseById(right.courseId))))
  }),
)))

function isOverlappingCell(className: string, day: string, unit: number) {
  const placements = placementByCover.value.get(`${className}|${day}|${unit}`) || []
  return placements.some((left, index) => placements.slice(index + 1).some(right =>
    !disjointPublicWeeks(getCourseById(left.courseId), getCourseById(right.courseId))))
}

function setPlacementList(placements: Placement[]) {
  try {
    placements = completeCoursePlacements(placements, workbenchCourses.value)
  } catch (error) {
    ElMessage.warning(error instanceof Error ? error.message : '合班课程安排不一致')
  }
  placements = placements.filter(item => courseById.value.get(item.courseId)?.weeklyScheduled !== false)
  const used = new Set<number>()
  let freshId = Math.max(0, ...placements.map(item => Number(item.id) || 0)) + 1
  placementList.value = placements.map(item => {
    const id = used.has(item.id) ? freshId++ : item.id
    used.add(id)
    return { ...item, id }
  })
  const maxId = placementList.value.reduce((max, item) => Math.max(max, Number(item.id) || 0), 0)
  nextPlacementId.value = Math.max(nextPlacementId.value, maxId + 1)
}

function currentSemester() {
  return workbenchSemester
}

function openDraftDialog(mode: 'save' | 'apply') {
  if (!draftsAvailable.value || savingSchedule.value || workbenchLoading.value || preparingSchedule.value || schedulingState.value.active) return
  if (mode === 'save' && (!store.workbenchRules || bindingLoading.value || bindingError.value)) {
    ElMessage.warning('请先加载课表规则与理论实验绑定设置'); return
  }
  draftMode.value = mode
  draftDialogVisible.value = true
}

async function onDraftSaved(draft: ScheduleDraft, restoredIds: number[] = []) {
  markParticipationSaved(restoredIds)
  if (store.appliedDraft && (store.appliedDraft.id != null ? store.appliedDraft.id === draft.id : store.appliedDraft.slot === draft.slot)) {
    store.appliedDraft.version = draft.version
    store.appliedDraft.name = draft.name || ''
  }
  if (restoredIds.length) await loadBindings().catch(() => ElMessage.warning('方案已保存，理论实验绑定刷新失败，请重新加载'))
}

function onDraftDeleted(previous: ScheduleDraft[], current: ScheduleDraft[]) {
  function remap(source: WorkbenchSnapshot['appliedDraft']) {
    if (!source) return null
    const before = previous.find(row => source.id != null ? row.id === source.id : row.slot === source.slot && row.version === source.version)
    const id = source.id ?? before?.id
    if (id == null) return source
    const after = current.find(row => row.id === id && row.version === source.version)
    return { ...source, id, slot: after?.slot ?? source.slot }
  }
  store.appliedDraft = remap(store.appliedDraft)
  for (const snapshot of [...undoStack.value, ...redoStack.value]) snapshot.appliedDraft = remap(snapshot.appliedDraft)
}

async function applyDraft(draft: ScheduleDraftDetail) {
  if (draftApplying.value || savingSchedule.value) return
  draftApplying.value = true
  try {
    if (store.workbenchDirty) {
      await ElMessageBox.confirm('应用方案将替换当前尚未保存的修改，是否继续？', '应用方案', {
        type: 'warning', confirmButtonText: '应用并替换', cancelButtonText: '取消',
      })
    }
    await loadBindings()
    const included = draft.participatingCourseIds || []
    const effective = store.courses.map(course => included.includes(course.id) ? { ...course, weeklyScheduled: true } : course)
    const placements = completeCoursePlacements(draft.placements, effective)
    validateBindingPlacements(placements, (draft.bindings || bindingSettings.value).courses, draft.rules, false)
    pushUndoSnapshot()
    store.workbenchParticipationIds = [...included]
    store.workbenchDraftBindings = draft.bindings ? JSON.parse(JSON.stringify(draft.bindings)) : null
    store.setWorkbenchRules(draft.rules, draft.sourceTaskId || '')
    store.appliedDraft = { id: draft.id ?? undefined, slot: draft.slot, version: draft.version, name: draft.name || '' }
    lockedCourseIds.value = []
    setPlacementList(placements)
    syncDirtyPlacement()
    draftDialogVisible.value = false
    ElMessage.success(`已应用「${draft.name}」，尚未保存，请点击“保存修改”`)
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(error instanceof Error ? error.message : '应用方案失败')
  } finally { draftApplying.value = false }
}

function applyRemotePlacements(placements: Placement[]) {
  store.setWorkbenchPlacements(JSON.parse(JSON.stringify(placements)))
  store.saveWorkbenchPlacements()
  setPlacementList(placements)
  syncDirtyPlacement()
}

async function refreshRemoteSchedule(showMessage = false) {
  workbenchLoading.value = true
  try {
    if (workbenchCourses.value.some(course => course.teachingClass)) await loadBindings()
    const res = await scheduleApi.getScheduleBySemester(currentSemester())
    if (!workbenchActive || store.semesterCode !== workbenchSemester) return
    if (res.code !== 0 || !res.data?.rules) throw new Error(res.message || '课表规则加载失败')
    supportedConstraints.value = res.data.supportedConstraints ?? []
    store.publicClassNames = res.data.publicClassNames ?? []
    const remotePlacements = res.data.placements
    store.setWorkbenchRules(res.data.rules, res.data.sourceTaskId || '')
    undoStack.value = []
    redoStack.value = []
    applyRemotePlacements(remotePlacements)
    if (showMessage) {
      ElMessage.success('课表已同步更新')
    }
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '课表与规则加载失败，请刷新重试')
  } finally {
    workbenchLoading.value = false
  }
}

function onAgentScheduleUpdated(event: Event) {
  const detail = (event as CustomEvent<{ semester?: string; optimization?: { preparationId: string; resultTaskId: string; inputFingerprint: string; submittedWorkbench: string } }>).detail
  if (detail?.semester && detail.semester !== currentSemester()) return
  if ((event as CustomEvent).detail?.taskId && store.workbenchDirty) {
    ElMessage.warning('远端课表已更新，当前未保存编辑已保留。请先核对再重新加载')
    return
  }
  if (detail?.optimization && store.workbenchDirty && detail.optimization.submittedWorkbench !== optimizationWorkbenchKey(draftPayload.value)) {
    ElMessage.warning('远端优化已提交；本页面有其他未保存修改，已保留。请查看执行回执并手动重新加载。')
    return
  }
  void refreshRemoteSchedule(true)
}

const placedClassesByCourseId = computed(() => {
  const map = new Map<number, Set<string>>()
  for (const item of placementList.value) {
    if (!map.has(item.courseId)) {
      map.set(item.courseId, new Set<string>())
    }
    map.get(item.courseId)!.add(item.className)
  }
  return map
})

function courseBelongsToClass(course: Course, className: string) {
  return courseClasses(course).includes(className)
}

const pendingBindings = computed(() => workbenchBindings.value.courses.filter(pair => pair.bound
  && !placementList.value.some(item => item.courseId === pair.theoryCourseId || item.courseId === pair.labCourseId)))

function poolHasPartialWeeks(courseId: number) {
  return bindingCourseIds(courseId, pendingBindings.value).some(id => courseWeeks(id).isPartial)
}

function poolWeekLabels(courseId: number) {
  const pair = bindingFor(courseId, pendingBindings.value)
  if (pair) {
    const theory = courseWeeks(pair.theoryCourseId).label
    const lab = courseWeeks(pair.labCourseId).label
    if (theory !== lab) return [`理论周次：${theory}`, `实验/实践周次：${lab}`]
  }
  return [`周次：${courseWeeks(courseId).label}`]
}

const coursePool = computed(() => {
  return workbenchCourses.value.filter(
    (course) =>
      course.weeklyScheduled !== false &&
      !pendingBindings.value.some(pair => pair.labCourseId === course.id) &&
      courseBelongsToClass(course, selectedClass.value) &&
      !placementList.value.some(
        (item) => item.courseId === course.id && item.className === selectedClass.value,
      ),
  )
})

const filteredCoursePool = computed(() => {
  const keyword = poolKeyword.value.trim().toLocaleLowerCase()
  if (!keyword) return coursePool.value
  return coursePool.value.filter(course => bindingCourseIds(course.id, pendingBindings.value).some(id => {
    const part = courseById.value.get(id)
    return part && [part.name, part.courseCode, part.teacher, part.teachingClass, ...courseClasses(part)]
      .some(value => value?.toLocaleLowerCase().includes(keyword))
  }))
})

watch(selectedClass, () => { poolKeyword.value = '' })

function onCourseCreated(course: Course) {
  store.setCourses([...store.courses.filter(item => item.id !== course.id), course])
  store.setImportDone(true)
  const classes = courseClasses(course)
  if (!classes.includes(selectedClass.value)) selectedClass.value = classes[0] || ''
  poolKeyword.value = ''
}

function getCourseById(courseId: number) {
  return courseById.value.get(courseId)
}

function openCourseTaskDetail(courseId: number, fromPool = false, position?: Placement) {
  detailPosition.value = position
  const ids = fromPool ? bindingCourseIds(courseId, pendingBindings.value) : [courseId]
  if (ids.some(id => !store.courses.some(course => course.id === id))) {
    ElMessage.warning('课程信息已变化，请重新加载课程')
    return
  }
  courseTaskDetailIds.value = ids
  courseTaskDetailVisible.value = true
}

async function previewCourseDeletion(ids: number[]) {
  if (courseDeletionBusy.value || savingSchedule.value || workbenchLoading.value || courseLoadError.value
    || preparingSchedule.value || schedulingState.value.active || bindingSaving.value || exclusionSaving.value) return
  courseDeletionBusy.value = true
  try {
    const res = await courseApi.previewCourseDeletion(workbenchSemester, ids)
    if (!workbenchActive || store.semesterCode !== workbenchSemester) return
    if (res.code !== 0 || !res.data?.version) throw new Error(res.message || '删除信息加载失败')
    courseDeletePreview.value = res.data
  } catch (error) {
    ElMessage.error(error instanceof Error ? error.message : '删除信息加载失败')
  } finally { courseDeletionBusy.value = false }
}

function removeDeletedCourses(ids: number[]) {
  const removed = new Set(ids)
  store.setCourses(store.courses.filter(c => !removed.has(c.id)))
  store.savedPlacements = store.savedPlacements.filter(p => !removed.has(p.courseId))
  store.scheduleGrid = store.scheduleGrid.filter(p => !removed.has(p.courseId))
  store.workbenchParticipationIds = store.workbenchParticipationIds.filter(id => !removed.has(id))
  store.appliedDraft = null
  store.workbenchDraftBindings = null
  store.savedSourceTaskId = ''
  store.workbenchSourceTaskId = ''
  placementList.value = placementList.value.filter(p => !removed.has(p.courseId))
  lockedCourseIds.value = lockedCourseIds.value.filter(id => !removed.has(id))
  for (const snapshot of [...undoStack.value, ...redoStack.value]) {
    snapshot.placements = snapshot.placements.filter(p => !removed.has(p.courseId))
    snapshot.lockedCourseIds = snapshot.lockedCourseIds.filter(id => !removed.has(id))
    snapshot.participationIds = snapshot.participationIds.filter(id => !removed.has(id))
    snapshot.sourceTaskId = ''
    snapshot.appliedDraft = null
    snapshot.draftBindings = null
  }
  bindingSettings.value = { courses: bindingSettings.value.courses.filter(pair =>
    !removed.has(pair.theoryCourseId) && !removed.has(pair.labCourseId)), version: '' }
  syncDirtyPlacement()
  store.setScheduleDone(!store.workbenchDirty && store.savedPlacements.length > 0)
  draggingCourseId.value = null
  draggingPlacementId.value = null
  hoverCell.value = null
}

async function confirmCourseDeletion() {
  const preview = courseDeletePreview.value
  if (!preview || courseDeletionBusy.value) return
  courseDeletionBusy.value = true
  let deleted = false
  try {
    const ids = preview.courses.map(c => c.id)
    const res = await courseApi.deleteCourses(workbenchSemester, ids, preview.version)
    if (res.code !== 0) throw new Error(res.message || '删除课程失败')
    deleted = true
    if (!workbenchActive || store.semesterCode !== workbenchSemester) return
    removeDeletedCourses(ids)
    courseTaskDetailVisible.value = false
    courseDeletePreview.value = null
    const records = await courseApi.getAllCourses(workbenchSemester)
    if (!workbenchActive || store.semesterCode !== workbenchSemester) return
    store.setCourses(records)
    await loadBindings()
    ElMessage.success('课程已删除，相关排课数据已同步清理')
  } catch (error) {
    const message = error instanceof Error ? error.message : '删除课程失败'
    if (deleted) {
      courseLoadError.value = `课程已删除，列表同步失败，请重新加载课程：${message}`
      ElMessage.warning(courseLoadError.value)
    } else {
      courseDeletePreview.value = null
      ElMessage.error(message)
    }
  } finally { courseDeletionBusy.value = false }
}

function cloneWorkbenchSnapshot(): WorkbenchSnapshot {
  return {
    placements: JSON.parse(JSON.stringify(placementList.value)),
    lockedCourseIds: [...lockedCourseIds.value],
    rules: store.workbenchRules ? JSON.parse(JSON.stringify(store.workbenchRules)) : null,
    participationIds: [...store.workbenchParticipationIds],
    draftBindings: store.workbenchDraftBindings ? JSON.parse(JSON.stringify(store.workbenchDraftBindings)) : null,
    sourceTaskId: store.workbenchSourceTaskId,
    appliedDraft: store.appliedDraft ? { ...store.appliedDraft } : null,
  }
}

function pushUndoSnapshot() {
  undoStack.value.push(cloneWorkbenchSnapshot())
  if (undoStack.value.length > 30) {
    undoStack.value.shift()
  }
  redoStack.value = []
}

function applySnapshot(snapshot: WorkbenchSnapshot) {
  store.workbenchParticipationIds = [...snapshot.participationIds]
  store.workbenchDraftBindings = snapshot.draftBindings ? JSON.parse(JSON.stringify(snapshot.draftBindings)) : null
  if (snapshot.rules) store.setWorkbenchRules(snapshot.rules, snapshot.sourceTaskId)
  store.appliedDraft = snapshot.appliedDraft ? { ...snapshot.appliedDraft } : null
  setPlacementList(snapshot.placements || [])
  lockedCourseIds.value = [...(snapshot.lockedCourseIds || [])]
  syncDirtyPlacement()
}

function isCourseLocked(courseId: number) {
  const course = getCourseById(courseId)
  if (course?.importedCourse || course?.publicCourse) return course.importPositionLocked !== false
  return bindingCourseIds(courseId, workbenchBindings.value.courses).some(id => lockedCourseIds.value.includes(id))
}

async function changeImportedCourseLock(course: Course) {
  if (courseLockBusy.value || savingSchedule.value || preparingSchedule.value || schedulingState.value.active || !auth.roles.includes('ADMIN')) return
  const locked = course.importPositionLocked !== false
  courseLockBusy.value = true
  try {
    if (locked) await ElMessageBox.confirm(course.publicCourse
      ? '解锁后可手动调整这门公共课；自动排课仍保持当前已保存位置，移回待排池后才重新安排。确定解锁？'
      : '解锁后可手动调整，并参与自动排课；系统会优先尽量保持原位。确定解锁？',
    '确认解锁', { type: 'warning', confirmButtonText: '确认解锁', cancelButtonText: '取消' })
    if (!workbenchActive) return
    if (store.workbenchDirty && !await savePlacements()) return
    const response = await setImportedCourseLock(currentSemester(), course.id, locked, !locked)
    if (response.code !== 0) throw new Error(response.message || '锁定状态更新失败')
    const position = placementList.value.find(item => item.courseId === course.id)
    store.setCourses(store.courses.map(item => item.id === course.id ? { ...item, importPositionLocked: !locked,
      publicDay: position ? DAYS.indexOf(position.day as typeof DAYS[number]) + 1 : undefined, publicStartUnit: position?.startUnit } : item))
    undoStack.value = []
    redoStack.value = []
    ElMessage.success(locked ? '已解锁位置' : '已锁定位置')
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') ElMessage.error(error instanceof Error ? error.message : '锁定状态更新失败')
  } finally { courseLockBusy.value = false }
}

function toggleCourseLock(courseId: number) {
  const course = getCourseById(courseId)
  if (course?.importedCourse || course?.publicCourse) { void changeImportedCourseLock(course); return }
  pushUndoSnapshot()
  if (isCourseLocked(courseId)) {
    lockedCourseIds.value = lockedCourseIds.value.filter(id => !bindingCourseIds(courseId, workbenchBindings.value.courses).includes(id))
    ElMessage.success('已解除课程锁定')
  } else {
    lockedCourseIds.value.push(...bindingCourseIds(courseId, workbenchBindings.value.courses))
    ElMessage.success('已锁定课程（拖拽将不改动）')
  }
  syncDirtyPlacement()
}

function undoChange() {
  if (courseDeletionBusy.value || savingSchedule.value || draftApplying.value || workbenchLoading.value || preparingSchedule.value || schedulingState.value.active) return
  const snapshot = undoStack.value.pop()
  if (!snapshot) {
    ElMessage.info('没有可撤销的操作')
    return
  }
  redoStack.value.push(cloneWorkbenchSnapshot())
  applySnapshot(snapshot)
  ElMessage.success('已撤销上一步操作')
}

function onGlobalKeydown(event: KeyboardEvent) {
  if (optimizationConfirming.value) return
  if (courseTaskDetailVisible.value) return
  const isUndo =
    (event.ctrlKey || event.metaKey) && event.key.toLowerCase() === 'z' && !event.shiftKey
  if (!isUndo) return

  const target = event.target as HTMLElement | null
  const tagName = target?.tagName?.toLowerCase() || ''
  const isInputLike = tagName === 'input' || tagName === 'textarea' || target?.isContentEditable
  if (isInputLike) return

  event.preventDefault()
  undoChange()
}

function getLessonSpan(course: Course | undefined): number {
  if (!course) return 2
  if (typeof course.lessonCount === 'number' && course.lessonCount >= 1) return course.lessonCount
  return course.duration >= 60 ? 3 : 2
}

function rangesOverlap(startA: number, spanA: number, startB: number, spanB: number) {
  const endA = startA + spanA - 1
  const endB = startB + spanB - 1
  return startA <= endB && startB <= endA
}

function syncDirtyPlacement() {
  store.setWorkbenchPlacements(JSON.parse(JSON.stringify(placementList.value)))
}

function addConflictLog(message: string) {
  conflictLogs.value.unshift(`[${new Date().toLocaleTimeString()}] ${message}`)
}

function getCellPlacements(className: string, day: string, lessonUnit: number) {
  const placements = placementByCover.value.get(`${className}|${day}|${lessonUnit}`) || []
  return splitCellDays.value.has(day) ? placements : placements.filter(item => item.startUnit === lessonUnit)
}

function shouldRenderCell(className: string, day: string, lessonUnit: number) {
  if (splitCellDays.value.has(day)) return true
  const placement = placementByCover.value.get(`${className}|${day}|${lessonUnit}`)?.[0]
  return !placement || placement.startUnit === lessonUnit
}

function getCellRowSpan(className: string, day: string, lessonUnit: number) {
  return splitCellDays.value.has(day) ? 1 : getCellPlacements(className, day, lessonUnit)[0]?.span || 1
}

function onDragStart(event: DragEvent, courseId: number, placement?: Placement) {
  if (courseDeletionBusy.value || savingSchedule.value || draftApplying.value || workbenchLoading.value || bindingLoading.value || bindingError.value || preparingSchedule.value || schedulingState.value.active) {
    event.preventDefault()
    return
  }
  if (isCourseLocked(courseId)) {
    event.preventDefault()
    ElMessage.warning('该课程已锁定，无法拖拽')
    return
  }
  draggingCourseId.value = courseId
  draggingPlacementId.value = placement?.id ?? null

  const payload = {
    courseId,
    placementId: placement?.id ?? null,
    fromClassName: placement?.className ?? null,
  }
  const payloadText = JSON.stringify(payload)
  if (event.dataTransfer) {
    event.dataTransfer.effectAllowed = 'move'
    event.dataTransfer.setData('payload', payloadText)
    event.dataTransfer.setData('text/plain', payloadText)
  }
  startDragAutoScroll(event)
}

function onDragEnd() {
  draggingCourseId.value = null
  draggingPlacementId.value = null
  hoverCell.value = null
  dragPreviewStyle.value = null
  stopDragAutoScroll()
}

function parsePayload(event: DragEvent) {
  const raw = event.dataTransfer?.getData('payload') || event.dataTransfer?.getData('text/plain')
  if (!raw) return null
  try {
    return JSON.parse(raw) as {
      courseId: number
      placementId: number | null
      fromClassName: string | null
    }
  } catch {
    return null
  }
}

function removePlacementById(placementId: number) {
  const target = placementList.value.find(item => item.id === placementId)
  if (!target) return
  if (isCourseLocked(target.courseId)) return
  pushUndoSnapshot()
  placementList.value = placementList.value.filter(item => !bindingCourseIds(target.courseId, workbenchBindings.value.courses).includes(item.courseId))
  syncDirtyPlacement()
}

function onDropToPool(event: DragEvent) {
  const payload = parsePayload(event)
  if (!payload) return

  if (payload.placementId) {
    const movingPlacement = placementList.value.find((item) => item.id === payload.placementId)
    if (movingPlacement && isCourseLocked(movingPlacement.courseId)) {
      ElMessage.warning('该课程已锁定，无法移出课表')
      return
    }
    removePlacementById(payload.placementId)
  }

  onDragEnd()
  ElMessage.success('已移回待排课程池')
}

function onDropToCell(event: DragEvent, className: string, day: string, lessonUnit: number) {
  if (courseDeletionBusy.value || savingSchedule.value || draftApplying.value || workbenchLoading.value || bindingLoading.value || bindingError.value || preparingSchedule.value || schedulingState.value.active) return
  const payload = parsePayload(event)
  if (!payload) return

  lessonUnit = dragTargetUnitAt(event.clientY, lessonUnit)
  onDragEnd()
  const courseId = Number(payload.courseId)
  const movingPlacement = payload.placementId
    ? placementList.value.find((item) => item.id === payload.placementId)
    : null

  const course = getCourseById(courseId)
  if (isCourseLocked(courseId)) {
    ElMessage.warning('该课程已锁定，无法调整')
    return
  }

  if (!course || !courseBelongsToClass(course, className)) {
    ElMessage.error('该课程不属于此班级')
    return
  }
  const proposed = bindingDrop(courseId, lessonUnit, movingPlacement?.span ?? getLessonSpan(course), movingPlacement ? [] : pendingBindings.value)
  const first = proposed[0]!
  const groupSpan = proposed.reduce((sum, item) => sum + item.span, 0)
  const affectedIds = proposed.map(item => item.courseId)
  const span = groupSpan
  const affectedClasses = courseClasses(course)
  if (!store.workbenchRules || !isLegalStart(store.workbenchRules, first.startUnit, span)
    || (proposed.length > 1 && !isBindingLegalStart(store.workbenchRules, first.startUnit, span))) {
    ElMessage.error('目标时段超出节次范围，或连课跨越了禁止跨越的时间段')
    return
  }

  const sameClassConflict = placementList.value.find((item) => {
    if (affectedIds.includes(item.courseId)) return false
    if (!affectedClasses.includes(item.className) || item.day !== day) return false
    if (store.workbenchRules?.allowCourseOverlap) return false
    return rangesOverlap(item.startUnit, item.span, first.startUnit, span)
  })

  if (sameClassConflict) {
    addConflictLog(`冲突：${sameClassConflict.className} 在 ${day} 第 ${lessonUnit} 节附近已有课程`)
    ElMessage.error(`${sameClassConflict.className} 班级时间冲突，无法放置`)
    return
  }

  const teacherConflict = placementList.value.find((item) => {
    if (affectedIds.includes(item.courseId)) return false
    if (item.day !== day) return false
    const currentTeacher = course?.teacher
    const placedTeacher = getCourseById(item.courseId)?.teacher
    if (!currentTeacher || !placedTeacher || currentTeacher !== placedTeacher) return false
    return rangesOverlap(item.startUnit, item.span, first.startUnit, span)
  })

  if (teacherConflict) {
    addConflictLog(`冲突：${course?.teacher || '该教师'} 在 ${day} 该时段已有课`)
    ElMessage.error('教师时间冲突，无法放置')
    return
  }

  pushUndoSnapshot()
  const previous = placementList.value.filter(item => affectedIds.includes(item.courseId))
  placementList.value = [
    ...placementList.value.filter(item => !affectedIds.includes(item.courseId)),
    ...proposed.flatMap(part => affectedClasses.map(name => ({
      ...previous.find(item => item.className === name && item.courseId === part.courseId),
      id: previous.find(item => item.className === name && item.courseId === part.courseId)?.id ?? nextPlacementId.value++,
      ...part, className: name, day,
    }))),
  ]

  syncDirtyPlacement()
}

function onDoubleClickPlacement(placementId: number) {
  const target = placementList.value.find((item) => item.id === placementId)
  if (target && isCourseLocked(target.courseId)) {
    ElMessage.warning('该课程已锁定，无法移出课表')
    return
  }
  removePlacementById(placementId)
  ElMessage.success('课程已返回待排池')
}

const DRAG_SCROLL_EDGE_PX = 56
const DRAG_SCROLL_MAX_STEP = 16

// 原生 HTML5 拖拽期间浏览器吞掉滚轮事件，只能靠边缘自动滚动让长列表可达。
function applyDragEdgeScroll(container: HTMLElement, x: number, y: number) {
  if (container.scrollHeight <= container.clientHeight) return false
  const rect = container.getBoundingClientRect()
  if (x < rect.left || x > rect.right) return false
  if (y < rect.top - DRAG_SCROLL_EDGE_PX || y > rect.bottom + DRAG_SCROLL_EDGE_PX) return false
  const topRatio = Math.min(1, Math.max(0, (rect.top + DRAG_SCROLL_EDGE_PX - y) / DRAG_SCROLL_EDGE_PX))
  const bottomRatio = Math.min(1, Math.max(0, (y - (rect.bottom - DRAG_SCROLL_EDGE_PX)) / DRAG_SCROLL_EDGE_PX))
  const step = (bottomRatio - topRatio) * DRAG_SCROLL_MAX_STEP
  if (!step) return false
  const before = container.scrollTop
  container.scrollTop = before + (step > 0 ? Math.max(1, Math.round(step)) : Math.min(-1, Math.round(step)))
  return container.scrollTop !== before
}

function dragScrollTick() {
  dragScrollFrame = 0
  if (draggingCourseId.value === null) return
  const { x, y } = dragPointerPosition
  let scrolled = false
  if (poolListRef.value && applyDragEdgeScroll(poolListRef.value, x, y)) scrolled = true
  if (!scrolled && dragScrollPage && applyDragEdgeScroll(dragScrollPage, x, y)) scrolled = true
  if (scrolled) refreshDragPreview()
  dragScrollFrame = requestAnimationFrame(dragScrollTick)
}

function trackDragPointer(event: DragEvent) {
  dragPointerPosition.x = event.clientX
  dragPointerPosition.y = event.clientY
}

function startDragAutoScroll(event: DragEvent) {
  stopDragAutoScroll()
  dragPointerPosition.x = event.clientX
  dragPointerPosition.y = event.clientY
  dragScrollPage = poolListRef.value?.closest<HTMLElement>('.app-main') ?? null
  window.addEventListener('dragover', trackDragPointer, true)
  window.addEventListener('drag', trackDragPointer, true)
  dragScrollFrame = requestAnimationFrame(dragScrollTick)
}

function stopDragAutoScroll() {
  window.removeEventListener('dragover', trackDragPointer, true)
  window.removeEventListener('drag', trackDragPointer, true)
  if (dragScrollFrame) cancelAnimationFrame(dragScrollFrame)
  dragScrollFrame = 0
  dragScrollPage = null
  lastDragTarget = null
}

// A rowspan cell still receives events over every covered period.
function dragTargetUnitAt(clientY: number, fallback: number) {
  const rows = Array.from(scheduleTableRef.value?.tBodies[0]?.rows ?? [])
  const index = rows.findIndex(row => {
    const bounds = row.getBoundingClientRect()
    return clientY >= bounds.top && clientY < bounds.bottom
  })
  return index < 0 ? fallback : index + 1
}

function refreshDragPreview() {
  const target = lastDragTarget
  const table = scheduleTableRef.value
  if (!target || !table || draggingCourseId.value === null) return
  hoverCell.value = { day: target.day, lessonUnit: dragTargetUnitAt(dragPointerPosition.y, target.lessonUnit) }
  dragPreviewStyle.value = null
  const range = previewRange.value
  const container = table.parentElement
  if (!range || !container) return
  const start = table.tBodies[0]?.rows[range.start - 1]?.getBoundingClientRect()
  const end = table.tBodies[0]?.rows[range.end - 1]?.getBoundingClientRect()
  if (!start || !end) return
  const column = target.cell.getBoundingClientRect()
  const bounds = container.getBoundingClientRect()
  dragPreviewStyle.value = {
    top: `${start.top - bounds.top - container.clientTop + container.scrollTop}px`,
    left: `${column.left - bounds.left - container.clientLeft + container.scrollLeft}px`,
    width: `${column.width}px`,
    height: `${end.bottom - start.top}px`,
  }
}

function onCellDragOver(event: DragEvent, day: string, lessonUnit: number) {
  if (draggingCourseId.value === null) return
  const cell = event.currentTarget
  lastDragTarget = cell instanceof HTMLTableCellElement ? { cell, day, lessonUnit } : null
  refreshDragPreview()
}

function onTableDragLeave(event: DragEvent) {
  if (event.relatedTarget instanceof Node && scheduleTableRef.value?.contains(event.relatedTarget)) return
  hoverCell.value = null
  dragPreviewStyle.value = null
  lastDragTarget = null
}

const previewRange = computed(() => {
  if (!hoverCell.value || !draggingCourseId.value) return null
  const course = getCourseById(draggingCourseId.value)
  const parts = bindingDrop(draggingCourseId.value, hoverCell.value.lessonUnit,
    placementList.value.find(item => item.id === draggingPlacementId.value)?.span ?? getLessonSpan(course),
    draggingPlacementId.value !== null ? [] : pendingBindings.value)
  const span = parts.reduce((sum, item) => sum + item.span, 0)
  const start = parts[0]!.startUnit
  const end = start + span - 1
  if (!store.workbenchRules || !isLegalStart(store.workbenchRules, start, span)) return null
  if (parts.length > 1 && !isBindingLegalStart(store.workbenchRules, start, span)) return null
  return { start, end }
})

function isPreviewCell(day: string, lessonUnit: number) {
  const range = previewRange.value
  if (!range || hoverCell.value?.day !== day) return false
  return lessonUnit <= range.end
    && lessonUnit + getCellRowSpan(selectedClass.value, day, lessonUnit) - 1 >= range.start
}

function getCoursePlacedClasses(courseId: number) {
  const set = placedClassesByCourseId.value.get(courseId)
  return set ? Array.from(set) : []
}

function isPlacedInOtherClasses(courseId: number) {
  const list = getCoursePlacedClasses(courseId)
  return list.length > 0 && list.some((name) => name !== selectedClass.value)
}

function placedClassText(courseId: number) {
  const list = getCoursePlacedClasses(courseId)
  if (list.length === 0) return '未排课'
  return `已排：${list.join('、')}`
}

function openPreferenceDialog() {
  preferenceDialogVisible.value = true
}

function openScheduleSettingsDialog() {
  scheduleSettingsDialogVisible.value = true
  void loadBindings().catch(error => ElMessage.error(error instanceof Error ? error.message : '理论实验绑定加载失败'))
}

async function launchSmartSchedule() {
  if (courseLoadError.value) { ElMessage.error('完整课程名单尚未加载，请先重新加载课程'); return }
  if (store.appliedDraft) { ElMessage.warning('当前应用的方案尚未保存，请先点击“保存修改”再启动排课'); return }
  if (bindingError.value || bindingLoading.value) { ElMessage.error('请先加载理论实验绑定设置'); return }
  if (courseDeletionBusy.value || savingSchedule.value || draftApplying.value || workbenchLoading.value || preparingSchedule.value || schedulingState.value.active) return
  if (specialRequirements.value.trim()) {
    try {
      requirementsPayload.value = requirementsInput()
      requirementsResume.value = false
      requirementsDialogVisible.value = true
      scheduleSettingsDialogVisible.value = false
    } catch (error) { ElMessage.error(error instanceof Error ? error.message : '特殊要求准备失败') }
    return
  }
  if (completionTimer) clearTimeout(completionTimer)
  rememberRequirementsReport('')
  preparingSchedule.value = true
  const semester = currentSemester()
  const dateRange = scheduleDateRangePayload()

  scheduleSettingsDialogVisible.value = false
  schedulingState.value = { active: true, status: 'pending', progress: 0, elapsed: 0 }
  currentTipIndex.value = 0

  try {
    if (!await savePlacements(false)) {
      schedulingState.value.active = false
      return
    }
    const placedIds = [...new Set(placementList.value.map(item => item.courseId))]
    const movableImported = effectiveSchedulePriority.value === 'IMPORTED_POSITION_FIXED' ? 0
      : placedIds.filter(id => getCourseById(id)?.taskScheduled && !isCourseLocked(id)).length
    const fixedCount = placedIds.length - movableImported
    if (placedIds.length > 0) ElMessage.info(`保留 ${fixedCount} 门已排课程的固定位置；${movableImported} 门已解锁任务表已排课参与排课并优先尽量保持原位`)
    const res = await scheduleApi.runSmartSchedule({
      semester,
      constraints: selectedSolveConstraints(),
      dateRange,
      specialRequirements: specialRequirements.value || undefined,
    })
    if (res.code !== 0) throw new Error(res.message || '排课任务启动失败')
    const taskId = res.data?.taskId
    if (!taskId) throw new Error('排课任务启动失败：未获取到任务ID')

    monitorScheduleTask(taskId)
  } catch (error) {
    schedulingState.value.active = false
    ElMessage.error(error instanceof Error ? error.message : '启动智能排课失败，请稍后重试')
  } finally {
    preparingSchedule.value = false
  }

  scheduleSettingsDialogVisible.value = false
}

function monitorScheduleTask(taskId: string, hasRequirements = false) {
  if (pollTimer) clearInterval(pollTimer)
  if (tipRotateTimer) clearInterval(tipRotateTimer)
  schedulingState.value = { active: true, status: 'pending', progress: 0, elapsed: 0 }
  conflictCandidate.value = null
  solverTimeoutSec.value = SOLVER_TIMEOUT_SEC
  solverBudgetKnown.value = false
    tipRotateTimer = setInterval(() => {
      currentTipIndex.value = (currentTipIndex.value + 1) % statusTips.length
    }, 8000)

    let elapsedOrigin = Date.now()
    const finalState = { progress: 0, elapsed: 0 }
    const updateProgress = () => {
      if (['completed', 'failed', 'needs_review'].includes(schedulingState.value.status)) return
      const elapsed = Math.floor((Date.now() - elapsedOrigin) / 1000)
      schedulingState.value.elapsed = elapsed
      schedulingState.value.progress = solverBudgetKnown.value
        ? Math.min(Math.round((elapsed / solverTimeoutSec.value) * 1000) / 10, 99) : 0
    }
    let polling = false
    const poll = async () => {
      if (polling) return
      polling = true
      try {
        const taskRes = await scheduleApi.getScheduleTaskResult(taskId)
        if (taskRes.code !== 0) throw new Error(taskRes.message || '排课任务查询失败')
        const result = taskRes.data
        if (!result) return
        if (result.status === 'completed' || result.status === 'needs_review') {
          importedCourseChanges.value = result.importedCourseChanges || []
          importedChangesVisible.value = importedCourseChanges.value.length > 0
        }
        if (typeof result.timeoutSeconds === 'number' && result.timeoutSeconds >= 1 && result.timeoutSeconds <= 600) {
          solverTimeoutSec.value = result.timeoutSeconds
        } else if (Number.isInteger(result.rules?.solveTimeLimitMinutes)
          && result.rules!.solveTimeLimitMinutes! >= 1 && result.rules!.solveTimeLimitMinutes! <= 10) {
          solverTimeoutSec.value = result.rules!.solveTimeLimitMinutes! * 60
        }
        solverBudgetKnown.value = true
        if (typeof result.elapsedSeconds === 'number' && Number.isFinite(result.elapsedSeconds) && result.elapsedSeconds >= 0) {
          // Preserve the fractional second between ticks instead of resetting the display clock on each reply.
          elapsedOrigin = Math.min(elapsedOrigin, Date.now() - result.elapsedSeconds * 1000)
        }

        schedulingState.value.status = result.status

        if (result.status === 'needs_review') {
          if (!result.rules || !Array.isArray(result.placements) || !result.overlapUnits) throw new Error('重合候选信息不完整，请刷新后重试')
          clearInterval(pollTimer!)
          if (tipRotateTimer) clearInterval(tipRotateTimer)
          schedulingState.value.elapsed = result.elapsedSeconds ?? schedulingState.value.elapsed
          schedulingState.value.progress = 100
          schedulingState.value.overlapUnits = result.overlapUnits
          conflictCandidate.value = { taskId, result, hasRequirements }
        } else if (result.status === 'completed') {
          clearInterval(pollTimer!)
          if (tipRotateTimer) clearInterval(tipRotateTimer)
          finalState.elapsed = result.elapsedSeconds ?? schedulingState.value.elapsed
          finalState.progress = 100
          schedulingState.value.elapsed = finalState.elapsed
          schedulingState.value.progress = 100
          schedulingState.value.status = 'completed'
          schedulingState.value.overlapUnits = result.overlapUnits || 0

          if (!result.rules) throw new Error('排课结果缺少规则快照')
          store.setWorkbenchRules(result.rules, taskId)
          undoStack.value = []
          redoStack.value = []
          if (Array.isArray(result.placements)) {
            setPlacementList(result.placements)
            syncDirtyPlacement()
            store.setScheduleDone(false)
          }
          if (localStorage.getItem(requirementsStorageKey.value)) {
            localStorage.removeItem(requirementsStorageKey.value)
          }
          if (hasRequirements) rememberRequirementsReport(taskId)
          if (!schedulingState.value.overlapUnits) completionTimer = setTimeout(() => {
              schedulingState.value.active = false
            }, 1800)
        } else if (result.status === 'failed') {
          clearInterval(pollTimer!)
          if (tipRotateTimer) clearInterval(tipRotateTimer)
          schedulingState.value.errorMessage = result.errorMessage || '未知错误'
          localStorage.removeItem(requirementsStorageKey.value)
        }

        if (!['completed', 'failed', 'needs_review'].includes(result.status)
          && schedulingState.value.elapsed > solverTimeoutSec.value + 60) {
          clearInterval(pollTimer!)
          if (tipRotateTimer) clearInterval(tipRotateTimer)
          schedulingState.value.status = 'failed'
          schedulingState.value.errorMessage = '排课超时，请稍后手动刷新查看结果'
        }
      } catch (error) {
        clearInterval(pollTimer!)
        if (tipRotateTimer) clearInterval(tipRotateTimer)
        schedulingState.value.status = 'failed'
        schedulingState.value.errorMessage = error instanceof Error ? error.message : '排课任务查询失败'
      } finally {
        polling = false
      }
    }
    pollTimer = setInterval(() => {
      updateProgress()
      void poll()
    }, 1000)
    void poll()
}

function keepCurrentSchedule() {
  if (conflictCandidate.value?.hasRequirements) localStorage.removeItem(requirementsStorageKey.value)
  conflictCandidate.value = null
  schedulingState.value.active = false
}

function useConflictCandidate() {
  const candidate = conflictCandidate.value
  if (!candidate || !candidate.result.rules || !Array.isArray(candidate.result.placements)) return
  pushUndoSnapshot()
  store.setWorkbenchRules(candidate.result.rules, candidate.taskId)
  setPlacementList(candidate.result.placements)
  syncDirtyPlacement()
  store.setScheduleDone(false)
  if (candidate.hasRequirements) {
    localStorage.removeItem(requirementsStorageKey.value)
    rememberRequirementsReport(candidate.taskId)
  }
  conflictCandidate.value = null
  schedulingState.value.active = false
  ElMessage.warning('已采用重合候选到工作台，请核对、调整后保存')
}

async function onRequirementsStarted(value: { taskId: string; preparation: RequirementPreparation }) {
  preparingSchedule.value = false
  scheduleSettingsDialogVisible.value = false
  rememberRequirementsReport('')
  const snapshot = value.preparation.snapshot
  store.setWorkbenchRules(snapshot.timeRules, snapshot.baseline.sourceTaskId || '')
  applyRemotePlacements(snapshot.baseline.placements)
  undoStack.value = []; redoStack.value = []
  monitorScheduleTask(value.taskId, true)
}

function requirementsInput(): PreparePayload {
  if (!store.workbenchRules) throw new Error('课表规则尚未加载')
  const placements = completeCoursePlacements(placementList.value, workbenchCourses.value)
  validateBindingPlacements(placements, workbenchBindings.value.courses, store.workbenchRules, false)
  return { run: { semester: currentSemester(), constraints: selectedSolveConstraints(),
    specialRequirements: specialRequirements.value,
    dateRange: scheduleDateRangePayload() },
    baseline: { semester: currentSemester(), placements, sourceTaskId: store.workbenchSourceTaskId || undefined,
      rulesVersion: placements.length ? store.workbenchRules.version : undefined } }
}

function clearAllPlacements() {
  pushUndoSnapshot()
  placementList.value = placementList.value.filter(item => getCourseById(item.courseId)?.taskScheduled || isCourseLocked(item.courseId))
  syncDirtyPlacement()
  ElMessage.success('已清空其他未锁定课程，导入的已排专业课及已锁定位置已保留')
}

function findInvalidPlacement() {
  const rules = store.workbenchRules
  return !rules || placementList.value.some(item => !isLegalStart(rules, item.startUnit, item.span))
}

function markParticipationSaved(ids: number[]) {
  if (!ids.length) return
  store.setCourses(store.courses.map(course => ids.includes(course.id) ? { ...course, weeklyScheduled: true } : course))
}

async function savePlacements(showMessage = true): Promise<boolean> {
  if (workbenchLoading.value || courseLoadError.value) { ElMessage.error('完整课程名单尚未加载，请先重新加载课程'); return false }
  if (savingSchedule.value) return false
  if (findInvalidPlacement() || !store.workbenchRules) {
    ElMessage.error('课表规则未加载，或存在超出节次范围、禁止跨段的课程')
    return false
  }
  const semester = currentSemester()
  savingSchedule.value = true
  try {
    const placements = completeCoursePlacements(placementList.value, workbenchCourses.value)
    if (bindingError.value || bindingLoading.value) throw new Error('请先加载理论实验绑定设置')
    validateBindingPlacements(placements, workbenchBindings.value.courses, store.workbenchRules, false)
    const payload = await confirmParticipationRestore({
      semester, placements: JSON.parse(JSON.stringify(placements)),
      sourceTaskId: store.workbenchSourceTaskId || undefined,
      rulesVersion: store.workbenchRules.version,
      sourceDraftSlot: store.appliedDraft?.slot,
      sourceDraftVersion: store.appliedDraft?.version,
      sourceDraftId: store.appliedDraft?.id,
      participatingCourseIds: store.workbenchParticipationIds.length ? [...store.workbenchParticipationIds] : undefined,
    })
    const res = await scheduleApi.saveSchedule(payload)
    if (res.code !== 0) throw new Error(res.message || '保存排课失败')
    markParticipationSaved(payload.participatingCourseIds || [...new Set(placements.map(item => item.courseId))])
    const saved = await scheduleApi.getScheduleBySemester(semester)
    if (saved.code !== 0 || !saved.data?.rules) throw new Error(saved.message || '保存后读取课表失败，请刷新后重试')
    store.setWorkbenchRules(saved.data.rules, saved.data.sourceTaskId || '')
    applyRemotePlacements(saved.data.placements)
    store.setCourses(store.courses.map(course => {
      const position = saved.data.placements.find(item => item.courseId === course.id)
      return (course.importedCourse || course.publicCourse) ? { ...course,
        publicDay: position ? DAYS.indexOf(position.day as typeof DAYS[number]) + 1 : undefined, publicStartUnit: position?.startUnit } : course
    }))
    await loadBindings().catch(() => ElMessage.warning('课表已保存，理论实验绑定刷新失败，请重新加载'))
    if (showMessage) ElMessage.success('排课修改已保存')
    return true
  } catch (error) {
    if (error === 'cancel' || error === 'close') return false
    const message = error instanceof Error ? error.message : '保存排课失败，请稍后重试'
    ElMessage.error(showMessage ? message : `启动前检查未通过，本次未启动排课：${message}`)
    return false
  } finally { savingSchedule.value = false }
}

function goNextStep() {
  if (!store.workflow.importDone) {
    ElMessage.warning('请先完成数据导入')
    return
  }
  if (!store.workflow.scheduleDone) {
    ElMessage.warning('请先保存排课结果，再进入下一步')
    return
  }
  router.push('/export')
}

function goPrevStep() {
  router.push('/import')
}

async function loadWorkbenchCourses() {
  workbenchLoading.value = true
  courseLoadError.value = ''
  try {
    const records = await courseApi.getAllCourses(currentSemester())
    if (!workbenchActive || store.semesterCode !== workbenchSemester) return
    store.setCourses(records)
    if (!store.workbenchDirty || !store.workbenchRules) await refreshRemoteSchedule()
    else if (workbenchCourses.value.some(course => course.teachingClass)) await loadBindings()
    if (localStorage.getItem(requirementsStorageKey.value) && auth.roles.includes('ADMIN')) {
      requirementsPayload.value = requirementsInput()
      requirementsResume.value = true
      requirementsDialogVisible.value = true
    }
    restoreRequirementsReport()
  } catch (error) {
    if (!workbenchActive || store.semesterCode !== workbenchSemester) return
    courseLoadError.value = error instanceof Error ? error.message : '完整课程名单加载失败，请重试'
  } finally {
    if (workbenchActive && store.semesterCode === workbenchSemester) workbenchLoading.value = false
  }
}

onMounted(() => {
  window.addEventListener('optimization-applying', onOptimizationApplying)
  window.addEventListener('keydown', onGlobalKeydown)
  window.addEventListener(AGENT_SCHEDULE_UPDATED_EVENT, onAgentScheduleUpdated)
  nextTick(() => {
    updateWorkbenchCardHeight()
    if (scheduleTableRef.value && 'ResizeObserver' in window) {
      tableResizeObserver = new ResizeObserver(updateWorkbenchCardHeight)
      tableResizeObserver.observe(scheduleTableRef.value)
    }
  })

  void loadWorkbenchCourses()
})

watch(
  classOptions,
  (groups) => {
    if (!Array.isArray(groups) || groups.length === 0) {
      selectedClass.value = ''
      return
    }
    if (!groups.includes(selectedClass.value)) {
      selectedClass.value = groups[0] || ''
    }
  },
  { immediate: true },
)

watch(
  [selectedClass, placementList],
  () => {
    nextTick(updateWorkbenchCardHeight)
  },
  { deep: true },
)

onBeforeUnmount(() => {
  requirementsReportSequence++
  window.removeEventListener('optimization-applying', onOptimizationApplying)
  window.removeEventListener('keydown', onGlobalKeydown)
  window.removeEventListener(AGENT_SCHEDULE_UPDATED_EVENT, onAgentScheduleUpdated)
  stopDragAutoScroll()
  tableResizeObserver?.disconnect()
  if (heightMeasureFrame !== null) cancelAnimationFrame(heightMeasureFrame)
  if (pollTimer) clearInterval(pollTimer)
  if (tipRotateTimer) clearInterval(tipRotateTimer)
  if (completionTimer) clearTimeout(completionTimer)
})

async function confirmLeaveWorkbench() {
  if (store.semesterBusy) { ElMessage.warning('请等待当前保存、导入或排课任务完成后再切换'); return false }
  if (!store.workbenchDirty) return true

  try {
    await ElMessageBox.confirm('当前排课修改尚未保存，是否先保存再离开？', '提示', {
      confirmButtonText: '保存并离开',
      cancelButtonText: '直接离开',
      type: 'warning',
      distinguishCancelAndClose: true,
    })
    return await savePlacements()
  } catch (error) {
    if (error === 'cancel') return true
    return false
  }
}
onBeforeRouteLeave(confirmLeaveWorkbench)
onMounted(() => semesters.setSwitchGuard(confirmLeaveWorkbench))
onBeforeUnmount(() => { workbenchActive = false; semesters.setSwitchGuard(); store.semesterBusy = false })
watch([optimizationConfirming, courseDeletionBusy, courseLockBusy, savingSchedule, preparingSchedule, draftApplying, bindingSaving, exclusionSaving, () => schedulingState.value.active], values => { store.semesterBusy = values.some(Boolean) })
</script>

<template>
  <section class="workbench page-section" :aria-busy="workbenchLoading">
    <el-alert v-if="courseLoadError" :title="courseLoadError" type="error" :closable="false">
      <el-button link type="primary" :disabled="workbenchLoading" @click="loadWorkbenchCourses">重新加载课程</el-button>
    </el-alert>
    <div class="toolbar" :inert="courseDeletionBusy || savingSchedule || draftApplying || workbenchLoading || !!courseLoadError || preparingSchedule || schedulingState.active">
      <div class="toolbar-left">
        <el-select v-model="selectedClass" style="width: 220px" placeholder="请选择班级" filterable>
          <el-option v-for="item in classOptions" :key="item" :label="item" :value="item" />
        </el-select>
        <el-button circle size="small" :disabled="!canUndo" @click="undoChange">↶</el-button>
        <span class="undo-tip">Ctrl+Z 撤销</span>
        <el-button @click="openScheduleSettingsDialog">排课设置</el-button>
        <el-dropdown v-if="draftsAvailable" split-button trigger="click" type="primary" :disabled="savingSchedule || !auth.roles.includes('ADMIN')"
          @click="savePlacements()" @command="openDraftDialog('save')">
          保存修改
          <template #dropdown><el-dropdown-menu><el-dropdown-item command="save-draft">保存到方案</el-dropdown-item></el-dropdown-menu></template>
        </el-dropdown>
        <el-button v-else type="primary" :loading="savingSchedule" @click="savePlacements()">保存修改</el-button>
        <el-button type="danger" plain @click="clearAllPlacements">清空所排课程</el-button>
        <el-button v-if="draftsAvailable" @click="openDraftDialog('apply')">方案草稿</el-button>
      </div>
      <div class="toolbar-tip">
        <div v-if="store.appliedDraft" class="draft-pending" role="status">已应用「{{ store.appliedDraft.name }}」· 尚未保存<span v-if="pendingParticipationCount"> · {{ pendingParticipationCount }} 门课程待恢复参与排课</span></div>
        <div class="toolbar-hint"><span class="toolbar-hint-text">双击未锁定课程回池；任务表已排课参与自动排课并尽量保位</span></div>
      </div>
    </div>

    <div
      class="panel"
      :inert="courseDeletionBusy || savingSchedule || draftApplying || workbenchLoading || !!courseLoadError || preparingSchedule || schedulingState.active"
      :style="{ '--workbench-card-height': `${workbenchCardHeight}px` }"
    >
        <aside class="left gov-card" @dragover.prevent @drop="onDropToPool">
        <div class="pool-header">
          <h3 class="pool-title">待排课程池</h3>
          <el-button v-if="draftsAvailable" circle type="primary" plain :icon="Plus" aria-label="新增课程" title="新增课程"
            :disabled="!auth.roles.includes('ADMIN') || !store.workbenchRules" @click="courseCreateVisible = true" />
        </div>
        <el-input v-model="poolKeyword" class="pool-search" :prefix-icon="Search" clearable aria-label="搜索待排课程"
          placeholder="搜索课程、代码、教师或教学班" />
        <p class="pool-count" role="status">{{ poolKeyword.trim() ? `匹配 ${filteredCoursePool.length} / 待排 ${coursePool.length}` : `待排 ${coursePool.length} 门` }}</p>
        <div ref="poolListRef" class="pool-list">
          <el-empty v-if="filteredCoursePool.length === 0" :image-size="64" :description="coursePool.length ? '未找到匹配课程' : '当前班级暂无待排课程'" />
          <div
            v-for="course in filteredCoursePool"
            :key="course.id"
            class="course-card"
            :class="{ 'shared-placed': isPlacedInOtherClasses(course.id), 'public-course-card': course.publicCourse, 'imported-professional-card': course.taskScheduled, 'experimental-card': course.experimental, 'partial-weeks-card': poolHasPartialWeeks(course.id) }"
            draggable="true"
            tabindex="0"
            title="右键查看教学任务详情"
            @contextmenu.prevent.stop="openCourseTaskDetail(course.id, true)"
            @keydown.shift.f10.prevent.stop="openCourseTaskDetail(course.id, true)"
            @keydown.tab.stop
            @dragstart="onDragStart($event, course.id)"
            @dragend="onDragEnd"
          >
            <p class="name">{{ course.name }}</p>
            <p class="meta" v-if="bindingFor(course.id, pendingBindings)">理论＋实验 · 已绑定</p>
            <p class="meta" v-else>{{ course.experimental ? '实验/实践课' : '理论课' }}</p>
            <p class="meta">教师：{{ course.teacher || '未提供' }}</p>
            <p v-for="label in poolWeekLabels(course.id)" :key="label" class="meta course-weeks">{{ label }}</p>
            <p class="meta">
              节数：{{ bindingFor(course.id, pendingBindings)?.totalUnits ?? getLessonSpan(course) }}
            </p>
            <p class="meta" v-if="bindingFor(course.id, pendingBindings)">理论 {{ bindingFor(course.id, pendingBindings)?.theoryUnits }} 节＋实验 {{ bindingFor(course.id, pendingBindings)?.labUnits }} 节</p>
            <p class="meta placed-class">{{ placedClassText(course.id) }}</p>
            <div v-if="lockFeatureEnabled" class="lock-row">
              <el-tag v-if="isCourseLocked(course.id)" type="warning" size="small">已锁定</el-tag>
              <el-button link type="primary" @click.stop="toggleCourseLock(course.id)">
                {{ isCourseLocked(course.id) ? '解除锁定' : '锁定课程' }}
              </el-button>
            </div>
          </div>
        </div>
      </aside>

      <main class="middle gov-card">
        <table ref="scheduleTableRef" class="schedule-table" @dragleave="onTableDragLeave">
          <thead>
            <tr>
              <th class="lesson-col">节次</th>
              <th v-for="day in DAYS" :key="day">{{ day }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="lessonUnit in LESSON_UNITS" :key="lessonUnit">
              <td class="lesson-col">第 {{ lessonUnit }} 节</td>
              <template v-for="day in DAYS" :key="`${day}-${lessonUnit}`">
                <td
                  v-if="shouldRenderCell(selectedClass, day, lessonUnit)"
                  class="drop-cell"
                  :class="{ preview: isPreviewCell(day, lessonUnit), 'multiple-cards': getCellPlacements(selectedClass, day, lessonUnit).length > 1 }"
                  :rowspan="getCellRowSpan(selectedClass, day, lessonUnit)"
                  @dragenter.prevent="onCellDragOver($event, day, lessonUnit)"
                  @dragover.prevent="onCellDragOver($event, day, lessonUnit)"
                  @drop.prevent="onDropToCell($event, selectedClass, day, lessonUnit)"
                >
                  <div
                    v-for="placement in getCellPlacements(selectedClass, day, lessonUnit)"
                    :key="placement.id"
                    class="placed"
                    :class="{ 'public-course-card': getCourseById(placement.courseId)?.publicCourse, 'imported-professional-card': getCourseById(placement.courseId)?.taskScheduled, 'overlap-part': isOverlappingCell(selectedClass, day, lessonUnit), 'experimental-card': getCourseById(placement.courseId)?.experimental, 'partial-weeks-card': courseWeeks(placement.courseId).isPartial }"
                    :draggable="!isCourseLocked(placement.courseId)"
                    tabindex="0"
                    title="右键查看教学任务详情"
                    @contextmenu.prevent.stop="openCourseTaskDetail(placement.courseId, false, placement)"
                    @keydown.shift.f10.prevent.stop="openCourseTaskDetail(placement.courseId, false, placement)"
                    @keydown.tab.stop
                    @dragstart="onDragStart($event, placement.courseId, placement)"
                    @dragend="onDragEnd"
                    @dblclick="onDoubleClickPlacement(placement.id)"
                  >
                    <div class="placed-name">{{ getCourseById(placement.courseId)?.name }}</div>
                    <div class="placed-meta">{{ getCourseById(placement.courseId)?.publicCourse ? '公共课' : getCourseById(placement.courseId)?.experimental ? '实验/实践课' : '理论课' }}<span v-if="getCourseById(placement.courseId)?.taskScheduled"> · 任务表已排课</span></div>
                    <div class="placed-meta">教师：{{ getCourseById(placement.courseId)?.teacher }}</div>
                    <div class="placed-meta course-weeks">周次：{{ courseWeeks(placement.courseId).label }}</div>
                    <div class="placed-meta">第 {{ placement.startUnit }}–{{ placement.startUnit + placement.span - 1 }} 节</div>
                    <el-tag v-if="isOverlappingCell(selectedClass, day, lessonUnit)" type="danger" size="small">重合</el-tag>
                    <el-tag v-if="isCourseLocked(placement.courseId)" type="warning" size="small">已锁定</el-tag>
                  </div>
                </td>
              </template>
            </tr>
          </tbody>
        </table>
        <div v-if="dragPreviewStyle" class="drop-preview" :style="dragPreviewStyle" aria-hidden="true"></div>
      </main>
    </div>

    <ScheduleDraftDialog v-if="draftsAvailable" v-model="draftDialogVisible" :mode="draftMode"
      :semester="currentSemester()" :payload="draftPayload" @saved="onDraftSaved" @apply="applyDraft" @deleted="onDraftDeleted" />

    <el-dialog
      v-model="scheduleSettingsDialogVisible"
      class="schedule-settings-dialog"
      title="排课设置"
      width="760px"
      append-to-body
      :teleported="true"
      :align-center="true"
      :lock-scroll="true"
    >
      <div class="setting-section">
        <div class="setting-title">1. 时间安排</div>
        <div class="setting-row">
          <el-date-picker
            v-model="scheduleDateRange"
            type="daterange"
            start-placeholder="开始日期"
            end-placeholder="结束日期"
            range-separator="至"
            unlink-panels
          />
          <span class="week-count">周数：{{ scheduleWeeks }} 周</span>
        </div>
      </div>

      <div class="setting-section">
        <div class="setting-title">2. 约束条件</div>
        <el-checkbox-group v-model="selectedConstraints" class="constraint-group">
          <el-checkbox v-for="item in availableConstraintOptions" :key="item" :value="item"
            :title="constraintDescriptions[item]">{{
            item
          }}</el-checkbox>
        </el-checkbox-group>
        <div class="priority-setting-row">
          <span id="schedule-priority-label">排课策略</span>
          <el-radio-group v-model="effectiveSchedulePriority" aria-labelledby="schedule-priority-label" :disabled="!prioritySupported">
            <el-radio value="OVERLAP_FIRST">优先减少重合</el-radio>
            <el-radio value="IMPORTED_POSITION_FIRST">优先保留已排专业课</el-radio>
            <el-radio value="IMPORTED_POSITION_FIXED" :disabled="!fixedPrioritySupported">不改动已排专业课</el-radio>
          </el-radio-group>
        </div>
        <p class="priority-setting-hint" role="status">{{ !prioritySupported
          ? '当前后端使用减少重合优先策略，更新后端后可切换。'
          : schedulePriority === 'IMPORTED_POSITION_FIXED' && !fixedPrioritySupported
            ? '当前后端尚不支持不改动已排专业课，暂按减少重合优先执行；更新后端后可选择。'
          : schedulePriority === 'IMPORTED_POSITION_FIXED'
            ? '当前课表中的任务表已排专业课位置作为本次排课的硬约束；回池课程仍参与排课，不改变原有锁定状态。'
          : schedulePriority === 'IMPORTED_POSITION_FIRST'
            ? '硬约束优先；随后尽量保持任务表已排课位置，再减少重合，结果可能保留重合候选。'
            : '硬约束优先；随后减少重合，再尽量保持任务表已排课位置。' }}</p>
      </div>

      <div class="setting-section">
        <div class="setting-title">3. 教师偏好</div>
        <el-button plain @click="openPreferenceDialog">设置教师偏好</el-button>
      </div>

      <div class="setting-section">
        <div class="setting-title">4. 理论实验绑定设置</div>
        <div class="binding-setting-row">
          <span>{{ bindingLoading ? '正在加载…' : `已设置 ${boundCourseCount} 门课绑定` }}</span>
          <el-button plain :disabled="bindingLoading" @click="openBindingDialog">查看课程</el-button>
        </div>
        <p class="binding-hint">默认连排，理论在前、实验在后；各门课程均可设置分开排课及节数。任务表中已带上课时间的课程不展示；超过最大时段的课程须分开排课。</p>
        <el-alert v-if="workbenchCourses.length > 0 && workbenchCourses.every(course => !course.teachingClass)"
          title="现有教学任务缺少教学班信息，请重新导入源 Excel 后设置理论实验绑定。" type="info" :closable="false" />
        <el-alert v-if="bindingError" :title="bindingError" type="error" :closable="false" />
      </div>

      <div class="setting-section">
        <div class="setting-title">5. 不参与排课的课程</div>
        <div class="binding-setting-row">
          <span>已排除 {{ excludedCourseCount }} 门课</span>
          <el-button plain @click="openExclusionDialog">查看课程</el-button>
        </div>
        <p class="binding-hint">排除的课程保留在教学任务中，不进入待排池和自动排课。系统自动排除的集中实践课程不可取消。</p>
      </div>

      <div class="setting-section">
        <div class="setting-title">6. 其他特殊要求</div>
        <el-input
          v-model="specialRequirements"
          type="textarea"
          :rows="3"
          maxlength="1000" show-word-limit
          placeholder="例如：地信221周三下午禁止排课；如果方便，尽量避开周五下午"
        />
      </div>

      <template #footer>
        <div class="setting-footer">
          <el-button @click="scheduleSettingsDialogVisible = false">返回</el-button>
          <el-button type="primary" :loading="preparingSchedule" @click="launchSmartSchedule">启动智能排课</el-button>
        </div>
      </template>
    </el-dialog>

    <el-dialog v-model="exclusionDialogVisible" title="不参与排课的课程" width="1060px" append-to-body destroy-on-close
      :close-on-click-modal="false" :close-on-press-escape="!exclusionSaving" :show-close="!exclusionSaving">
      <p class="binding-hint">移到右侧的课程不参与排课，移回左侧可恢复。保存后将移除被排除课程的已排位置；取消不生效。按教学任务选择，同名课程可通过教学班、教师区分。</p>
      <el-alert v-if="!canEditExclusions" title="仅管理员可修改排除课程，当前为只读模式。" type="info" :closable="false" />
      <el-alert v-if="exclusionError" :title="exclusionError" type="error" :closable="false">
        <el-button link type="primary" @click="openExclusionDialog">重新加载</el-button>
      </el-alert>
      <div v-loading="exclusionLoading || exclusionSaving" class="binding-transfer" :inert="exclusionLoading || exclusionSaving || !!exclusionError">
        <el-transfer v-model="exclusionDraft" :data="exclusionTransferData" filterable :filter-method="filterExclusionCourse" filter-placeholder="搜索课程代码、名称、教学班或教师"
          :titles="['参与排课', '已排除课程']" :button-texts="['恢复排课', '排除课程']">
          <template #default="{ option }"><span :title="option.label">{{ option.label }}</span></template>
          <template #left-empty><p class="binding-hint">暂无参与排课的课程</p></template>
          <template #right-empty><p class="binding-hint">暂无已排除课程</p></template>
        </el-transfer>
      </div>
      <template #footer>
        <el-button :disabled="exclusionSaving" @click="exclusionDialogVisible = false">取消</el-button>
        <el-button v-if="canEditExclusions" type="primary" :loading="exclusionSaving"
          :disabled="exclusionLoading || !!exclusionError" @click="saveExclusions">保存排除设置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="bindingDialogVisible" title="理论实验绑定设置" width="1060px" style="max-width: calc(100vw - 32px)" append-to-body
      :close-on-click-modal="false" :close-on-press-escape="!bindingSaving" :show-close="!bindingSaving">
      <p class="binding-hint">以下为可设置的理论＋实验课程，包括单次合计不超过 3 节的课程；任务表中已带上课时间的课程不展示。左侧默认连排；移到右侧可分开排课。点击齿轮可调整理论／实验节数，总节数保持不变。超过当前最大时段的课程须留在右侧。</p>
      <el-alert v-if="bindingError" :title="bindingError" type="error" :closable="false">
        <el-button link type="primary" @click="openBindingDialog">重新加载</el-button>
      </el-alert>
      <div v-loading="bindingLoading || bindingSaving" class="binding-transfer binding-options-transfer" :inert="bindingLoading || bindingSaving || !!bindingError || !canEditBindings">
        <el-transfer v-model="bindingDraft" :data="bindingTransferData" filterable filter-placeholder="搜索课程、教学班、教师或教室"
          :titles="['默认连排', '可分开排课']" :button-texts="['默认连排', '分开排课']" @change="onBindingTransfer">
          <template #default="{ option }">
            <span class="binding-option-row"><span :title="option.label">{{ option.label }}</span>
              <el-button class="binding-gear" text :icon="Setting" :aria-label="`设置 ${option.label.split(' · ')[0]} ${option.key}`"
                @click.stop.prevent="openBindingOption(option.key)" @keydown.space.stop.prevent="openBindingOption(option.key)" />
            </span>
          </template>
          <template #left-empty><p class="binding-hint">暂无默认连排课程</p></template>
          <template #right-empty><p class="binding-hint">暂无可分开排课课程</p></template>
        </el-transfer>
      </div>
      <p v-if="!bindingLoading && !bindingError && bindingTransferData.length === 0" class="binding-hint">暂无需要设置的课程。</p>
      <template #footer>
        <el-button :disabled="bindingSaving" @click="bindingDialogVisible = false">取消</el-button>
        <el-button v-if="canEditBindings" type="primary" :loading="bindingSaving" :disabled="bindingLoading || !!bindingError" @click="saveBindings">保存绑定</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="bindingOptionVisible" title="理论／实验节数设置" width="420px" style="max-width: calc(100vw - 32px)" append-to-body :close-on-click-modal="false">
      <template v-if="editingBinding">
        <p>{{ editingBinding.courseName }} · {{ editingBinding.teachingClass }}</p>
        <el-form label-position="top">
          <el-form-item label="理论节数">
            <el-input-number v-model="editingTheoryUnits" aria-label="理论节数" :min="1" :max="editingBinding.totalUnits - 1" :precision="0" />
          </el-form-item>
          <el-form-item label="实验节数"><span>{{ editingBinding.totalUnits - editingTheoryUnits }} 节</span></el-form-item>
          <p class="binding-hint">合计 {{ editingBinding.totalUnits }} 节，总节数不变。</p>
          <el-checkbox v-if="bindingDraft.includes(editingBinding.theoryCourseId)" v-model="editingDifferentDay">不排在同天</el-checkbox>
        </el-form>
      </template>
      <template #footer><el-button @click="bindingOptionVisible = false">取消</el-button><el-button type="primary" @click="applyBindingOption">应用</el-button></template>
    </el-dialog>

    <ScheduleRequirementsDialog v-model="requirementsDialogVisible" :payload="requirementsPayload"
      :storage-key="requirementsStorageKey" :resume="requirementsResume" @restored="restoreSpecialRequirements"
      @started="onRequirementsStarted" />

    <TeacherPreferenceDialog v-model="preferenceDialogVisible" :semester="workbenchSemester"
      :scheduling="schedulingState.active || preparingSchedule" />

    <el-collapse v-model="diagnosisActive" class="diagnosis-collapse">
      <el-collapse-item name="diagnosis">
        <template #title>实时诊断与冲突面板</template>
        <section class="diagnosis-panel gov-card-soft">
          <section v-if="diagnosisExpanded && requirementsReportTaskId" class="requirements-report" aria-label="本次要求满足报告"
            :aria-busy="requirementsReportLoading">
            <div class="requirements-report-heading">
              <h3>本次要求满足情况</h3>
              <el-button size="small" :loading="requirementsReportLoading" @click="loadRequirementsReport">刷新报告状态</el-button>
            </div>
            <p v-if="requirementsReportLoading" role="status">正在读取要求满足报告…</p>
            <el-alert v-if="requirementsReportError" :title="requirementsReportError" type="error" :closable="false" />
            <template v-if="requirementsReport">
              <p class="requirements-report-meta">{{ requirementsLocallyChanged ? '原求解结果报告，工作台安排已修改；此报告不能证明当前安排仍满足要求。' : requirementsReport.message }}</p>
              <p class="requirements-report-meta">任务 {{ requirementsReport.taskId }} · 已确认版本 {{ requirementsReport.confirmedRevision }}</p>
              <ul class="requirements-report-entries"><li v-for="(entry, index) in requirementsReport.entries || []" :key="index">
                <p>{{ entry.evidence.join('；') }} · {{ { MUST: '必须满足', SPECIAL: '本次优先', REGULAR: '一般偏好' }[entry.priorityClass] }} ·
                  {{ { SATISFIED: '满足', PARTIAL: '部分满足', UNSATISFIED: '未满足', NOT_APPLICABLE: '无适用对象', MEASURED: '实际指标' }[entry.status] || entry.status }}
                  · {{ entry.metricName }}：{{ entry.metric }}<span v-if="entry.fixedViolationUnits">（固定位置不符合 {{ entry.fixedViolationUnits }} 节）</span></p>
                <details><summary>范围与核验说明</summary><p>影响 {{ entry.courseIds.length }} 个教学任务。{{ entry.reason }}</p>
                  <p v-if="entry.maximumDailyLoadDifference !== undefined">班级最大每日课量差：{{ entry.maximumDailyLoadDifference }} 节。按每日课量差不超过 1 节标为满足，其他结果保留实际指标，不能据此推断全局最优。</p>
                </details>
              </li></ul>
              <p v-for="adjustment in requirementsReport.regularAdjustments || []" :key="adjustment.kind">
                常规偏好{{ adjustment.choice === 'LOWER' ? '降低' : '保持标准' }} · {{ adjustment.scope }} ·
                {{ adjustment.metricName }}：{{ adjustment.metric }}<span v-if="!adjustment.active">（对应普通选项未启用，本次没有计分影响）</span>
              </p>
            </template>
          </section>
          <el-empty v-if="conflictLogs.length === 0" description="暂无冲突日志" />
          <ul v-else class="logs">
            <li v-for="(log, index) in conflictLogs" :key="index">{{ log }}</li>
          </ul>
        </section>
      </el-collapse-item>
    </el-collapse>

    <div class="bottom-actions">
      <el-button @click="goPrevStep">上一步：导入数据</el-button>
      <el-button type="primary" plain :disabled="!store.workflow.scheduleDone" @click="goNextStep">
        下一步：生成课表
      </el-button>
    </div>

    <Teleport to="body">
    <Transition name="scheduling-overlay">
      <div v-if="schedulingState.active" class="scheduling-overlay" role="dialog" aria-modal="true" aria-labelledby="schedule-progress-title">
        <div class="scheduling-card" :class="{ 'is-done': schedulingState.status === 'completed', 'is-error': schedulingState.status === 'failed', 'is-review': schedulingState.status === 'needs_review' || !!schedulingState.overlapUnits }">
          <!-- Icon area -->
          <div class="scheduling-icon">
            <template v-if="schedulingState.status === 'needs_review'">
              <div class="icon-review" aria-hidden="true">!</div>
            </template>
            <template v-else-if="schedulingState.status === 'completed'">
              <div class="icon-success">
                <svg viewBox="0 0 48 48" fill="none"><circle cx="24" cy="24" r="22" stroke="#22c55e" stroke-width="2.5"/><path d="M14 24l7 7 13-13" stroke="#22c55e" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/></svg>
              </div>
            </template>
            <template v-else-if="schedulingState.status === 'failed'">
              <div class="icon-error">
                <svg viewBox="0 0 48 48" fill="none"><circle cx="24" cy="24" r="22" stroke="#ef4444" stroke-width="2.5"/><path d="M17 17l14 14M31 17L17 31" stroke="#ef4444" stroke-width="2.5" stroke-linecap="round"/></svg>
              </div>
            </template>
            <template v-else>
              <div class="icon-running">
                <div class="pulse-ring ring-outer" />
                <div class="pulse-ring ring-inner" />
                <div class="pulse-core">
                  <svg viewBox="0 0 32 32" fill="none"><rect x="4" y="4" width="10" height="10" rx="2" fill="#3b82f6" opacity="0.9"/><rect x="18" y="4" width="10" height="10" rx="2" fill="#3b82f6" opacity="0.6"/><rect x="4" y="18" width="10" height="10" rx="2" fill="#3b82f6" opacity="0.6"/><rect x="18" y="18" width="10" height="10" rx="2" fill="#3b82f6" opacity="0.35"/></svg>
                </div>
              </div>
            </template>
          </div>

          <!-- Title -->
          <h2 id="schedule-progress-title" class="scheduling-title">
            {{ schedulingState.status === 'needs_review' ? '候选课表仍有重合' : schedulingState.status === 'completed' ? (schedulingState.overlapUnits ? '排课结果有重合' : '排课完成') : schedulingState.status === 'failed' ? '排课失败' : '智能排课进行中' }}
          </h2>

          <!-- Progress -->
          <div v-if="schedulingState.status !== 'failed'" class="scheduling-progress">
            <div class="progress-track" role="progressbar" aria-label="排课进度" :aria-valuenow="schedulingState.progress" aria-valuemin="0" aria-valuemax="100">
              <div
                class="progress-fill"
                :class="{ 'is-done': schedulingState.status === 'completed' }"
                :style="{ width: schedulingState.progress + '%' }"
              />
            </div>
            <div class="progress-meta">
              <span class="progress-pct">{{ schedulingState.progress }}%</span>
              <span v-if="solverBudgetKnown" class="progress-budget">最长 {{ solverBudgetLabel }}</span>
            </div>
          </div>

          <!-- Status text -->
          <p class="scheduling-status-text">
            <template v-if="schedulingState.status === 'needs_review'">
              全学期仍有 {{ schedulingState.overlapUnits }} 个重合课节，当前课表未被替换。可以保留当前课表，或采用候选后调整并保存。
            </template>
            <template v-else-if="schedulingState.status === 'completed'">
              共 {{ placementList.length }} 条排课结果<span v-if="schedulingState.overlapUnits">，含 {{ schedulingState.overlapUnits }} 个重合课节</span>
            </template>
            <template v-else-if="schedulingState.status === 'failed'">
              {{ schedulingState.errorMessage || '请检查数据后重试' }}
            </template>
            <template v-else-if="preparingSchedule">
              正在保存当前课表并启动排课，请稍候…
            </template>
            <template v-else>
              {{ statusTips[currentTipIndex] }}
            </template>
          </p>
          <ul v-if="conflictCandidate?.result.overlapDetails?.length" class="candidate-overlaps">
            <li v-for="(item, index) in conflictCandidate.result.overlapDetails.slice(0, 5)" :key="index">
              {{ item.className }} · {{ DAYS[item.dayOfWeek - 1] }} {{ item.startUnit }}–{{ item.endUnit }}节：{{ item.firstCourse }} / {{ item.secondCourse }}
            </li>
          </ul>

          <!-- Actions -->
          <div class="scheduling-actions">
            <template v-if="schedulingState.status === 'needs_review'">
              <button class="sched-btn sched-btn-ghost" @click="keepCurrentSchedule">不保留此方案</button>
              <button class="sched-btn sched-btn-ghost" @click="useConflictCandidate">采用此方案</button>
            </template>
            <template v-else-if="schedulingState.status === 'completed'">
              <button class="sched-btn sched-btn-primary" @click="schedulingState.active = false">查看课表</button>
            </template>
            <template v-else-if="schedulingState.status === 'failed'">
              <button class="sched-btn sched-btn-ghost" @click="schedulingState.active = false">返回设置</button>
            </template>
            <template v-else>
              <button class="sched-btn sched-btn-ghost" :disabled="preparingSchedule" @click="cancelScheduling">取消排课</button>
            </template>
          </div>
        </div>
      </div>
    </Transition>
    </Teleport>
    <div class="course-task-detail-host" :data-open="courseTaskDetailVisible">
      <CourseTaskDetailDialog v-model="courseTaskDetailVisible" :courses="courseTaskDetailCourses"
        :semester-code="workbenchSemester" :semester-name="semesters.records.find(item => item.code === workbenchSemester)?.name"
        :can-delete="auth.roles.includes('ADMIN') && draftsAvailable && !courseTaskDetailCourses.some(course => course.publicCourse)"
        :can-change-lock="auth.roles.includes('ADMIN') && draftsAvailable && !schedulingState.active && !preparingSchedule && courseTaskDetailCourses.some(course => course.importedCourse)"
        :can-ask="assistant?.supported.value && !courseTaskDetailCourses.some(course => course.publicCourse)"
        :busy="courseDeletionBusy || courseLockBusy" @lock="changeImportedCourseLock" @ask="askAboutCourse" @delete="previewCourseDeletion" />
    </div>
    <el-dialog v-model="importedChangesVisible" title="任务表已排课位置调整" width="720px" append-to-body align-center>
      <p>本次排课有 {{ importedCourseChanges.length }} 个任务表已排课卡片调整了位置，请核对以下变化：</p>
      <ul class="imported-course-changes">
        <li v-for="change in importedCourseChanges" :key="change.courseId">
          <strong>{{ change.name }}</strong> · {{ change.taskType }} · {{ change.teacher }} · {{ change.classes }} · {{ change.weeks }}<br>
          {{ change.beforeDay }} 第{{ change.beforeStart }}–{{ change.beforeStart + change.span - 1 }}节
          → {{ change.afterDay }} 第{{ change.afterStart }}–{{ change.afterStart + change.span - 1 }}节
        </li>
      </ul>
      <template #footer><el-button @click="importedChangesVisible = false">知道了</el-button></template>
    </el-dialog>
    <el-dialog :model-value="!!courseDeletePreview" title="确认删除课程" width="560px" append-to-body align-center
      :close-on-click-modal="false" :close-on-press-escape="!courseDeletionBusy" :show-close="!courseDeletionBusy"
      @update:model-value="(value: boolean) => { if (!value && !courseDeletionBusy) courseDeletePreview = null }"
      @opened="courseDeleteCancel?.$el.focus()">
      <template v-if="courseDeletePreview">
        <p>确定删除以下教学任务吗？</p>
        <ul class="course-delete-list">
          <li v-for="course in courseDeletePreview.courses" :key="course.id">
            <strong>{{ course.name }}</strong> · {{ course.teachingClass || course.courseCode || `任务 ${course.id}` }}
            <p>教师：{{ course.teacher || '未提供' }}；班级：{{ course.classGroup || '未提供' }}</p>
          </li>
        </ul>
        <p>将同步移除 {{ courseDeletePreview.savedPlacementCount }} 条已保存位置，清理相关课节和方案数据，并更新 {{ courseDeletePreview.draftCount }} 份草稿。旧排课结果和相关调课确认将失效。</p>
        <p>删除后不再参与排课，不能通过 Ctrl+Z 恢复。其他课程的未保存调整会保留。</p>
      </template>
      <template #footer>
        <el-button ref="courseDeleteCancel" :disabled="courseDeletionBusy" @click="courseDeletePreview = null">取消</el-button>
        <el-button type="danger" :loading="courseDeletionBusy" :disabled="courseDeletionBusy" @click="confirmCourseDeletion">确认删除</el-button>
      </template>
    </el-dialog>
    <CourseCreateDialog v-model="courseCreateVisible" :semester="workbenchSemester" :class-groups="store.classGroups"
      :selected-class="selectedClass" :rules="store.workbenchRules" @created="onCourseCreated" />
  </section>
</template>

<style scoped>
.course-delete-list { padding-left: 22px; line-height: 1.7; }
.course-delete-list p { margin: 4px 0 12px; color: var(--app-text-secondary); }
.placed + .placed { margin-top: 6px; }
.workbench {
  position: relative;
  background: #ffffff;
  border-radius: 16px;
}

.toolbar {
  margin-bottom: 16px;
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  padding: 16px 20px;
  border: 1px solid rgba(226, 232, 240, 0.8);
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.8);
  backdrop-filter: blur(12px);
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.03);
}

.toolbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
}

.toolbar-tip {
  color: #64748b;
  font-size: 13px;
  white-space: normal;
  text-align: right;
}

.toolbar-hint {
  display: flex;
  justify-content: flex-end;
  align-items: flex-start;
  max-inline-size: 18em;
  max-block-size: 1.5em;
  transition:
    max-inline-size 180ms ease 80ms,
    max-block-size 180ms ease 80ms;
}

.toolbar-hint-text {
  flex: none;
  white-space: nowrap;
  opacity: 1;
  visibility: visible;
  transition: opacity 180ms ease 80ms, visibility 0s linear 80ms;
}

:global(.agent-sidebar.is-open + .app-main .workbench .toolbar) {
  flex-wrap: wrap;
}

:global(.agent-sidebar.is-open + .app-main .workbench .toolbar-tip) {
  margin-inline-start: auto;
}

:global(.agent-sidebar.is-open + .app-main .workbench .toolbar-hint) {
  max-inline-size: 0;
  max-block-size: 0;
  transition-delay: 0s;
}

:global(.agent-sidebar.is-open + .app-main .workbench .toolbar-hint-text) {
  opacity: 0;
  visibility: hidden;
  transition-duration: 100ms, 0s;
  transition-timing-function: ease-out, linear;
  transition-delay: 0s, 100ms;
}

@media (prefers-reduced-motion: reduce) {
  .toolbar-hint,
  .toolbar-hint-text {
    transition: none;
  }
}

.draft-pending { color: var(--el-color-warning-dark-2); margin-bottom: 4px; }

.undo-tip {
  font-size: 12px;
  color: #94a3b8;
}

.panel {
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: 16px;
}

.left, .middle {
  box-sizing: border-box;
  padding: 16px;
  background: #fff;
  border: 1px solid rgba(226, 232, 240, 0.8);
  border-radius: 16px;
  box-shadow: 0 4px 20px rgba(15, 23, 42, 0.02);
}

.left {
  display: flex;
  flex-direction: column;
  height: var(--workbench-card-height, 620px);
  overflow: hidden;
  transition: height 0.3s ease;
}

.icon-review { width: 62px; height: 62px; margin: 0 auto; border: 2px solid #d97706; border-radius: 50%; color: #b45309; font-size: 38px; line-height: 58px; font-weight: 600; }
.candidate-overlaps { max-height: 150px; overflow-y: auto; padding-left: 20px; margin: 12px 0; color: var(--app-text-secondary); text-align: left; font-size: 13px; line-height: 1.7; }
.scheduling-card.is-review .scheduling-actions { flex-wrap: wrap; }

.pool-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 12px;
  margin-bottom: 12px;
  border-bottom: 1px solid var(--app-border);
}

.pool-title {
  margin: 0;
  color: var(--el-text-color-primary);
  font-size: 15px;
  font-weight: 700;
}

.pool-search { flex-shrink: 0; }
.pool-count { margin: 8px 0 12px; color: var(--el-text-color-secondary); font-size: 12px; }

.pool-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding-right: 4px;
}

.middle {
  position: relative;
  overflow: visible;
  height: auto;
  transition: min-height 0.3s ease;
}

/* 课程卡片 */
.course-card:focus-visible,
.placed:focus-visible {
  outline: 2px solid var(--el-color-primary);
  outline-offset: 2px;
}

.course-card {
  border: 1px solid #cbd5e1;
  background: #f1f5f9;
  border-radius: 12px;
  padding: 10px 12px;
  margin-bottom: 10px;
  cursor: grab;
  transition: transform 0.2s, box-shadow 0.2s, border-color 0.2s;
}

.course-card:hover {
  transform: translateY(-2px);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.05);
  border-color: #94a3b8;
  background: #e2e8f0;
}

.course-card.shared-placed {
  background: #f0fdf4;
  border-color: #bbf7d0;
}

.course-card.experimental-card,
.placed.experimental-card {
  background: var(--app-lab-bg);
  border-color: var(--app-lab-border);
}
.course-card.experimental-card:hover,
.placed.experimental-card:hover { background: var(--app-lab-hover); }
.placed.experimental-card .placed-name,
.placed.experimental-card .placed-meta { color: var(--app-lab-text); }
.binding-setting-row { display: flex; align-items: center; gap: 20px; color: var(--app-text-regular); }
.binding-hint { color: var(--app-text-secondary); font-size: 13px; line-height: 1.7; margin: 10px 0 16px; }
.binding-option-row { display: flex; align-items: center; width: 100%; gap: 8px; }
.binding-option-row > span { flex: 1; min-width: 0; }
.binding-gear { flex: none; }
.binding-options-transfer :deep(.el-checkbox__label) { width: 100%; min-width: 0; }
.binding-transfer { margin: 18px 0; }
.binding-transfer :deep(.el-transfer) { display: flex; align-items: center; }
.binding-transfer :deep(.el-transfer-panel) { flex: 1; min-width: 0; }
.binding-transfer :deep(.el-transfer__buttons) { padding: 0 18px; display: flex; flex-direction: column; gap: 10px; }
.binding-transfer :deep(.el-transfer__buttons .el-button) { margin: 0; }
.binding-transfer :deep(.el-transfer-panel__item) { height: auto; min-height: 62px; align-items: flex-start; padding: 10px 14px; }
.binding-transfer :deep(.el-transfer-panel__item .el-checkbox__label) { white-space: normal; line-height: 1.65; }

.course-card .name {
  font-weight: 700;
  margin-bottom: 4px;
  font-size: 13px;
  color: #1e293b;
}

.course-card .meta {
  color: #64748b;
  font-size: 12px;
  margin-bottom: 2px;
  line-height: 1.4;
}

.placed-class {
  color: #0ea5e9;
  font-weight: 500;
}

.lock-row {
  margin-top: 6px;
  display: flex;
  align-items: center;
  justify-content: space-between;
}

/* 课表网格优化 */
.schedule-table {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  border-style: hidden; /* Remove thick outer border */
}

.schedule-table th,
.schedule-table td {
  border: 1px solid #e2e8f0; /* Subtle 1px divider */
  text-align: center;
  transition: background 0.2s;
}

.lesson-col {
  width: 100px;
  background: #f8fafc;
  font-weight: 600;
  color: #475569;
  font-size: 13px;
}

.schedule-table th {
  background: #f8fafc;
  color: #334155;
  font-weight: 600;
  padding: 12px 0;
  font-size: 14px;
}

.drop-cell {
  height: 54px;
  vertical-align: top;
}

.drop-preview {
  position: absolute;
  pointer-events: none;
  z-index: 1;
  box-sizing: border-box;
  background: rgba(59, 130, 246, 0.08);
  border: 2px solid #3b82f6;
  border-radius: 4px;
}

/* 已放置的课程卡片 */
.placed {
  width: calc(100% - 8px);
  height: calc(100% - 8px);
  margin: 4px;
  box-sizing: border-box;
  border: 1px solid #94a3b8;
  background: #e2e8f0;
  border-radius: 10px;
  padding: 8px 10px;
  font-size: 12px;
  text-align: left;
  cursor: grab;
  box-shadow: 0 2px 8px rgba(14, 165, 233, 0.1);
  transition: transform 0.2s, box-shadow 0.2s;
}

.placed:hover {
  transform: translateY(-1px);
  box-shadow: 0 4px 12px rgba(14, 165, 233, 0.15);
}

.drop-cell.multiple-cards > .placed {
  height: auto;
}

.placed.overlap-part,
.placed.overlap-part:hover {
  height: auto;
  border-color: #f87171;
  background: #fef2f2;
}

.placed.overlap-part .placed-name,
.placed.overlap-part .placed-meta {
  color: #b91c1c;
}

.placed-name {
  font-weight: 700;
  margin-bottom: 6px;
  color: #0369a1;
  font-size: 13px;
}

.placed-meta {
  color: #0c4a6e;
  font-size: 12px;
  line-height: 1.4;
  margin-bottom: 4px;
}

.course-card.partial-weeks-card,
.placed.partial-weeks-card:not(.overlap-part) {
  background: var(--app-partial-weeks-bg);
  border-color: var(--app-partial-weeks-border);
}

.course-card.partial-weeks-card:hover,
.placed.partial-weeks-card:not(.overlap-part):hover {
  background: var(--app-partial-weeks-hover);
}

.course-card.partial-weeks-card .name,
.course-card.partial-weeks-card .meta,
.placed.partial-weeks-card:not(.overlap-part) .placed-name,
.placed.partial-weeks-card:not(.overlap-part) .placed-meta {
  color: var(--app-partial-weeks-text);
}

.course-weeks { overflow-wrap: anywhere; }

.imported-course-changes { padding-left: 22px; line-height: 1.8; max-height: 55vh; overflow-y: auto; }
.imported-course-changes li + li { margin-top: 12px; }
.placed.imported-professional-card, .course-card.imported-professional-card { outline: 2px solid var(--el-color-success-light-5); outline-offset: -2px; }
.placed.public-course-card[draggable='true']:not(.overlap-part) { cursor: grab; }
.course-card.public-course-card,
.placed.public-course-card:not(.overlap-part),
.placed.public-course-card.partial-weeks-card:not(.overlap-part) {
  background: var(--el-color-success-light-9);
  border-color: var(--el-color-success-light-5);
  cursor: default;
}
.placed.public-course-card:not(.overlap-part):hover,
.placed.public-course-card.partial-weeks-card:not(.overlap-part):hover { background: var(--el-color-success-light-8); }
.placed.public-course-card:not(.overlap-part) .placed-name,
.placed.public-course-card:not(.overlap-part) .placed-meta,
.placed.public-course-card.partial-weeks-card:not(.overlap-part) .placed-name,
.placed.public-course-card.partial-weeks-card:not(.overlap-part) .placed-meta { color: var(--el-color-success-dark-2); }

.placed-lock {
  margin-top: 6px;
}

/* 冲突指示器呼吸灯效果 */
.conflict, .forbid {
  animation: pulse-conflict 2s infinite;
  border-color: #fecaca !important;
  background: #fef2f2 !important;
}

@keyframes pulse-conflict {
  0% { box-shadow: 0 0 0 0 rgba(239, 68, 68, 0.4); }
  70% { box-shadow: 0 0 0 6px rgba(239, 68, 68, 0); }
  100% { box-shadow: 0 0 0 0 rgba(239, 68, 68, 0); }
}

.diagnosis-collapse {
  margin-top: 16px;
  border-radius: 12px;
  border: 1px solid #e2e8f0;
  background: rgba(255, 255, 255, 0.9);
  box-shadow: 0 4px 12px rgba(15, 23, 42, 0.02);
  overflow: hidden;
}
.diagnosis-collapse :deep(.el-collapse) { border: none; }
.diagnosis-collapse :deep(.el-collapse-item) { border: none; }
.diagnosis-collapse :deep(.el-collapse-item__header) {
  height: 52px;
  padding: 0 20px;
  border: none;
  background: #f8fafc;
  color: #1e293b;
  font-size: 14px;
  font-weight: 700;
}
.diagnosis-collapse :deep(.el-collapse-item__wrap) { border: none; background: #fff; }
.diagnosis-collapse :deep(.el-collapse-item__content) { padding: 0; }
.diagnosis-panel { border-top: 1px solid #f1f5f9; background: #fff; padding: 16px 20px; }
.requirements-report { margin-bottom: 16px; padding-bottom: 16px; border-bottom: 1px solid var(--app-border); color: var(--app-text-regular); font-size: 13px; line-height: 1.7; }
.requirements-report-heading { display: flex; align-items: center; justify-content: space-between; gap: 16px; }
.requirements-report-heading h3 { margin: 0; color: var(--app-text-main); font-size: 14px; }
.requirements-report-meta { margin: 8px 0; color: var(--app-text-secondary); }
.requirements-report-entries { margin: 12px 0; padding-left: 20px; }
.requirements-report-entries p { margin: 6px 0; }
.requirements-report-entries summary { cursor: pointer; color: var(--el-color-primary); }
.logs { margin: 0; padding-left: 20px; }
.logs li { font-size: 13px; margin-bottom: 6px; color: #475569; }
.bottom-actions { margin-top: 16px; display: flex; justify-content: flex-end; gap: 12px; }

/* 排课设置弹窗 */
.setting-section {
  margin-bottom: 16px;
  padding: 16px;
  border: 1px solid #e2e8f0;
  border-radius: 12px;
  background: #f8fafc;
}

.setting-title {
  margin-bottom: 12px;
  font-size: 14px;
  font-weight: 700;
  color: #1e293b;
}

.setting-row { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; }
.setting-column { display: flex; flex-direction: column; gap: 12px; }
.week-count { font-size: 12px; color: #64748b; }
.constraint-group { display: flex; flex-wrap: wrap; gap: 12px; }
.priority-setting-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 20px; margin-top: 16px; padding-top: 12px; border-top: 1px solid #e2e8f0; }
.priority-setting-row > span { font-size: 13px; color: var(--app-text-secondary); }
.priority-setting-row :deep(.el-radio-group) { display: flex; flex-wrap: wrap; gap: 0 24px; }
.priority-setting-row :deep(.el-radio) { margin-right: 0; }
.priority-setting-hint { margin: 4px 0 0; font-size: 12px; line-height: 1.7; color: var(--app-text-secondary); }
.setting-footer { display: flex; justify-content: flex-end; gap: 12px; }

:deep(.schedule-settings-dialog) {
  border-radius: 16px;
  background: rgba(255, 255, 255, 0.98);
  box-shadow: 0 20px 40px rgba(15, 23, 42, 0.1);
  border: 1px solid rgba(226, 232, 240, 0.8);
}
:deep(.schedule-settings-dialog .el-dialog__header) {
  padding: 20px 24px;
  margin: 0;
  border-bottom: 1px solid #f1f5f9;
}
:deep(.schedule-settings-dialog .el-dialog__title) {
  font-weight: 700;
  font-size: 18px;
  color: #0f172a;
}
:deep(.schedule-settings-dialog .el-dialog__body) {
  padding: 24px;
}

@media (max-width: 1024px) {
  .panel { grid-template-columns: 1fr; }
  .left { height: 320px; }
}

/* ================= 排课等待层 (UI-UX Pro Max) ================= */
.scheduling-overlay {
  position: fixed;
  inset: 0;
  z-index: 999;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(248, 250, 252, 0.4);
  backdrop-filter: blur(16px);
  border-radius: 16px;
}

.scheduling-card {
  width: min(420px, calc(100vw - 32px));
  max-height: calc(100dvh - 32px);
  overflow-y: auto;
  background: #ffffff;
  border-radius: 24px;
  padding: 40px;
  box-shadow: 0 24px 60px rgba(15, 23, 42, 0.08);
  border: 1px solid #e2e8f0;
  display: flex;
  flex-direction: column;
  align-items: center;
  text-align: center;
}

.scheduling-icon {
  width: 80px;
  height: 80px;
  position: relative;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-bottom: 24px;
}

.icon-running {
  position: relative;
  width: 100%;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.pulse-ring {
  position: absolute;
  inset: 0;
  border-radius: 50%;
  border: 2px solid #3b82f6;
  opacity: 0;
}

.ring-outer {
  animation: pulse-out 2s cubic-bezier(0.16, 1, 0.3, 1) infinite;
}

.ring-inner {
  animation: pulse-out 2s cubic-bezier(0.16, 1, 0.3, 1) infinite;
  animation-delay: 1s;
}

.pulse-core {
  width: 40px;
  height: 40px;
  background: #eff6ff;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  z-index: 2;
  box-shadow: 0 0 20px rgba(59, 130, 246, 0.2);
}

@keyframes pulse-out {
  0% { transform: scale(0.5); opacity: 0.8; border-width: 2px; }
  100% { transform: scale(1.5); opacity: 0; border-width: 1px; }
}

.scheduling-title {
  margin: 0 0 24px;
  font-size: 20px;
  font-weight: 700;
  color: #0f172a;
}

.scheduling-progress {
  width: 100%;
  margin-bottom: 16px;
}

.progress-track {
  width: 100%;
  height: 8px;
  background: #f1f5f9;
  border-radius: 4px;
  overflow: hidden;
  margin-bottom: 8px;
  position: relative;
}

.progress-fill {
  height: 100%;
  background: linear-gradient(90deg, #3b82f6, #60a5fa);
  border-radius: 4px;
  transition: width 0.3s ease-out;
}

.progress-fill.is-done {
  background: linear-gradient(90deg, #10b981, #34d399);
}

.progress-meta {
  display: flex;
  justify-content: space-between;
  font-size: 13px;
  font-weight: 600;
  color: #64748b;
}

.scheduling-status-text {
  margin: 0 0 24px;
  font-size: 14px;
  color: #475569;
}

.scheduling-actions {
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 100%;
}

.sched-btn {
  width: 100%;
  height: 44px;
  border-radius: 12px;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  transition: all 0.2s;
  border: none;
}

.sched-btn-primary {
  background: #3b82f6;
  color: #fff;
}

.sched-btn-primary:hover {
  background: #2563eb;
  transform: translateY(-1px);
}

.sched-btn-ghost {
  background: #f1f5f9;
  color: #475569;
}

.sched-btn-ghost:hover:not(:disabled) {
  background: #e2e8f0;
  color: #0f172a;
}

.sched-btn:disabled {
  cursor: wait;
  opacity: 0.6;
}

.scheduling-overlay-enter-active,
.scheduling-overlay-leave-active {
  transition: opacity 0.4s ease, backdrop-filter 0.4s ease;
}

.scheduling-overlay-enter-from,
.scheduling-overlay-leave-to {
  opacity: 0;
  backdrop-filter: blur(0px);
}
</style>
