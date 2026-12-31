import { ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { getSettings, updateSettings } from '@/api/services/settings.service'
import type { ScheduleRules } from '@/types/systemSettings'

export type { PeriodCounts, PeriodKey } from '@/types/systemSettings'
const STORAGE_KEY = 'schedule-system-settings'

function loadShortcut(): boolean {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(STORAGE_KEY) || '{}')
    return !(value && typeof value === 'object' && 'enableTabShortcut' in value && value.enableTabShortcut === false)
  } catch { return true }
}

export const useSystemSettingsStore = defineStore('systemSettings', () => {
  const rules = ref<ScheduleRules | null>(null)
  const loading = ref(false)
  const error = ref('')
  const enableTabShortcut = ref(loadShortcut())
  watch(enableTabShortcut, value => {
    try { localStorage.setItem(STORAGE_KEY, JSON.stringify({ enableTabShortcut: value })) }
    catch { error.value = '快捷键设置无法写入当前浏览器' }
  })

  async function loadSettings() {
    loading.value = true
    error.value = ''
    try {
      const response = await getSettings()
      if (response.code !== 0 || !response.data) throw new Error(response.message || '系统设置加载失败')
      rules.value = response.data
      return response.data
    } catch (cause) {
      rules.value = null
      error.value = cause instanceof Error ? cause.message : '系统设置加载失败'
      throw cause
    } finally { loading.value = false }
  }

  async function saveSettings(draft: ScheduleRules) {
    const response = await updateSettings(draft)
    if (response.code !== 0 || !response.data) throw new Error(response.message || '系统设置保存失败')
    rules.value = response.data
    return response.data
  }

  function resetSession() { rules.value = null; error.value = '' }
  return { rules, loading, error, enableTabShortcut, loadSettings, saveSettings, resetSession }
})
