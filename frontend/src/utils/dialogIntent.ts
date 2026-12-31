import { isTaskFlow, needsTrial } from './taskFlow'
import { choices, fieldText, suggestedFields } from './operationFields'

export type Route = 'chat' | 'operation' | 'report' | 'trial' | 'history' | 'preference'
const mutation =
  /导入|上传|新增|新建|添加|创建|登记|加个|加一位|加一个|加一门|录入|删除|删掉|移除|修改|改由|变更|停用|启用|设置|设成|设为|锁定|解锁|移回|保存.*草稿|改为|改成|调到|安排在|改到|不参排|更名|改名|切换到|隐藏|禁排|加入/
export const secretPattern = /密码|口令|密钥|令牌|password|secret|token|api.?key|bearer\s+/i
export function routeGoal(text: string): Route {
  if (
    /^(?:帮我|请)?(?:查看|查询|列出|显示|打开)?(?:最近的?|之前的?|历史|我的)(?:任务|试排|操作)(?:记录|列表)?[。？?]?$/.test(
      text,
    )
  )
    return 'history'
  if (
    /^(?:记住(?:我的)?(?:试排|排课)偏好|删除(?:我的)?(?:试排|排课)偏好|查看(?:我的)?(?:试排|排课)偏好)/.test(
      text,
    )
  )
    return 'preference'
  if (/^(?:请|帮我|请帮我|我要)?(?:导入|上传)(?:文件|表格|课表|数据|Excel)?[。！!]?$/i.test(text))
    return 'operation'
  if (
    /^(?:请问)?(?:如何|怎么|怎样|是否|假如|如果我|能否介绍|为什么|不要|别|暂不|不用|取消|不想)/.test(
      text,
    ) ||
    /(?:怎么|如何|能不能|可以吗|会怎样|有什么影响|吗[？?]?$)/.test(text)
  )
    return 'chat'
  if (isTaskFlow(text))
    return needsTrial(text) || (mutation.test(text) && !/分别|各自/.test(text)) ? 'trial' : 'report'
  if (
    /试排|排一下课|帮我排课|排下课|排这学期的课|排下学期的?课|(?:本|这|下)学期(?:的)?排课|帮我排个课|自动排课|智能排课|^(?:请)?(?:帮我)?(?:重新|开始|全量|本学期)?排课[。！!]*$/.test(
      text,
    )
  )
    return 'trial'
  if (
    /^(?:请|帮我|请帮我)?(?:查|查看|统计|列出|找出|汇总|查询).*(?:待排|缺教师|参排|未排|已排|未分配教师)/.test(
      text,
    )
  )
    return 'report'
  if (
    mutation.test(text) &&
    /课|教师|老师|任务|学期|规则|账号|用户|角色|草稿|实习|班级|文件|人员|校历|时段|节数/.test(
      text,
    ) &&
    !/^(?:请|帮我|请帮我)?(?:查询|统计|查看|找出|哪些|列出|有多少)/.test(text)
  )
    return 'operation'
  if (
    /待排|未排|已排|缺教师|缺少教师|没(?:有)?(?:安排|分配)教师|未分配教师|不参排|参排|排除的任务/.test(
      text,
    ) &&
    /任务|汇总|统计|哪些|列出|找出|多少|按班级|按教师/.test(text)
  )
    return 'report'
  return 'chat'
}

export function taskGoal(text: string, route: Route) {
  if (route === 'trial' && !isTaskFlow(text)) {
    return text
      .replace('帮我排个课', '帮我排一下课')
      .replace(/^(请)?(帮我)?(开始|重新)?(自动|智能)?排课(?=[，,。！!\s]|$)/, '试排')
      .replace(/^试排[！!]+$/, '试排')
  }
  return text
}

