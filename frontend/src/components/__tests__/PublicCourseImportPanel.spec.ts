import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElMessageBox } from 'element-plus'
import PublicCourseImportPanel from '../PublicCourseImportPanel.vue'
import { useAuthStore } from '@/stores/auth'
import * as api from '@/api/services/publicCourse.service'
import type { PublicCourseImportStatus } from '@/api/services/publicCourse.service'

vi.mock('@/api/services/publicCourse.service', () => ({
  getPublicCourseImport: vi.fn(), importPublicCourses: vi.fn(), deletePublicCourseImport: vi.fn(),
}))
let wrapper: VueWrapper | undefined
beforeEach(() => { localStorage.clear(); vi.clearAllMocks(); setActivePinia(createPinia()) })
afterEach(() => { wrapper?.unmount(); wrapper = undefined; ElMessageBox.close(); vi.restoreAllMocks() })
it.each([
  ['admin', '2030-2031-1', undefined, true],
  ['admin', '2030-2031-1', false, false],
  ['another-admin', '2030-2031-1', undefined, true],
  ['admin', '2031-2032-1', undefined, true],
] as const)('passes the shared remembered filter for %s / %s', async (username, semester, stored, expected) => {
  useAuthStore().setSession(username, ['ADMIN'])
  localStorage.setItem('course-import-settings:admin:2030-2031-1', JSON.stringify({ excludeInternationalStudents: stored ?? false }))
  if (stored === undefined && username === 'admin' && semester === '2030-2031-1') localStorage.clear()
  vi.mocked(api.getPublicCourseImport).mockResolvedValue({ code: 0, message: 'success', data: null })
  vi.mocked(api.importPublicCourses).mockResolvedValue({ code: 0, message: 'success', data: {
    id: 1, fileName: 'public.xlsx', createdAt: '', courseCount: 1, classCount: 1, classNames: ['普通班'], occupiedUnits: 2,
  } })
  wrapper = mount(PublicCourseImportPanel, { props: { semester }, global: { plugins: [ElementPlus] } })
  await flushPromises()
  const input = wrapper.find('input[type=file]')
  const file = new File(['test workbook'], 'public.xlsx')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
  await flushPromises()
  const parse = wrapper.findAll('button').find(button => button.text() === '解析并校验公共课')!
  await parse.trigger('click')
  await flushPromises()
  expect(api.importPublicCourses).toHaveBeenCalledWith(file, semester, expected)
  expect(wrapper.emitted('changed')).toHaveLength(1)
})

const uploaded: PublicCourseImportStatus = {
  id: 2, fileName: '混合课表.xlsx', createdAt: '', courseCount: 1, classCount: 1, classNames: ['普通班'], occupiedUnits: 2,
  filteredEntries: [
    { courseName: '数字逻辑', sheetName: '总课表', cell: 'AD26' },
    { courseName: 'C++程序设计', sheetName: '总课表', cell: 'AH28' },
  ],
}
async function openPanel(status: PublicCourseImportStatus | null = null, role = 'ADMIN') {
  useAuthStore().setSession('admin', [role])
  vi.mocked(api.getPublicCourseImport).mockResolvedValue({ code: 0, message: 'success', data: status })
  wrapper = mount(PublicCourseImportPanel, { props: { semester: '2030-2031-1' }, global: { plugins: [ElementPlus] } })
  await flushPromises()
  return wrapper
}
async function uploadMixedFile() {
  const input = wrapper!.find('input[type=file]')
  const file = new File(['fixture'], '混合课表.xlsx')
  Object.defineProperty(input.element, 'files', { value: [file], configurable: true })
  await input.trigger('change')
  await flushPromises()
  await wrapper!.findAll('button').find(button => button.text() === '解析并校验公共课')!.trigger('click')
  await flushPromises()
}
it('explains name-only filtering and preserves the nonempty-schedule workflow', async () => {
  const panel = await openPanel()
  expect(panel.text()).toContain('请先导入当前学期的教学任务表')
  expect(panel.text()).toContain('教师、班级和时间不参与比对')
  expect(panel.text()).toContain('已有课表时也可导入，保留已保存位置')
  expect(panel.text()).not.toContain('先清空并保存')
})
it('shows the successful upload filtering count and source-cell details', async () => {
  await openPanel()
  vi.mocked(api.importPublicCourses).mockResolvedValue({ code: 0, message: 'success', data: uploaded })
  await uploadMixedFile()
  expect(wrapper!.text()).toContain('过滤了 2 条专业课内容')
  expect(wrapper!.find('details').text()).toContain('数字逻辑 · 总课表!AD26')
  expect(wrapper!.find('details').text()).toContain('C++程序设计 · 总课表!AH28')
  expect(wrapper!.emitted('changed')).toHaveLength(1)
})
it.each([undefined, null])('reloads an existing batch without inventing a filtering receipt: %s', async filteredEntries => {
  const panel = await openPanel({ ...uploaded, filteredEntries })
  expect(panel.text()).toContain('混合课表.xlsx')
  expect(panel.find('.filter-receipt').exists()).toBe(false)
  expect(panel.find('details').exists()).toBe(false)
})
it('shows a zero-filter receipt for a pure-public upload', async () => {
  const panel = await openPanel({ ...uploaded, filteredEntries: [] })
  expect(panel.text()).toContain('过滤了 0 条专业课内容')
  expect(panel.find('details').exists()).toBe(false)
})
it('keeps the upload available and emits no change when backend validation rejects it', async () => {
  await openPanel()
  vi.mocked(api.importPublicCourses).mockResolvedValue({ code: 4002, message: '请先导入当前学期的教学任务表', data: uploaded })
  await uploadMixedFile()
  expect(wrapper!.emitted('changed')).toBeUndefined()
  expect(wrapper!.find('input[type=file]').exists()).toBe(true)
  expect(wrapper!.find('.imported-file').exists()).toBe(false)
})
it('deletes only the selected batch after confirmation and returns to the upload state', async () => {
  await openPanel(uploaded)
  vi.mocked(api.deletePublicCourseImport).mockResolvedValue({ code: 0, message: 'success', data: null })
  await wrapper!.findAll('button').find(button => button.text() === '删除公共课导入')!.trigger('click')
  await flushPromises()
  const confirm = document.querySelector<HTMLButtonElement>('.el-message-box__btns .el-button--primary')
  expect(confirm).not.toBeNull()
  confirm!.click()
  await flushPromises()
  expect(api.deletePublicCourseImport).toHaveBeenCalledWith('2030-2031-1', uploaded.id)
  expect(wrapper!.find('.filter-receipt').exists()).toBe(false)
  expect(wrapper!.find('input[type=file]').exists()).toBe(true)
  expect(wrapper!.emitted('changed')).toHaveLength(1)
})
it('keeps batch deletion unavailable to regular users', async () => {
  const panel = await openPanel(uploaded, 'USER')
  expect(panel.text()).not.toContain('删除公共课导入')
})
