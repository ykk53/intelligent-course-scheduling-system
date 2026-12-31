import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { TIME_SLOTS } from '@/constants/schedule'

export const useScheduleStore = defineStore('schedule', () => {
  const semesterCode = ref('')
  const semesterBusy = ref(false)
  const courses = ref([])
  const publicClassNames = ref([])
  const resources = ref({
    timeSlots: [...TIME_SLOTS],
  })
  const scheduleGrid = ref([])
  const engineStatus = ref('idle')
  const conflictLogs = ref([])
  const workbenchPlacements = ref([])
  const savedPlacements = ref([])
  const workbenchRules = ref(null)
  const savedRules = ref(null)
  const workbenchSourceTaskId = ref('')
  const savedSourceTaskId = ref('')
  const workbenchDirty = ref(false)
  const appliedDraft = ref(null)
  const workbenchParticipationIds = ref([])
  const workbenchDraftBindings = ref(null)
  const workflow = ref({
    importDone: false,
    scheduleDone: false,
  })

  const calendarEvents = computed(() => {
    return scheduleGrid.value.map((item) => {
      const course = courses.value.find((courseItem) => courseItem.id === item.courseId)

      return {
        id: item.courseId,
        title: `${course?.name || '未知课程'} / ${course?.teacher || ''}`,
        slotId: item.timeSlotId,
      }
    })
  })

  const unscheduledCourses = computed(() => {
    const scheduledSet = new Set(scheduleGrid.value.map((item) => item.courseId))
    return courses.value.filter((course) => !scheduledSet.has(course.id))
  })

  const dashboardStats = computed(() => {
    const teachers = new Set(courses.value.map((course) => course.teacher))
    const progress = courses.value.length === 0 ? 0 : Math.round((scheduleGrid.value.length / courses.value.length) * 100)

    return {
      teacherCount: teachers.size,
      courseCount: courses.value.length,
      progress,
    }
  })

  const classGroups = computed(() => {
    const fromCourses = courses.value
      .flatMap((course) => {
        if (Array.isArray(course.classGroups) && course.classGroups.length > 0) {
          return course.classGroups
        }
        return String(course.classGroup || '').split(';')
      })
      .map((className) => className.trim())
      .filter(Boolean)

    return Array.from(new Set([...fromCourses, ...publicClassNames.value]))
  })

  function activateSemester(code) {
    if (semesterCode.value === code) return
    semesterCode.value = code
    courses.value = []; scheduleGrid.value = []
    publicClassNames.value = []
    engineStatus.value = 'idle'; conflictLogs.value = []
    workbenchPlacements.value = []; savedPlacements.value = []
    workbenchRules.value = null; savedRules.value = null
    workbenchSourceTaskId.value = ''; savedSourceTaskId.value = ''
    workbenchDirty.value = false; appliedDraft.value = null
    workbenchParticipationIds.value = []; workbenchDraftBindings.value = null
    workflow.value = { importDone: false, scheduleDone: false }
  }

  function setImportedCourses(importedCourses) {
    publicClassNames.value = []
    workbenchParticipationIds.value = []
    workbenchDraftBindings.value = null
    appliedDraft.value = null
    workbenchDirty.value = false
    courses.value = importedCourses
    workflow.value.importDone = true
    workflow.value.scheduleDone = false
    workbenchRules.value = null
    savedRules.value = null
    workbenchSourceTaskId.value = ''
    savedSourceTaskId.value = ''
    workbenchPlacements.value = []
    savedPlacements.value = []
  }

  function setCourses(nextCourses) {
    courses.value = nextCourses
  }

  function appendConflictLog(message) {
    conflictLogs.value.unshift(`[${new Date().toLocaleTimeString()}] ${message}`)
  }

  function startAIEngine() {
    if (engineStatus.value === 'running') return Promise.resolve()

    engineStatus.value = 'running'
    conflictLogs.value = []

    return new Promise((resolve) => {
      let index = 0
      const timer = setInterval(() => {
        if (index >= courses.value.length) {
          clearInterval(timer)
          engineStatus.value = 'completed'
          resolve()
          return
        }

        const currentCourse = courses.value[index]
        const slot = resources.value.timeSlots[index % resources.value.timeSlots.length]

        scheduleGrid.value = [
          ...scheduleGrid.value.filter((item) => item.courseId !== currentCourse.id),
          {
            courseId: currentCourse.id,
            timeSlotId: slot.id,
          },
        ]

        if ((index + 1) % 2 === 0) {
          appendConflictLog(`AI 引擎正在评估第 ${index + 1} 门课程约束条件`) 
        }

        index += 1
      }, 250)
    })
  }

  function clearSchedule() {
    scheduleGrid.value = []
    engineStatus.value = 'idle'
  }

  function moveCourse(courseId, newTimeSlotId) {
    const course = courses.value.find((item) => item.id === courseId)
    if (!course) return false

    const conflict = scheduleGrid.value.find((item) => {
      if (item.courseId === courseId) return false
      if (item.timeSlotId !== newTimeSlotId) return false

      const placedCourse = courses.value.find((courseItem) => courseItem.id === item.courseId)
      return placedCourse?.teacher === course.teacher
    })

    if (conflict) {
      appendConflictLog(`冲突：${course.teacher} 在 ${newTimeSlotId} 已有课程`)
      return false
    }

    const next = scheduleGrid.value.filter((item) => item.courseId !== courseId)
    next.push({
      courseId,
      timeSlotId: newTimeSlotId,
    })
    scheduleGrid.value = next
    return true
  }

  function hasWorkbenchChanges(nextPlacements) {
    return appliedDraft.value !== null || JSON.stringify(nextPlacements) !== JSON.stringify(savedPlacements.value)
      || JSON.stringify(workbenchRules.value) !== JSON.stringify(savedRules.value)
  }

  function setWorkbenchPlacements(placements) {
    workbenchPlacements.value = placements
    workbenchDirty.value = hasWorkbenchChanges(placements)
  }

  function clearWorkbenchPlacements() {
    const retainedIds = new Set(courses.value.filter(course => course.taskScheduled || (course.publicCourse || course.importedCourse) && (course.importPositionLocked ?? !!course.publicCourse)).map(course => course.id))
    workbenchPlacements.value = workbenchPlacements.value.filter(item => retainedIds.has(item.courseId))
    workbenchDirty.value = hasWorkbenchChanges(workbenchPlacements.value)
    workflow.value.scheduleDone = false
  }

  function setWorkbenchRules(rules, sourceTaskId = '') {
    workbenchRules.value = JSON.parse(JSON.stringify(rules))
    workbenchSourceTaskId.value = sourceTaskId
  }

  function saveWorkbenchPlacements() {
    workbenchParticipationIds.value = []
    workbenchDraftBindings.value = null
    appliedDraft.value = null
    savedRules.value = workbenchRules.value ? JSON.parse(JSON.stringify(workbenchRules.value)) : null
    savedSourceTaskId.value = workbenchSourceTaskId.value
    savedPlacements.value = JSON.parse(JSON.stringify(workbenchPlacements.value))
    workbenchDirty.value = false
    workflow.value.scheduleDone = savedPlacements.value.length > 0
  }

  function setImportDone(done = true) {
    workflow.value.importDone = done
    if (!done) {
      workflow.value.scheduleDone = false
    }
  }

  function setScheduleDone(done = true) {
    workflow.value.scheduleDone = done
  }

  return {
    semesterCode, semesterBusy, activateSemester,
    courses,
    publicClassNames,
    resources,
    scheduleGrid,
    engineStatus,
    conflictLogs,
    workbenchPlacements,
    savedPlacements,
    workbenchRules,
    savedRules,
    workbenchSourceTaskId,
    savedSourceTaskId,
    setWorkbenchRules,
    workbenchDirty,
    appliedDraft,
    workbenchParticipationIds,
    workbenchDraftBindings,
    workflow,
    calendarEvents,
    unscheduledCourses,
    dashboardStats,
    classGroups,
    setImportedCourses,
    setCourses,
    startAIEngine,
    moveCourse,
    clearSchedule,
    setWorkbenchPlacements,
    clearWorkbenchPlacements,
    saveWorkbenchPlacements,
    setImportDone,
    setScheduleDone,
  }
})
