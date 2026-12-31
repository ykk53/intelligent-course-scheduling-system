import { describe, expect, it } from 'vitest'
import { optimizationWorkbenchKey } from '@/api/services/optimization.service'
import type { SaveSchedulePayload } from '@/api/services/schedule.service'

const snapshot = (): SaveSchedulePayload => ({ semester: '2027-2028-1', rulesVersion: 1, sourceTaskId: '1', placements: [
  { id: 10, courseId: 1, className: '甲班', day: '周一', startUnit: 1, span: 2 },
  { id: 11, courseId: 2, className: '乙班', day: '周二', startUnit: 3, span: 2 },
] })
describe('optimization workbench comparison', () => {
  it('matches the same complete visible timetable across client row IDs and ordering', () => {
    const left = snapshot(), right = snapshot()
    right.placements.reverse(); right.placements[0]!.id = 999
    expect(optimizationWorkbenchKey(left)).toBe(optimizationWorkbenchKey(right))
  })
  it('treats absent optional metadata and server null metadata as the same snapshot', () => {
    const server = { ...snapshot(), sourceDraftId: null, sourceDraftSlot: null, sourceDraftVersion: null } as unknown as SaveSchedulePayload
    expect(optimizationWorkbenchKey(snapshot())).toBe(optimizationWorkbenchKey(server))
  })
  it('rejects editing, returning to pool, source changes, rules and draft switches', () => {
    const original = optimizationWorkbenchKey(snapshot())
    const variants = [snapshot(), snapshot(), snapshot(), snapshot(), snapshot()]
    variants[0]!.placements[0]!.startUnit++
    variants[1]!.placements.pop()
    variants[2]!.sourceTaskId = '2'
    variants[3]!.rulesVersion = 2
    variants[4]!.sourceDraftSlot = 1
    for (const changed of variants) expect(optimizationWorkbenchKey(changed)).not.toBe(original)
  })
})
