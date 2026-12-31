import { afterEach, describe, expect, it, vi } from 'vitest'
import { http } from '@/api/http'
import { getAllCourses } from '../course.service'
import type { Course } from '@/types/domain'

function records(start: number, count: number): Course[] {
  return Array.from({ length: count }, (_, i) => ({ id: start + i, name: `课程${start + i}`, teacher: '', classGroup: '甲班', duration: 32 }))
}
function response(rows: Course[], total: number, page = 1, pageSize = 1000) {
  return { code: 0, message: 'success', data: { records: rows, total, page, pageSize } }
}
afterEach(() => vi.restoreAllMocks())

describe('complete semester course loading', () => {
  it('loads every page using the requested semester before returning any course list', async () => {
    const first = records(1, 1000), last = records(1001, 5)
    const read = vi.spyOn(http, 'get').mockResolvedValueOnce(response(first, 1005)).mockResolvedValueOnce(response(last, 1005, 2))
      .mockResolvedValueOnce(response(first, 1005))
    expect(await getAllCourses('2027-2028-1')).toEqual([...first, ...last])
    expect(read).toHaveBeenNthCalledWith(2, '/courses', { query: { semester: '2027-2028-1', page: 2, pageSize: 1000 }, cache: 'no-store' })
  })
  it('rejects a same-count reimport between pages instead of mixing old and new IDs', async () => {
    vi.spyOn(http, 'get').mockResolvedValueOnce(response(records(1, 1000), 1001))
      .mockResolvedValueOnce(response(records(2001, 1), 1001, 2))
      .mockResolvedValueOnce(response(records(1002, 1000), 1001))
    await expect(getAllCourses('semester')).rejects.toThrow('课程名单在加载期间发生变化')
  })
  it('accepts a complete empty semester', async () => {
    vi.spyOn(http, 'get').mockResolvedValue(response([], 0))
    expect(await getAllCourses('empty')).toEqual([])
  })
  it('rejects courses explicitly belonging to another semester', async () => {
    vi.spyOn(http, 'get').mockResolvedValue(response([{ ...records(1, 1)[0]!, semesterCode: 'other' }], 1))
    await expect(getAllCourses('current')).rejects.toThrow('课程名单与所选学期不一致')
  })
  it('rejects a missing semester before requesting a cross-semester course list', async () => {
    const read = vi.spyOn(http, 'get')
    await expect(getAllCourses(' ')).rejects.toThrow('请选择学期')
    expect(read).not.toHaveBeenCalled()
  })
  for (const failure of ['business', 'missing-page', 'duplicate', 'total-change', 'wrong-page'] as const) {
    it(`rejects ${failure} on a later page instead of publishing the first thousand`, async () => {
      const read = vi.spyOn(http, 'get').mockResolvedValueOnce(response(records(1, 1000), 1001))
      if (failure === 'business') read.mockResolvedValueOnce({ code: 5000, message: '课程读取失败', data: null })
      else if (failure === 'missing-page') read.mockResolvedValueOnce(response([], 1001, 2))
      else if (failure === 'duplicate') read.mockResolvedValueOnce(response(records(1, 1), 1001, 2))
      else if (failure === 'total-change') read.mockResolvedValueOnce(response(records(1001, 2), 1002, 2))
      else read.mockResolvedValueOnce(response(records(1001, 1), 1001, 1))
      await expect(getAllCourses('semester')).rejects.toThrow(/课程/)
    })
  }
})
