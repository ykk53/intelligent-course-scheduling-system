export const fieldText: Record<string, string> = {
  id: '对象编号',
  name: '名称',
  teacher: '教师',
  classGroup: '班级（多班用分号分隔）',
  duration: '总学时',
  weeks: '周次',
  lessonCount: '连排节数',
  courseCode: '课程代码',
  location: '上课地点',
  number: '工号',
  title: '职称',
  day: '星期（1 至 5）',
  period: '起始节次',
  preference: '时段偏好',
  excluded: '排除参排',
  theoryUnits: '理论节数',
  labUnits: '实验节数',
  separate: '强制分开',
  differentDay: '分日安排',
  year: '起始年',
  term: '学期序号',
  hidden: '隐藏学期',
  morning: '上午节数',
  afternoon: '下午节数',
  evening: '晚上节数',
  overlap: '允许重叠',
  cross: '允许跨段',
  minutes: '求解分钟数',
  username: '登录名',
  displayName: '显示名',
  enabled: '启用账号',
  role: '角色',
  roles: '角色',
  slot: '草稿位置',
  locked: '位置锁定',
  semesterCode: '学期',
  courseName: '课程名称',
  className: '班级',
  dayOfWeek: '星期',
  startUnit: '起始节次',
  span: '节数',
  teacherName: '教师姓名',
  savedPlacementCount: '已保存位置',
  lessonCountLabel: '课节数',
  draftCount: '关联草稿',
  courses: '课程',
  placements: '排课位置',
  courseId: '课程编号',
  fileName: '文件名',
  rows: '明细',
  filtered: '已过滤',
  positions: '位置',
  slots: '时段',
  rules: '排课规则',
  semester: '学期',
  version: '版本',
  periodCounts: '分段节数',
  allowCourseOverlap: '允许重叠',
  allowCrossPeriod: '允许跨段',
  solveTimeLimitMinutes: '求解分钟数',
  startYear: '起始年',
  endYear: '结束年',
  deleted: '已删除',
  course: '课程',
  scope: '范围',
  imported: '已导入',
  mapped: '已关联教学任务',
  published: '已发布',
  replaceHistory: '将覆盖的历史课节',
  semesters: '学期列表',
  currentSemesterCode: '当前学期',
  needsSchedule: '待排学期',
  code: '代码',
  startDate: '开始日期',
  endDate: '结束日期',
  courseCount: '课程数',
  classCount: '班级数',
  occupiedUnits: '占用节数',
  updatedAt: '更新时间',
  classNames: '班级',
  createdAt: '创建时间',
  successRows: '成功行数',
  failedRows: '失败行数',
  totalRows: '总行数',
  sheetCount: '工作表数',
  fileId: '文件编号',
  valid: '有效',
  teachingClass: '教学班',
  campus: '校区',
  classGroups: '班级',
  weeklyScheduled: '参排',
  taskScheduled: '自带时间',
  experimental: '实验课',
  importPositionLocked: '锁定位置',
  publicCourse: '公共课',
  importedCourse: '已导入',
  semesterName: '学期名称',
  writable: '允许修改',
  retainedSlotCount: '保留时段',
  bound: '绑定',
  forcedSeparate: '强制分开',
  automatic: '自动设置',
  theoryCourseId: '理论课编号',
  labCourseId: '实验课编号',
  totalUnits: '总节数',
}
export const choices: Record<string, [string, string][]> = {
  role: [
    ['USER', '普通用户'],
    ['ADMIN', '管理员'],
  ],
  preference: [
    ['1', '优先'],
    ['0', '清除'],
    ['-1', '禁排'],
  ],
  term: [
    ['1', '第一学期'],
    ['2', '第二学期'],
  ],
  slot: [
    ['1', '草稿 1'],
    ['2', '草稿 2'],
    ['3', '草稿 3'],
  ],
}
for (const key of [
  'hidden',
  'excluded',
  'separate',
  'differentDay',
  'enabled',
  'locked',
  'cross',
  'overlap',
])
  choices[key] = [
    ['true', '是'],
    ['false', '否'],
  ]

// Keep only literal, recognized choices. Missing or ambiguous selections must be reviewed.
const aliases: Record<string, Record<string, string>> = {
  role: { 管理员: 'ADMIN', 普通用户: 'USER' },
  hidden: { 隐藏: 'true', 显示: 'false' },
  enabled: { 启用: 'true', 停用: 'false', 禁用: 'false' },
  locked: { 锁定: 'true', 解锁: 'false' },
  excluded: { 排除: 'true', 不参排: 'true', 恢复参排: 'false', 参排: 'false' },
  separate: { 分开: 'true', 连排: 'false' },
  differentDay: { 分日: 'true', 不同天: 'true' },
  preference: { 避开: '-1', 禁排: '-1', 优先: '1', 尽量安排: '1', 清除: '0' },
  term: { 第一学期: '1', 第二学期: '2' },
}
export function suggestedFields(values: Record<string, string>, allowed: string[]) {
  const fields: Record<string, string> = {}
  const unresolved: string[] = []
  for (const key of allowed) {
    const value = values[key]?.trim()
    if (!value) continue
    if (!choices[key]) {
      fields[key] = value
      continue
    }
    const normalized = aliases[key]?.[value] ?? value
    if (choices[key].some(([option]) => option === normalized)) fields[key] = normalized
    else unresolved.push(fieldText[key] || key)
  }
  return { fields, unresolved }
}

export function formFields(values: Record<string, string | null | undefined>) {
  const fields: Record<string, string> = {}
  for (const [key, value] of Object.entries(values)) {
    if (value?.trim()) fields[key] = value.trim()
  }
  return fields
}

export function display(value: unknown): string {
  if (value == null || value === '') return '—'
  if (typeof value === 'boolean') return value ? '是' : '否'
  if (typeof value !== 'object') return String(value)
  if (Array.isArray(value)) return value.map(display).join(' / ') || '无'
  return Object.entries(value)
    .filter(([, v]) => v != null)
    .map(([k, v]) => (fieldText[k] || k) + ' ' + display(v))
    .join(' · ')
}
export function items(value: unknown): [string, unknown][] {
  if (value == null) return []
  return typeof value === 'object'
    ? Object.entries(value).filter(
        ([k, v]) =>
          v != null &&
          !(k === 'id' && v === 0) &&
          !['version', 'requestId', 'expectedVersion', 'sha256'].includes(k),
      )
    : [['', value]]
}
export function csvCell(value: unknown) {
  const text = String(value ?? '')
  return '"' + (/^[\s]*[=+@-]/.test(text) ? "'" : '') + text.replace(/"/g, '""') + '"'
}
