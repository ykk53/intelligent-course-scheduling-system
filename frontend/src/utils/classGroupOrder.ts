const CLASS_NAME_PATTERN = /^(.*?)(\d+)$/
const pinyinCollator = new Intl.Collator('zh-CN')

export interface ParsedClassGroup {
  major: string
  grade: number
  sequence: number
}

/**
 * 班级名约定为“专业前缀 + 年级 + 班号”，如 电子241、地信（中外合作）241、计算机留学生20231。
 * 无法解析的名称（如占位“无”）返回 null，排序时排在最后。
 */
export function parseClassGroup(name: string): ParsedClassGroup | null {
  const match = CLASS_NAME_PATTERN.exec(name.trim())
  if (!match) return null
  const major = (match[1] ?? '').trim()
  const digits = match[2] ?? ''
  // 后缀 5 位以上视为 4 位入学年份 + 班号，否则为 2 位年级 + 班号。
  const yearText = digits.length >= 5 ? digits.slice(0, 4) : digits.slice(0, 2)
  const grade = yearText.length === 4 ? Number(yearText) : 2000 + Number(yearText)
  const sequence = Number(digits.slice(yearText.length) || 0)
  if (!Number.isSafeInteger(grade) || !Number.isSafeInteger(sequence)) return null
  return { major, grade, sequence }
}

export function compareClassGroups(a: string, b: string): number {
  const left = parseClassGroup(a)
  const right = parseClassGroup(b)
  if (!left || !right) {
    if (left) return -1
    if (right) return 1
    return pinyinCollator.compare(a, b)
  }
  return pinyinCollator.compare(left.major, right.major)
    || left.grade - right.grade
    || left.sequence - right.sequence
    || pinyinCollator.compare(a, b)
}

export function sortClassGroups(names: readonly string[]): string[] {
  return [...names].sort(compareClassGroups)
}
