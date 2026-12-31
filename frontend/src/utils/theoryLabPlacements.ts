import type { TheoryLabBinding } from '@/api/services/schedule.service'
import type { Placement } from '@/types/domain'
import type { ScheduleRules } from '@/types/systemSettings'
import { isLegalStart } from './scheduleRules'

export function bindingFor(courseId: number, bindings: TheoryLabBinding[]) {
  return bindings.find(pair => pair.bound && (pair.theoryCourseId === courseId || pair.labCourseId === courseId))
}

export function bindingCourseIds(courseId: number, bindings: TheoryLabBinding[]): number[] {
  const pair = bindingFor(courseId, bindings)
  return pair ? [pair.theoryCourseId, pair.labCourseId] : [courseId]
}

export function isBindingLegalStart(rules: ScheduleRules, start: number, span: number) {
  const { morning, afternoon } = rules.periodCounts
  const part = (unit: number) => unit <= morning ? 0 : unit <= morning + afternoon ? 1 : 2
  return isLegalStart(rules, start, span) && part(start) === part(start + span - 1)
}

export function bindingDrop(courseId: number, start: number, span: number, bindings: TheoryLabBinding[]) {
  const pair = bindingFor(courseId, bindings)
  if (!pair) return [{ courseId, startUnit: start, span }]
  const theoryStart = start - (courseId === pair.labCourseId ? pair.theoryUnits : 0)
  return [
    { courseId: pair.theoryCourseId, startUnit: theoryStart, span: pair.theoryUnits },
    { courseId: pair.labCourseId, startUnit: theoryStart + pair.theoryUnits, span: pair.labUnits },
  ]
}

export function validateBindingPlacements(placements: Placement[], bindings: TheoryLabBinding[], rules: ScheduleRules, requireTogether = true) {
  for (const pair of bindings) {
    if (!pair.bound) continue
    const theory = placements.find(p => p.courseId === pair.theoryCourseId)
    const lab = placements.find(p => p.courseId === pair.labCourseId)
    if (!theory && !lab) continue
    if (!requireTogether) {
      if (!theory || !lab) throw new Error(`课程“${pair.courseName}”的理论与实验须整组移入课表或返回待排池，放入后可手动拆开`)
      if ((theory && theory.span !== pair.theoryUnits) || (lab && lab.span !== pair.labUnits)) {
        throw new Error(`课程“${pair.courseName}”须保留原节数（理论 ${pair.theoryUnits} 节＋实验 ${pair.labUnits} 节）`)
      }
      continue
    }
    if (!theory || !lab || theory.day !== lab.day || theory.span !== pair.theoryUnits || lab.span !== pair.labUnits
      || lab.startUnit !== theory.startUnit + theory.span || !isBindingLegalStart(rules, theory.startUnit, pair.totalUnits)) {
      throw new Error(`课程“${pair.courseName}”须在同一天同一时间段连续安排，理论在前、实验在后`)
    }
  }
}
