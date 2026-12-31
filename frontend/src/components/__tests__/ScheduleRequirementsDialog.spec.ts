import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises, mount, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import ScheduleRequirementsDialog from '@/components/ScheduleRequirementsDialog.vue'
import * as api from '@/api/services/requirements.service'
import type { PreparePayload, RequirementPreparation } from '@/api/services/requirements.service'
import { defaultScheduleRules } from '@/utils/scheduleRules'

vi.mock('@/api/services/requirements.service', () => ({
  prepareRequirements: vi.fn(), getRequirementPreparation: vi.fn(),
  reviseRequirements: vi.fn(), consumeRequirements: vi.fn(),
}))

let wrapper: VueWrapper | undefined
const payload: PreparePayload = {
  run: { semester: 'term', constraints: [], specialRequirements: '避开周三下午' },
  baseline: { semester: 'term', placements: [] },
}
function preparation(policyVersion: string): RequirementPreparation {
  const windows = [{ dayOfWeek: 3, part: 'AFTERNOON' as const, startPeriod: null, endPeriod: null }]
  return {
    preparationId: 'priority-test', revision: 1, status: 'READY', expiresAt: '2030-01-01T12:00:00',
    taskId: null, confirmedRevision: null,
    snapshot: {
      sourceText: '避开周三下午', run: payload.run, baseline: payload.baseline,
      rules: [{ id: 'r1', suggestion: { kind: 'PREFER_TIME', direction: 'AVOID', scopeType: 'ALL', objectText: '', windows,
        priorityClass: null, weightStrength: null, evidenceText: '避开周三下午', reason: '原文偏好' },
      scopeRef: 'ALL', priorityClass: 'SPECIAL', weightStrength: 'NORMAL', windows,
      priorityOrigin: 'SERVER_DEFAULT', suggestedPriority: null }],
      relaxations: [], coverage: [], candidates: [{ ref: 'ALL', type: 'ALL', name: '', label: '全部任务', courseIds: [1], classIds: [] }],
      compiled: { rules: [] }, issues: [], timeRules: defaultScheduleRules(), policyVersion, inputFingerprint: 'input',
    },
  }
}
beforeEach(() => { localStorage.clear(); vi.resetAllMocks() })
afterEach(() => { wrapper?.unmount(); wrapper = undefined })

describe('confirmed priority explanation', () => {
  it.each([
    ['imported-position-first-requirements-v4', '先消除课程重合，再尽量保持任务表已排课位置', '先消除重合、尽量保持任务表已排课位置、避免首空一节，再满足此要求'],
    ['leading-gap-first-requirements-v3', '先消除课程重合，再避免时段首空一节，随后满足本次优先要求，再避免中间空一节；首空两节及以上允许', '先消除重合、避免首空一节，再满足此要求'],
    ['overlap-first-requirements-v2', '先消除课程重合，再满足本次优先要求', '先消除重合，再满足此要求'],
    ['requirements-three-tiers-v1', '本次优先高于全部常规偏好', '高于常规偏好，仅次于硬规则'],
  ])('uses the backend policy %s without starting a solve', async (policy, summary, detail) => {
    vi.mocked(api.prepareRequirements).mockResolvedValue({ code: 0, message: 'success', data: preparation(policy) })
    wrapper = mount(ScheduleRequirementsDialog, {
      props: { modelValue: false, payload, storageKey: 'priority-description' },
      global: { plugins: [ElementPlus], stubs: { ElDialog: { template: '<section><slot /><slot name="footer" /></section>' } } },
    })
    await wrapper.setProps({ modelValue: true })
    await flushPromises()
    expect(wrapper.text()).toContain(summary)
    expect(wrapper.text()).toContain(detail)
    expect(api.consumeRequirements).not.toHaveBeenCalled()
  })
})