export const required: Record<string, string[]> = {
  TEACHER_CREATE: ['name'],
  COURSE_CREATE: ['name', 'teacher', 'classGroup', 'duration', 'lessonCount'],
  POSITION_SAVE: ['id', 'day', 'period'],
  PREFERENCE: ['id', 'day', 'period', 'preference'],
  PARTICIPATION: ['id', 'excluded'],
  IMPORT_LOCK: ['id', 'locked'],
  USER_CREATE: ['username', 'displayName'],
  USER_ROLE: ['id', 'role'],
  DRAFT_SAVE: ['slot', 'name'],
  DRAFT_DELETE: ['slot'],
  SEMESTER_CREATE: ['year', 'term'],
  SEMESTER_VISIBILITY: ['id', 'hidden'],
}
export const fileActions = ['IMPORT', 'PUBLIC_IMPORT', 'HISTORY_IMPORT']
export function missingField(action: string, keys: string[], fields: Record<string, string>) {
  const needed = required[action] || (keys.includes('id') ? ['id'] : [])
  const missing = needed.find((k) => !fields[k])
  if (missing) return missing
  if (
    (action.endsWith('_UPDATE') || action === 'RULES' || action === 'BINDING') &&
    !Object.keys(fields).some((k) => k !== 'id')
  )
    return 'change'
  return ''
}
export function promptFor(field: string, label: string) {
  if (field === 'file') return '请附上要导入的 Excel 文件（.xls 或 .xlsx）。'
  if (field === 'change') return '要修改什么内容？请写出字段和新值。'
  if (field === 'id')
    return label.includes('教师')
      ? '你说的是哪位老师？'
      : label.includes('课程')
        ? '你说的是哪门课？'
        : '你想' + label + '，具体指的是哪一个？'
  if (field === 'name' && label.includes('教师'))
    return '这位老师叫什么名字？知道工号和职称的话，也可以一起告诉我。'
  const questions: Record<string, string> = {
    name: '叫什么名字？',
    teacher: '这门课由哪位老师来上？',
    classGroup: '哪些班上这门课？',
    duration: '这门课一共有多少学时？',
    lessonCount: '每次连上几节课？',
    day: '想安排在周几？',
    period: '从第几节课开始？',
    excluded: '这门课这学期要排除在自动排课之外吗？',
    locked: '要锁定这门课现在的位置吗？',
    year: '这个学年从哪一年开始？',
    term: '是上学期还是下学期？',
    username: '新账号用什么登录名？',
    displayName: '希望账号显示什么名字？',
    hidden: '要隐藏这个学期吗？',
  }
  return (
    questions[field] ||
    '你希望' +
      (fieldText[field] || field) +
      (choices[field] ? '是' + choices[field].map((x) => x[1]).join('还是') : '怎么设置') +
      '？'
  )
}
export function parseAnswer(field: string, text: string) {
  const value = text.trim().replace(/[。！!]+$/, '')
  if (
    /^(?:换个话题|讲讲|给我|帮忙|试试|请|现在|今天|明天|天气|你好|再问|能不能|有什么|麻烦|算了|先|暂时|等一下|换个|接下来|稍后|不用|不对|继续|确定|好的|你好|谢谢|在吗|确认|执行|帮我|请问|我想|查|看|问|先查|先看|不想|暂不|不要|取消|返回|暂停|停止|重来|再来|之前|刚才|上次|改天|新建|编辑|统计|导出|导入|试排|如何|怎么|什么|为什么|其实|另外|改成|撤销|刷新|打开|关闭|显示|排课|能否|再说)|[?？]|(?:多少|吗|呢|一下|课表|课程|任务|安排|情况)$/.test(
      value,
    )
  )
    return ''
  if (field === 'day')
    return (
      value
        .replace(/^(周|星期)/, '')
        .replace(/[一二三四五]/, (v) => String('一二三四五'.indexOf(v) + 1))
        .match(/^[1-5]$/)?.[0] || ''
    )
  if (field === 'id') return value.match(/^(?:编号|#)?\s*(\d+)$/)?.[1] || ''
  if (field === 'term' && ['上学期', '下学期'].includes(value))
    return value === '上学期' ? '1' : '2'
  if (choices[field])
    return (
      choices[field].find((x) => x.includes(value))?.[0] ||
      suggestedFields({ [field]: value }, [field]).fields[field] ||
      ''
    )
  if (/^(?:duration|lessonCount|year|period)$/.test(field))
    return (
      value
        .replace(/^(?:一共|每次|连上|连排|从)/, '')
        .replace(/(?:开始|就行|吧)$/, '')
        .replace(/[一二三四五六七八九十两]/, (x) =>
          x === '两' ? '2' : String('一二三四五六七八九十'.indexOf(x) + 1),
        )
        .match(/^(?:第|共)?\s*(\d+)\s*(?:年|节|学时)?$/)?.[1] || ''
    )
  if (field === 'name' || field === 'teacher' || field === 'displayName') {
    if (/^(?:姓名|教师姓名|名称|名字|课程名|班级)/.test(value) && !/(?:是|叫)/.test(value))
      return ''
    if (
      /工号|职称|[？?！!]|能否|想要|有几|下学期|本学期|统计|查询|调课|排课|导出|老师的|的课|查一下|看看/.test(
        value,
      )
    )
      return ''
  }
  if (
    /^(?:name|teacher|classGroup|username|displayName)$/.test(field) &&
    !mutation.test(value) &&
    !/[，,；;：:]/.test(value)
  )
    return value
      .replace(
        /^(?:他|她|这位老师|他的名字|她的名字|姓名|名字|课程名称|班级|老师|教师)?(?:是|叫)/,
        '',
      )
      .slice(0, 100)
  return ''
}
