import { describe, expect, it, vi } from 'vitest'
import { mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus from 'element-plus'
import ReportExport from '../ReportExport.vue'
import { useScheduleStore } from '@/stores/scheduleStore'

vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn() }) }))

describe('generated timetable', () => {
  it('omits the removed location field even when legacy values exist', () => {
    const pinia = createPinia()
    setActivePinia(pinia)
    const store = useScheduleStore()
    store.setCourses([{
      id: 1, name: '测试课程', teacher: '张老师', classGroup: '测试班',
      classGroups: ['测试班'], duration: 32, weeks: '1-16周', location: 'unknown',
    }])
    store.setWorkbenchPlacements([{
      id: 1, courseId: 1, className: '测试班', day: '周一', startUnit: 1, span: 2, roomName: '旧地点',
    }])
    store.saveWorkbenchPlacements()

    const wrapper = mount(ReportExport, { global: { plugins: [pinia, ElementPlus] } })

    expect(wrapper.text()).toContain('测试课程')
    expect(wrapper.text()).toContain('张老师')
    expect(wrapper.text()).not.toContain('unknown')
    expect(wrapper.text()).not.toContain('旧地点')
  })
})
