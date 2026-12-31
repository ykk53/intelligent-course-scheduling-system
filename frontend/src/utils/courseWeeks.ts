const WEEK_PART = /^([0-9]+)(?:[-~～—–至]([0-9]+))?周?(?:\((单|双)(?:周)?\))?$/u
const MAX_WEEK = 2_147_483_647

type WeekRange = [number, number]

function unionSize(ranges: WeekRange[]) {
  ranges.sort((left, right) => left[0] - right[0])
  let size = 0
  let end = 0
  for (const [first, last] of ranges) {
    if (last > end) size += last - Math.max(first, end + 1) + 1
    end = Math.max(end, last)
  }
  return size
}

function countWeeks(parts: string[]): number | null {
  const odd: WeekRange[] = []
  const even: WeekRange[] = []
  for (const part of parts) {
    const match = WEEK_PART.exec(part)
    if (!match) return null
    const first = Number(match[1])
    const last = Number(match[2] ?? match[1])
    if (first < 1 || last < first || last > MAX_WEEK) return null
    // Count odd and even weeks separately, matching the importer's overlap deduplication.
    if (match[3] !== '双') {
      const start = Math.floor((first + 2) / 2)
      const end = Math.floor((last + 1) / 2)
      if (start <= end) odd.push([start, end])
    }
    if (match[3] !== '单') {
      const start = Math.floor((first + 1) / 2)
      const end = Math.floor(last / 2)
      if (start <= end) even.push([start, end])
    }
  }
  const count = unionSize(odd) + unionSize(even)
  return count > 0 && count <= MAX_WEEK ? count : null
}

export function getCourseWeekInfo(weeks?: string) {
  const normalized = weeks?.normalize('NFKC').replace(/\uFEFF|\s/gu, '') || '1-16'
  const parts = normalized.split(/[,，;；、]/u)
  const weekCount = countWeeks(parts)
  const label = parts.map(part => part
    .replace(/(\d)(?=\(|$)/u, '$1周')
    .replace(/\((单|双)(?:周)?\)$/u, '（$1）')).join('，')
  return { label, weekCount, isPartial: weekCount !== null && weekCount < 16 }
}
