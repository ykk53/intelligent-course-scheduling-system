import { beforeEach, expect, it } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { useScheduleStore } from '../scheduleStore'

beforeEach(() => setActivePinia(createPinia()))
it('unites public headers and task classes without duplicates and drops stale semester headers', () => {
  const store = useScheduleStore()
  store.activateSemester('2030-2031-1')
  store.setCourses([{ id: 1, name: '任务课', teacher: '教师', classGroup: '共同班;任务独有班', duration: 32 }])
  store.publicClassNames = ['共同班', '公共独有班', '只有表头班']
  expect(store.classGroups).toEqual(['共同班', '任务独有班', '公共独有班', '只有表头班'])
  store.publicClassNames = []
  expect(store.classGroups).toEqual(['共同班', '任务独有班'])
  store.publicClassNames = ['旧表头班']
  store.activateSemester('2031-2032-1')
  expect(store.classGroups).toEqual([])
})
