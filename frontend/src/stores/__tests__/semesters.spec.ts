import { beforeEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useSemesterStore } from '../semesters'
import { useScheduleStore } from '../scheduleStore'
import * as api from '@/api/services/semester.service'
import { semesterFixture } from '../../../e2e/semester-fixture'

vi.mock('@/api/services/semester.service', () => ({ listSemesters: vi.fn(), createSemester: vi.fn(), setCurrentSemester: vi.fn(), setSemesterVisibility: vi.fn(), deleteSemester: vi.fn() }))
beforeEach(() => { localStorage.clear(); setActivePinia(createPinia()); vi.resetAllMocks() })
const ok = () => ({ code: 0, message: 'success', data: semesterFixture() })
it('loads a server default and replaces a deleted local selection', async () => {
  localStorage.setItem('schedule-semester-selection', 'deleted')
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load()
  expect(store.selectedCode).toBe('2025-2026-2'); expect(useScheduleStore().semesterCode).toBe(store.selectedCode)
})
it('clears every business state when switching semesters', async () => {
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load()
  const schedule = useScheduleStore()
  schedule.courses = [{ id: 9, name: '旧学期', teacher: '', classGroup: '同名班', duration: 32 }]
  schedule.workbenchDirty = true; schedule.appliedDraft = { slot: 1, version: 2, name: '旧方案' }
  schedule.workbenchParticipationIds = [9]; schedule.workflow.importDone = true
  await store.select('2025-2026-1')
  expect(schedule.courses).toEqual([]); expect(schedule.appliedDraft).toBeNull()
  expect(schedule.workbenchParticipationIds).toEqual([]); expect(schedule.workbenchDirty).toBe(false)
  expect(schedule.workflow).toEqual({ importDone: false, scheduleDone: false })
})
it('cancels selection before changing storage, data or selected semester', async () => {
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load(); store.setSwitchGuard(async () => false)
  expect(await store.select('2025-2026-1')).toBe(false)
  expect(store.selectedCode).toBe('2025-2026-2'); expect(localStorage.getItem('schedule-semester-selection')).toBe('2025-2026-2')
})
it('refreshes current selection and list atomically from mutation response', async () => {
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load()
  const result = ok(); result.data.currentSemesterCode = '2025-2026-1'; result.data.version = 1
  result.data.semesters.forEach(s => { s.needsSchedule = s.code === result.data.currentSemesterCode })
  vi.mocked(api.setCurrentSemester).mockResolvedValue(result)
  await store.setCurrent(2)
  expect(store.currentCode).toBe('2025-2026-1'); expect(store.selectedCode).toBe(store.currentCode)
  expect(api.setCurrentSemester).toHaveBeenCalledWith(2, 0)
})
it('retains state on a stale version or network failure', async () => {
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load()
  vi.mocked(api.deleteSemester).mockResolvedValue({ ...ok(), code: 4002, message: '版本已变化' })
  await expect(store.remove(1)).rejects.toThrow('版本已变化')
  expect(store.records).toHaveLength(3); expect(store.saving).toBe(false)
  vi.mocked(api.listSemesters).mockRejectedValue(new Error('网络错误'))
  await expect(store.load()).rejects.toThrow('网络错误'); expect(store.error).toBe('网络错误')
})
it('hidden selected history falls back to the current semester', async () => {
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load(); await store.select('2025-2026-1')
  const result = ok(); result.data.semesters[1]!.hidden = true
  vi.mocked(api.setSemesterVisibility).mockResolvedValue(result)
  await store.setVisibility(2, true)
  expect(store.selectedCode).toBe('2025-2026-2'); expect(store.visible).toHaveLength(2)
})

it('an older in-flight list cannot overwrite a newer mutation snapshot', async () => {
  let resolve: (response: ReturnType<typeof ok>) => void = () => undefined
  vi.mocked(api.listSemesters).mockReturnValue(new Promise(done => { resolve = done }))
  const store = useSemesterStore(); const pending = store.load()
  const newer = ok(); newer.data.version = 4; newer.data.semesters[1]!.hidden = true
  vi.mocked(api.setSemesterVisibility).mockResolvedValue(newer)
  await store.setVisibility(2, true)
  resolve(ok()); await pending
  expect(store.version).toBe(4); expect(store.visible).toHaveLength(2)
})

it('explicitly setting current selects it even while browsing another history semester', async () => {
  vi.mocked(api.listSemesters).mockResolvedValue(ok())
  const store = useSemesterStore(); await store.load(); await store.select('2024-2025-2')
  const response = ok(); response.data.currentSemesterCode = '2025-2026-1'
  response.data.semesters.forEach(s => { s.needsSchedule = s.code === response.data.currentSemesterCode })
  response.data.version = 1
  vi.mocked(api.setCurrentSemester).mockResolvedValue(response)
  await store.setCurrent(2)
  expect(store.selectedCode).toBe('2025-2026-1')
})
