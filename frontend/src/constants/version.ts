export const SYSTEM_NAME = '智能排课系统'
export const SYSTEM_VERSION = '0.7.3'
export const versionHistory = [
  {
    version: SYSTEM_VERSION,
    date: '2026-11-27',
    current: true,
    description:
      '新增公共课独立导入与锁定，支持按任务表已排时间直接生成课表；排课策略可选优先减少重合、优先保留已排专业课或不改动已排专业课，支持配置最长求解时间；优化分周课程显示与拖拽滚动，展示已排专业课的位置变动。',
  },
  {
    version: '0.7.2',
    date: '2026-11-24',
    current: false,
    description:
      '课表优化改为对话内任务卡，支持选项卡片与课节聚焦，新增重合候选提示与采用候选入口，要求满足报告移入诊断面板；排课规则支持同教师相邻天和理论实验绑定节数分配，教师偏好可拖动框选批量设置；课程导入新增排除留学生与按年级自动填充校区设置，并支持保存排课表单草稿。',
  },
  {
    version: '0.7.1',
    date: '2026-11-03',
    current: false,
    description:
      '新增排课特殊要求与优先级设置、课程卡片删除；支持教师时间偏好保存，优化助手多轮对话。',
  },
  {
    version: '0.7.0',
    date: '2026-11-02',
    current: false,
    description:
      '排课助手支持课表查询、调课备选和确认前预览，同一会话中可延续调课任务并修改时间偏好；完善学期管理、方案草稿及理论与实验课绑定，新增课程周次与教学任务详情展示。',
  },
  { version: '0.6.1', date: '2026-10-22', current: false, description: '系统排课规则支持后端保存、动态节次、课程重合与跨段限制，课表和调课共用规则快照。' },
  { version: '0.6.0', date: '2026-10-22', current: false, description: '新增系统设置页面、排课助手快捷键及版本信息。' },
]
