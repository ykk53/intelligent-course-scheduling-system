import type { OptimizationPosition } from '@/api/services/optimization.service'
import type { Artifact } from '@/api/services/task.service'

export interface TrialGap {
  className: string
  day: string
  start: number
  end: number
  before: number[]
  after: number[]
}

// Historical snapshots expose the three boundaries as a policy fact. Do not use today's settings.
export function trialGaps(
  rows: OptimizationPosition[],
  policy: Artifact['policy'],
  expected: number,
): TrialGap[] | undefined {
  if (!expected) return []
  const rule = policy?.facts
    .map((f) => /^上午 (\d+) 节，下午 (\d+) 节，晚上 (\d+) 节$/.exec(f))
    .find(Boolean)
  if (!policy || !rule) return
  const [morning, afternoon, evening] = [Number(rule[1]), Number(rule[2]), Number(rule[3])]
  if (morning + afternoon + evening !== policy.periods) return
  const groups = new Map<string, { className: string; day: string; cells: Map<number, number[]> }>()
  for (const row of rows) {
    if (row.startUnit < 1 || row.span < 1 || row.startUnit + row.span - 1 > policy.periods) return
    for (let unit = row.startUnit; unit < row.startUnit + row.span; unit++) {
      const part = unit <= morning ? 0 : unit <= morning + afternoon ? 1 : 2
      const key = JSON.stringify([row.className, row.day, part])
      let group = groups.get(key)
      if (!group) {
        group = { className: row.className, day: row.day, cells: new Map() }
        groups.set(key, group)
      }
      const ids = group.cells.get(unit) ?? []
      if (!ids.includes(row.courseId)) ids.push(row.courseId)
      group.cells.set(unit, ids)
    }
  }
  const gaps: TrialGap[] = []
  let total = 0
  for (const { className, day, cells } of groups.values()) {
    let prev = 0
    for (const unit of [...cells.keys()].sort((a, b) => a - b)) {
      if (prev && unit > prev + 1) {
        gaps.push({
          className,
          day,
          start: prev + 1,
          end: unit - 1,
          before: cells.get(prev)!,
          after: cells.get(unit)!,
        })
        total += unit - prev - 1
      }
      prev = unit
    }
  }
  return total === expected ? gaps : undefined
}
