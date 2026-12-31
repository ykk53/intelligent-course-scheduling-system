import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import * as api from '@/api/services/semester.service'
import type { ApiResponse } from '@/api/types'
import type { CreateSemester, Semester, SemesterSettings } from '@/types/semesters'
import { useScheduleStore } from './scheduleStore'
import { formatSemesterName } from '@/utils/semesterName'

export const SEMESTER_STORAGE_KEY = 'schedule-semester-selection'
export const useSemesterStore = defineStore('semesters', () => {
  const records = ref<Semester[]>([])
  const currentCode = ref('')
  const selectedCode = ref(localStorage.getItem(SEMESTER_STORAGE_KEY) || '')
  const version = ref(0)
  const loaded = ref(false)
  const loading = ref(false)
  const saving = ref(false)
  const error = ref('')
  const visible = computed(() => records.value.filter(s => !s.hidden))
  const selected = computed(() => records.value.find(s => s.code === selectedCode.value))
  let switchGuard: (() => Promise<boolean>) | undefined
  let switchPending = false
  let loadPromise: Promise<void> | undefined
  function setSwitchGuard(guard?: () => Promise<boolean>) { switchGuard = guard }
  async function select(code: string) {
    if (code === selectedCode.value) return true
    if (switchPending || !visible.value.some(s => s.code === code)) return false
    switchPending = true
    try {
      if (switchGuard && !await switchGuard()) return false
      selectedCode.value = code
      localStorage.setItem(SEMESTER_STORAGE_KEY, code)
      useScheduleStore().activateSemester(code)
      window.dispatchEvent(new CustomEvent('schedule-semester-change', { detail: { semester: code } }))
      return true
    } finally { switchPending = false }
  }
  async function apply(response: ApiResponse<SemesterSettings>) {
    if (response.code !== 0 || !response.data || !Array.isArray(response.data.semesters))
      throw new Error(response.message || '学期设置加载失败')
    if (loaded.value && response.data.version < version.value) return
    const previousCurrent = currentCode.value
    const data = response.data
    records.value = data.semesters.map(item => ({ ...item, name: formatSemesterName(item.code, item.name) }))
      .sort((left, right) => right.code.localeCompare(left.code, 'en', { numeric: true }))
    version.value = data.version
    currentCode.value = data.currentSemesterCode || ''
    const valid = visible.value.some(s => s.code === selectedCode.value)
    const next = !valid || (previousCurrent && previousCurrent !== currentCode.value && selectedCode.value === previousCurrent)
      ? currentCode.value || visible.value[0]?.code || '' : selectedCode.value
    if (next) await select(next)
    else if (!visible.value.length) {
      selectedCode.value = ''; localStorage.removeItem(SEMESTER_STORAGE_KEY); useScheduleStore().activateSemester('')
    }
    // Existing localStorage selections also need a bound, empty schedule context on bootstrap.
    useScheduleStore().activateSemester(selectedCode.value)
    loaded.value = true
    error.value = ''
  }
  function load() {
    if (loadPromise) return loadPromise
    loading.value = true
    loadPromise = api.listSemesters().then(apply).catch(e => {
      error.value = e instanceof Error ? e.message : '学期设置加载失败'; throw e
    }).finally(() => { loading.value = false; loadPromise = undefined })
    return loadPromise
  }
  async function mutate(request: () => Promise<ApiResponse<SemesterSettings>>) {
    if (saving.value) return
    saving.value = true
    try {
      await apply(await request())
      // Other same-origin tabs refresh server state, rather than trusting message payloads.
      localStorage.setItem('schedule-semesters-updated', `${Date.now()}:${version.value}`)
    } finally { saving.value = false }
  }
  const create = (payload: CreateSemester) => mutate(() => api.createSemester(payload, version.value))
  async function setCurrent(id: number) {
    if (saving.value) return
    await mutate(() => api.setCurrentSemester(id, version.value))
    if (currentCode.value) await select(currentCode.value)
  }
  const setVisibility = (id: number, hidden: boolean) => mutate(() => api.setSemesterVisibility(id, hidden, version.value))
  const remove = (id: number) => mutate(() => api.deleteSemester(id, version.value))
  return { records, currentCode, selectedCode, version, loaded, loading, saving, error, visible, selected,
    load, select, create, setCurrent, setVisibility, remove, setSwitchGuard }
})
