import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { mount, flushPromises } from '@vue/test-utils'
import type { VueWrapper } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import ElementPlus, { ElMessageBox } from 'element-plus'
import Settings from '../Settings.vue'
import { useAuthStore } from '@/stores/auth'
import { useSystemSettingsStore } from '@/stores/systemSettings'
import { defaultScheduleRules } from '@/utils/scheduleRules'
import { getSettings, updateSettings } from '@/api/services/settings.service'

vi.mock('@/api/services/settings.service', () => ({ getSettings: vi.fn(), updateSettings: vi.fn() }))
vi.mock('vue-router', () => ({ useRouter: () => ({ push: vi.fn(), back: vi.fn() }), onBeforeRouteLeave: vi.fn() }))
let wrapper: VueWrapper
beforeEach(() => { localStorage.clear(); vi.resetAllMocks(); setActivePinia(createPinia()) })
afterEach(() => { wrapper?.unmount(); ElMessageBox.close() })

async function openSettings(role = 'ADMIN') {
  const pinia = createPinia()
  setActivePinia(pinia)
  useAuthStore().setSession('settings-test', [role])
  vi.mocked(getSettings).mockResolvedValue({ code: 0, message: 'success', data: defaultScheduleRules() })
  wrapper = mount(Settings, { global: { plugins: [pinia, ElementPlus] } })
  await flushPromises()
}

describe('settings editing', () => {
  it('keeps draft changes separate and cancels without writing', async () => {
    await openSettings()
    await wrapper.find('input').setValue('5')
    await wrapper.find('input').trigger('change')
    expect((wrapper.find('input').element as HTMLInputElement).value).toBe('5')
    expect(useSystemSettingsStore().rules?.periodCounts.morning).toBe(4)
    expect(updateSettings).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(button => button.text() === '取消修改')!.trigger('click')
    expect((wrapper.find('input').element as HTMLInputElement).value).toBe('4')
  })
  it('saves the full draft with the server version', async () => {
    await openSettings()
    await wrapper.find('input').setValue('5')
    await wrapper.find('input').trigger('change')
    vi.mocked(updateSettings).mockResolvedValue({ code: 0, message: 'success', data: { ...defaultScheduleRules(), periodCounts: { morning: 5, afternoon: 4, evening: 4 }, version: 1 } })
    await wrapper.findAll('button').find(button => button.text() === '保存规则')!.trigger('click')
    await flushPromises()
    expect(updateSettings).toHaveBeenCalledWith({ ...defaultScheduleRules(), periodCounts: { morning: 5, afternoon: 4, evening: 4 } })
    expect(useSystemSettingsStore().rules?.version).toBe(1)
  })
  it('shows read-only rules to ordinary users', async () => {
    await openSettings('USER')
    expect(wrapper.find('input').attributes('disabled')).toBeDefined()
    expect(wrapper.text()).toContain('修改需要管理员权限')
    expect(updateSettings).not.toHaveBeenCalled()
  })
  it('keeps the time limit as a draft until saving and cancels it with other rules', async () => {
    await openSettings()
    const row = wrapper.find('.solve-time-row')
    expect(row.text()).toContain('最长求解时间')
    const select = wrapper.findAllComponents({ name: 'ElSelect' })[0]!
    await select.vm.$emit('update:modelValue', '5')
    expect(useSystemSettingsStore().rules?.solveTimeLimitMinutes).toBe(2)
    expect(updateSettings).not.toHaveBeenCalled()
    await wrapper.findAll('button').find(button => button.text() === '取消修改')!.trigger('click')
    expect(select.props('modelValue')).toBe('2')
  })
  it('saves a custom time limit and keeps the draft when saving fails', async () => {
    await openSettings()
    const select = wrapper.findAllComponents({ name: 'ElSelect' })[0]!
    await select.vm.$emit('update:modelValue', 'custom')
    await flushPromises()
    const input = wrapper.find('.solve-time-controls input[role="spinbutton"]')
    await input.setValue('3')
    await input.trigger('change')
    vi.mocked(updateSettings).mockRejectedValue(new Error('验收：保存失败'))
    await wrapper.findAll('button').find(button => button.text() === '保存规则')!.trigger('click')
    await flushPromises()
    expect(updateSettings).toHaveBeenCalledWith(expect.objectContaining({ solveTimeLimitMinutes: 3, version: 0 }))
    expect(useSystemSettingsStore().rules?.solveTimeLimitMinutes).toBe(2)
    expect((input.element as HTMLInputElement).value).toBe('3')
  })
})
