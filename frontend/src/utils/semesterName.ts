export function formatSemesterName(code: string, fallback = code): string {
  const matched = code.match(/^(20\d{2})-(20\d{2})-([12])$/)
  if (!matched) return fallback.replace(/第\s*([12])\s*学期/g, (_, term: string) => `第${term === '1' ? '一' : '二'}学期`)
  return `${matched[1]}-${matched[2]} 学年第${matched[3] === '1' ? '一' : '二'}学期`
}
