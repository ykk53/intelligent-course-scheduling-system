import { beforeEach, describe, expect, it, vi } from 'vitest'
import { createPinia, setActivePinia } from 'pinia'
import { nextTick } from 'vue'
import { useSystemSettingsStore } from '../systemSettings'
import { defaultScheduleRules } from '@/utils/scheduleRules'
import { getSettings, updateSettings } from '@/api/services/settings.service'
import { HttpError } from '@/api/http'

vi.mock('@/api/services/settings.service', () => ({ getSettings: vi.fn(), updateSettings: vi.fn() }))

beforeEach(() => { setActivePinia(createPinia()); localStorage.clear(); vi.resetAllMocks() })

describe('system settings persistence', () => {
  it('does not import obsolete browser business rules into global settings', async () => {
    localStorage.setItem('schedule-system-settings', JSON.stringify({ periodCounts: { morning: 6, afternoon: 6, evening: 6 }, allowCourseOverlap: true, enableTabShortcut: false }))
    vi.mocked(getSettings).mockResolvedValue({ code: 0, message: 'success', data: defaultScheduleRules() })
    const store = useSystemSettingsStore()
    await store.loadSettings()
    expect(store.rules?.periodCounts.morning).toBe(4)
    expect(store.rules?.allowCourseOverlap).toBe(false)
    expect(store.enableTabShortcut).toBe(false)
    expect(updateSettings).not.toHaveBeenCalled()
  })
  it('persists only the browser shortcut', async () => {
    const store = useSystemSettingsStore()
    store.enableTabShortcut = false
    await nextTick()
    expect(JSON.parse(localStorage.getItem('schedule-system-settings') || '{}')).toEqual({ enableTabShortcut: false })
    expect(updateSettings).not.toHaveBeenCalled()
  })
  it('adopts the acknowledged server version only after saving', async () => {
    const store = useSystemSettingsStore()
    const saved = { ...defaultScheduleRules(), version: 3 }
    vi.mocked(updateSettings).mockResolvedValue({ code: 0, message: 'success', data: saved })
    expect(await store.saveSettings(defaultScheduleRules())).toEqual(saved)
    expect(store.rules?.version).toBe(3)
  })
  it.each([4002, 4010, 4030])('does not treat business code %s as local success', async code => {
    const store = useSystemSettingsStore()
    store.rules = defaultScheduleRules()
    vi.mocked(updateSettings).mockResolvedValue({ code, message: 'rejected', data: null })
    await expect(store.saveSettings({ ...defaultScheduleRules(), allowCourseOverlap: true })).rejects.toThrow('rejected')
    expect(store.rules.allowCourseOverlap).toBe(false)
  })
  it.each([401, 500])('does not turn HTTP %s into local success', async status => {
    const store = useSystemSettingsStore()
    vi.mocked(updateSettings).mockRejectedValue(new HttpError('request failed', status, null))
    await expect(store.saveSettings(defaultScheduleRules())).rejects.toThrow('request failed')
    expect(store.rules).toBeNull()
  })
  it('clears unavailable server rules and exposes an error', async () => {
    const store = useSystemSettingsStore()
    store.rules = defaultScheduleRules()
    vi.mocked(getSettings).mockRejectedValue(new Error('network unavailable'))
    await expect(store.loadSettings()).rejects.toThrow('network unavailable')
    expect(store.rules).toBeNull()
    expect(store.error).toBe('network unavailable')
    expect(store.loading).toBe(false)
  })
})
