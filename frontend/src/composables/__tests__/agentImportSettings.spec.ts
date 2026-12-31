import { beforeEach, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'
import { http } from '@/api/http'
import { operationApi } from '@/api/services/operation.service'

beforeEach(() => {
  localStorage.clear()
  setActivePinia(createPinia())
  useAuthStore().setSession('admin', ['ADMIN'])
  vi.restoreAllMocks()
})

it('uses the current semester settings for task and public uploads, not proposal fields', async () => {
  const post = vi.spyOn(http, 'post').mockResolvedValue({ code: 0, data: {} })
  const file = new File(['x'], 'test.xlsx')
  const semester = '2026-2027-2'
  localStorage.setItem('course-import-settings:admin:' + semester,
    JSON.stringify({ excludeInternationalStudents: false, autoFillCampusByGrade: false, campusGrade: '27' }))
  for (const action of ['IMPORT', 'PUBLIC_IMPORT']) {
    await operationApi.preview(semester, 'test', action, { excludeInternationalStudents: 'true' }, file)
    const data = post.mock.calls[post.mock.calls.length - 1]![1] as FormData
    expect(data.get('excludeInternationalStudents')).toBe('false')
    expect(data.get('autoFillCampusByGrade')).toBe(action === 'IMPORT' ? 'false' : null)
    expect(data.get('campusGrade')).toBe(action === 'IMPORT' ? '27' : null)
  }
  await operationApi.preview('2026-2027-1', 'test', 'IMPORT', {}, file)
  const data = post.mock.calls[post.mock.calls.length - 1]![1] as FormData
  expect(data.get('excludeInternationalStudents')).toBe('true')
  expect(data.get('autoFillCampusByGrade')).toBe('true')
  expect(data.get('campusGrade')).toBe('26')
})
