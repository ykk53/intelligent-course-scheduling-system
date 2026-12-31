import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus, { ElMessageBox } from 'element-plus'
import AgentOperations from '../AgentOperations.vue'
import { operationApi as api, type OperationView } from '@/api/services/operation.service'

vi.mock('@/api/services/operation.service', () => ({
  operationApi: {
    tools: vi.fn(),
    recent: vi.fn(),
    byRequest: vi.fn(),
    get: vi.fn(),
    control: vi.fn(),
    verify: vi.fn(),
    decide: vi.fn(),
  },
}))
let wrapper: VueWrapper
const state = (status: string): OperationView => ({
  id: 'sample',
  semesterCode: '2026-2027-1',
  action: 'IMPORT',
  status,
  digest: 'digest-' + status,
  expiresAt: '2026-12-21 16:25:00',
  preview: { accepted: 1, rejected: {} },
  receipt: null,
})
const button = (title: string) => wrapper.findAll('button').find((b) => b.text() === title)!
beforeEach(async () => {
  vi.clearAllMocks()
  vi.mocked(api.tools).mockResolvedValue([
    { action: 'IMPORT', label: '导入', fields: [], scope: '所选学期' },
  ])
  vi.mocked(api.recent).mockResolvedValue([
    { id: 'sample', action: 'IMPORT', status: 'PAUSED', createdAt: '2026-12-21 16:10:00' },
  ])
  const instance = mount(AgentOperations, {
    props: { semester: '2026-2027-1', username: 'test', dirty: false, blocked: false, write: true },
    global: {
      plugins: [ElementPlus],
      stubs: {
        ElDialog: { template: '<div><slot/></div>' },
        ElSelect: { name: 'ElSelect', template: '<div />' },
        AgentImportReport: true,
      },
    },
  })
  wrapper = instance
  instance.vm.open()
  await flushPromises()
})
afterEach(() => {
  wrapper.unmount()
  vi.restoreAllMocks()
})

async function load(status: string) {
  vi.mocked(api.get).mockResolvedValueOnce(state(status))
  wrapper.findComponent({ name: 'ElSelect' }).vm.$emit('change', 'sample')
  await flushPromises()
}
it('rechecks the baseline before resuming and uses the latest digest to pause', async () => {
  await load('PAUSED')
  vi.mocked(api.verify).mockResolvedValueOnce({ stale: false, changes: [], counts: [] })
  vi.mocked(api.control)
    .mockResolvedValueOnce(state('RUNNING'))
    .mockResolvedValueOnce(state('PAUSED'))
  await button('恢复试排').trigger('click')
  await flushPromises()
  expect(api.control).toHaveBeenCalledWith(state('PAUSED'), 'resume')
  await button('暂停试排').trigger('click')
  await flushPromises()
  expect(api.control).toHaveBeenCalledWith(state('RUNNING'), 'pause')
  expect(wrapper.text()).toContain('恢复试排')
  expect(api.decide).not.toHaveBeenCalled()
})
it.each([
  ['PAUSED', '恢复试排'],
  ['PENDING', '核对并确认'],
])('blocks stale %s operations before committing', async (status, action) => {
  await load(status)
  const confirm = vi.spyOn(ElMessageBox, 'confirm')
  vi.mocked(api.verify).mockResolvedValueOnce({
    stale: true,
    changes: ['教师登记'],
    counts: [{ key: 'replaceCourses', before: 3, current: 4 }],
  })
  await button(action).trigger('click')
  await flushPromises()
  expect(wrapper.text()).toContain('3 → 4')
  expect(wrapper.text()).toContain('教师登记')
  expect(wrapper.text()).not.toContain('无需重复上传')
  expect(button(action).attributes('disabled')).toBeDefined()
  expect(confirm).not.toHaveBeenCalled()
  expect(api.control).not.toHaveBeenCalled()
  expect(api.decide).not.toHaveBeenCalled()
})
it('drops late recheck results after switching accounts', async () => {
  await load('PAUSED')
  let resolve!: (value: { stale: boolean; changes: string[]; counts: [] }) => void
  vi.mocked(api.verify).mockReturnValueOnce(
    new Promise((done) => {
      resolve = done
    }),
  )
  await button('恢复试排').trigger('click')
  await wrapper.setProps({ username: 'other' })
  resolve({ stale: false, changes: [], counts: [] })
  await flushPromises()
  expect(api.control).not.toHaveBeenCalled()
  expect(wrapper.text()).not.toContain('恢复试排')
})

it('reopens only the operation bound to this workflow step', async () => {
  vi.mocked(api.byRequest).mockResolvedValueOnce(state('APPLIED'))
  const vm = wrapper.vm as InstanceType<typeof AgentOperations>
  vm.open('导入教学任务', false, { requestId: 'linked', action: 'IMPORT', goal: '导入教学任务' })
  await flushPromises()
  expect(api.byRequest).toHaveBeenCalledWith('linked')
  expect(wrapper.text()).not.toContain('新操作')
  await button('返回任务核对').trigger('click')
  expect(wrapper.emitted('applied')).toEqual([['linked']])
  expect(api.decide).not.toHaveBeenCalled()
})
