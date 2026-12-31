import { afterEach, expect, it, vi } from 'vitest'
import { http } from '@/api/http'
import { importPublicCourses, setImportedCourseLock } from '../publicCourse.service'

afterEach(() => vi.restoreAllMocks())
it('sends explicit expected and requested lock states through the authenticated HTTP client', async () => {
  const response = { code: 4002, message: '锁定状态已变化', data: null }
  const post = vi.spyOn(http, 'post').mockResolvedValue(response)
  expect(await setImportedCourseLock('term', 7, true, false)).toEqual(response)
  expect(post).toHaveBeenCalledWith('/public-courses/lock', { semester: 'term', courseId: 7, expectedLocked: true, locked: false })
})
it('sends the default and explicit off as multipart parameters through the shared HTTP client', async () => {
  const post = vi.spyOn(http, 'post').mockResolvedValue({ code: 0, message: 'success', data: null })
  const file = new File(['data'], 'public.xls')
  await importPublicCourses(file, 'term')
  await importPublicCourses(file, 'term', false)
  expect(post).toHaveBeenCalledTimes(2)
  for (const [index, expected] of ['true', 'false'].entries()) {
    const [url, body] = post.mock.calls[index]!
    expect(url).toBe('/public-courses/import')
    expect(body).toBeInstanceOf(FormData)
    expect((body as FormData).get('excludeInternationalStudents')).toBe(expected)
    expect((body as FormData).get('semester')).toBe('term')
    expect((body as FormData).get('file')).toBe(file)
  }
})
