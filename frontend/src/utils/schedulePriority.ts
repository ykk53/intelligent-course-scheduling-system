export const PRESERVE_IMPORTED_POSITION = '优先保留已排专业课'
export const FIX_IMPORTED_POSITION = '不改动已排专业课'
export type SchedulePriority = 'OVERLAP_FIRST' | 'IMPORTED_POSITION_FIRST' | 'IMPORTED_POSITION_FIXED'

export function priorityConstraints(constraints: string[], priority: SchedulePriority, supported: boolean, fixedSupported = false): string[] {
  const result = constraints.filter(name => name !== PRESERVE_IMPORTED_POSITION && name !== FIX_IMPORTED_POSITION)
  if (supported && priority === 'IMPORTED_POSITION_FIRST') result.push(PRESERVE_IMPORTED_POSITION)
  if (fixedSupported && priority === 'IMPORTED_POSITION_FIXED') result.push(FIX_IMPORTED_POSITION)
  return result
}
