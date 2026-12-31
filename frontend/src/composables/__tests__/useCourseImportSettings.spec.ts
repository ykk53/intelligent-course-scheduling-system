import { beforeEach, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { effectScope, ref } from 'vue'
import { useAuthStore } from '@/stores/auth'
import { useCourseImportSettings } from '../useCourseImportSettings'

beforeEach(() => { localStorage.clear(); setActivePinia(createPinia()) })

it('defaults on, remembers explicit off across pages, and isolates accounts and semesters', () => {
  const auth = useAuthStore(); auth.setSession('admin', ['ADMIN'])
  const semester = ref('2026-2027-2')
  const scope = effectScope()
  const settings = scope.run(() => useCourseImportSettings(semester))!
  expect(settings.excludeInternationalStudents.value).toBe(true)
  expect(settings.autoFillCampusByGrade.value).toBe(true)
  expect(settings.campusGrade.value).toBe('26')
  settings.excludeInternationalStudents.value = false
  settings.autoFillCampusByGrade.value = false
  settings.campusGrade.value = '27'
  scope.stop()
  const second = effectScope()
  second.run(() => {
    const restored = useCourseImportSettings(semester)
    expect(restored.excludeInternationalStudents.value).toBe(false)
    expect(restored.autoFillCampusByGrade.value).toBe(false)
    expect(restored.campusGrade.value).toBe('27')
    semester.value = '2026-2027-1'
    expect(restored.excludeInternationalStudents.value).toBe(true)
    expect(restored.autoFillCampusByGrade.value).toBe(true)
    expect(restored.campusGrade.value).toBe('26')
    semester.value = '2026-2027-2'
    expect(restored.excludeInternationalStudents.value).toBe(false)
    expect(restored.autoFillCampusByGrade.value).toBe(false)
    expect(restored.campusGrade.value).toBe('27')
    auth.setSession('another', ['ADMIN'])
    expect(restored.excludeInternationalStudents.value).toBe(true)
    expect(restored.autoFillCampusByGrade.value).toBe(true)
    expect(restored.campusGrade.value).toBe('26')
    auth.setSession('admin', ['ADMIN'])
    expect(restored.excludeInternationalStudents.value).toBe(false)
    expect(restored.autoFillCampusByGrade.value).toBe(false)
    expect(restored.campusGrade.value).toBe('27')
  })
  second.stop()
})

it('treats corrupt or nonboolean stored values as enabled', () => {
  useAuthStore().setSession('admin', ['ADMIN'])
  for (const value of ['bad-json', '{"excludeInternationalStudents":"false","autoFillCampusByGrade":"false"}', 'null']) {
    localStorage.setItem('course-import-settings:admin:term', value)
    const scope = effectScope()
    scope.run(() => {
      const settings = useCourseImportSettings('term')
      expect(settings.excludeInternationalStudents.value).toBe(true)
      expect(settings.autoFillCampusByGrade.value).toBe(true)
      expect(settings.campusGrade.value).toBe('26')
    })
    scope.stop()
  }
})

it('restores legacy exclusion memory and persists the two switches independently', () => {
  useAuthStore().setSession('admin', ['ADMIN'])
  const key = 'course-import-settings:admin:term'
  localStorage.setItem(key, JSON.stringify({ excludeInternationalStudents: false }))
  const scope = effectScope()
  scope.run(() => {
    const settings = useCourseImportSettings('term')
    expect(settings.excludeInternationalStudents.value).toBe(false)
    expect(settings.autoFillCampusByGrade.value).toBe(true)
    expect(settings.campusGrade.value).toBe('26')
    settings.autoFillCampusByGrade.value = false
    expect(JSON.parse(localStorage.getItem(key)!)).toEqual({ excludeInternationalStudents: false, autoFillCampusByGrade: false, campusGrade: '26' })
    settings.excludeInternationalStudents.value = true
    expect(JSON.parse(localStorage.getItem(key)!)).toEqual({ excludeInternationalStudents: true, autoFillCampusByGrade: false, campusGrade: '26' })
  })
  scope.stop()
})

it('restores a saved campus grade and ignores invalid stored grades', () => {
  useAuthStore().setSession('admin', ['ADMIN'])
  const key = 'course-import-settings:admin:term'
  for (const stored of ['27', '2027', '', '2', 'abc', 27, null]) {
    localStorage.setItem(key, JSON.stringify({ campusGrade: stored }))
    const scope = effectScope()
    scope.run(() => {
      const settings = useCourseImportSettings('term')
      expect(settings.campusGrade.value).toBe(stored === '27' ? '27' : '26')
    })
    scope.stop()
  }
  const scope = effectScope()
  scope.run(() => {
    const settings = useCourseImportSettings('term')
    settings.campusGrade.value = '25'
    expect(JSON.parse(localStorage.getItem(key)!).campusGrade).toBe('25')
  })
  scope.stop()
})
