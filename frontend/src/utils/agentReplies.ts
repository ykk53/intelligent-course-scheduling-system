import type { AgentChoice, AgentChoiceInput } from '@/api/services/agent.service'

type Topic = {
  goal: string
  term?: string
  fields?: Record<string, string>
  fileName?: string
  subject?: string
}
export function describe(h: Topic) {
  const parts = [
    h.subject,
    h.fields?.name,
    h.fields?.teacher,
    h.fields?.classGroup,
    h.fields?.number,
    h.fields?.displayName,
    h.fields?.username,
    h.fileName,
    h.term,
  ]
  const extras = [...new Set(parts.filter((s): s is string => !!s && !h.goal.includes(s)))]
  return h.goal + (extras.length ? '（' + extras.join('、') + '）' : '')
}
const clean = (text: string) => text.trim().replace(/[，,。！!\s]/g, '')
export const agree = (text: string) =>
  /^(?:好|好的|可以|可以的|没问题|没错|对|是|是的|对的|行|嗯|嗯嗯|确定|确认|同意|没错就是这个|就是这个|是这个|就这个|就这样|就按这个|就按这个来|就按你说的来|就这么办|就这么做|按这个来|就这么定了)(?:的|了|啊|吧|呀)?$/.test(
    clean(text),
  )
export const decline = (text: string) =>
  /^(?:不|不用|不需要|不了|不行|不要|不是|不是这个|取消|算了|停止|取消本次|取消执行|不要了|不执行|别做了|不做了|别继续|先不弄|先不用|暂时不用|先不做|先不要|先别|不用继续|先放着|以后再说|再等等)(?:了|吧|啦)?$/.test(
    clean(text),
  )
export const continueWork = (text: string) =>
  /^(?:(?:是的?|对的?|好的?|可以|嗯|行|确认|请|那就|帮我|接着|那你|麻烦你|就))*?(?:继续|接着|接着做|接着弄|接着处理|恢复)(?:上次的?|之前的?|刚才的?)?(?:做|弄|处理|办|吧|下去|进行|执行|的事|任务|那个|工作|做吧|处理吧|弄吧|就行)*$/.test(
    clean(text),
  )
// Positive responses only have meaning in the context of the immediately preceding preview.
export function consent(text: string) {
  return (
    agree(text) ||
    /^(?:(?:是的?|对|好的?|可以|嗯|行|请|那就|确认|确定|同意|麻烦你|帮我|直接|现在|就|按这个方案|按这个|按上面|按这样|照这个|这样|照这样|就这么|按你说的|把它))*(?:执行|保存|保存下来|保存并发布|应用|采用|发布|写入|提交|登记|添加|创建|删掉|删除|导入|更新|修改|安排|排吧|办|做|操作|生效|记住)(?:一下|吧|了|就行|下来|进去|到系统里|到系统中)?$/.test(
      clean(text),
    )
  )
}
function normal(s: string) {
  return clean(s)
    .replace(/老师|师资/g, '教师')
    .replace(/添加|新建|登记|创建|录入|加个|加一位/g, '新增')
    .replace(/上传/g, '导入')
    .replace(/导进去/g, '导入')
    .replace(/排课/g, '试排')
    .replace(
      /接着|确认|继续|恢复|之前|上次|刚才|前面|那个|那件|先前|刚刚|刚那|这件|的事|帮我|让我|回到|看看|查看|打开|处理|麻烦|还是|我要|请|的|吧|了|个|那|想|先|再|做|给|把|「|」|“|”/g,
      '',
    )
}
export function findTopics<T extends Topic>(list: T[], text: string) {
  const key = normal(text)
  if (key.length < 2) return []
  const ranked = list.map((h) => {
    const desc = normal(describe(h))
    if (!desc) return { h, score: 0 }
    let score = 0
    for (let i = 1; i < key.length; i++) if (desc.includes(key.slice(i - 1, i + 1))) score++
    if (desc === key) score += 2
    return { h, score }
  })
  const top = Math.max(...ranked.map((x) => x.score))
  return top > 0 ? ranked.filter((x) => x.score === top).map((x) => x.h) : []
}
export function refersBack(text: string) {
  return (
    /(?:继续|接着|回到|恢复|刚才|之前|上次|先前|刚刚|未完成|没做完|没办完|没弄完|暂停的|暂存|那件事)/.test(
      text,
    ) && !/^(?:查询|统计|为什么|怎么|如何|不想|别|不用|不要)|[?？]/.test(text)
  )
}
export function choiceReply(
  choice: AgentChoice,
  text: string,
  previous = '',
): AgentChoiceInput | string | undefined {
  if (/[?？]|不要|不想|不行|能否|换个话题|先查|导入|新增|统计|删除|为什么|怎么/.test(text)) return
  if (choice.kind === 'slots') {
    const day = text.match(/(?:周|星期|礼拜)([一二三四五])/)
    const period = text.match(/第?([一二三四五六七八九十]|\d+)(?:节|大节)/)
    if (!day && !period) return
    const lastDay = previous.match(/(?:周|星期|礼拜)([一二三四五])/)
    const selectedDay = day || lastDay
    const index = selectedDay ? '一二三四五'.indexOf(selectedDay[1]!) + 1 : 0
    const start = period ? Number(period[1]) || '一二三四五六七八九十'.indexOf(period[1]!) + 1 : 0
    const matches = choice.options.filter((option) =>
      option.moves.some((m) => (!index || m.targetDay === index) && (!start || m.start === start)),
    )
    if (matches.length !== 1)
      return matches.length
        ? index
          ? '有几个时间都符合。你想从哪一节开始？'
          : '有几个时间都符合。你想安排在周几？'
        : '我没找到这个时间的备选，你想换到哪天、从哪一节开始？'
    return { kind: 'slots', batch: choice.batch, index: matches[0]!.index }
  }
  const ids = new Set<number>()
  const names = new Set(choice.tasks.filter((t) => text.includes(t.name)).map((t) => t.name))
  if (!names.size && previous) {
    for (const task of choice.tasks) if (previous.includes(task.name)) names.add(task.name)
  }
  for (const name of names) {
    const items = choice.tasks.filter((t) => t.name === name)
    const exact = matchTargets(
      items.map((t) => ({
        ...t,
        name: [t.teachingClass, t.teacher, t.kind].filter(Boolean).join(' · '),
      })),
      text,
    )
    if (!exact.length && !text.includes(name)) return
    const matches = exact.length ? exact : items
    if (
      matches.length > 1 &&
      !matches.every((t) => t.partnerId && matches.some((m) => m.id === t.partnerId))
    )
      return '有几门课都叫“' + name + '”，你说的是哪个班、哪位老师的课？'
    for (const task of matches) ids.add(task.id)
  }
  if (!ids.size) return
  for (const id of ids) {
    const item = choice.tasks.find((x) => x.id === id)
    if (!item) return '这门课绑定的另一门课不在待排范围里，请先核对参排设置。'
    if (item.partnerId) ids.add(item.partnerId)
  }
  if (ids.size > choice.limit)
    return '这次最多能一起补入 ' + choice.limit + ' 门课。你想先安排哪几门？'
  return { kind: 'pool', batch: choice.batch, ids: [...ids] }
}
// Match literal names before trying a surname. An ambiguous match is a question, never a choice.
export function matchTargets<T extends { name: string }>(items: T[], text: string) {
  const exact = items.filter((item) => item.name === text)
  if (exact.length) return exact
  const teacher = text.match(/([\u4e00-\u9fa5]{1,4})老师/)?.[1]
  const scored = items.map((item) => {
    const words = item.name.split(' · ').filter(Boolean)
    const score = words.reduce((sum, name) => {
      if (text.includes(name)) return sum + name.length + 1
      if (teacher && (name.startsWith(teacher) || teacher.endsWith(name))) return sum + 1
      return sum
    }, 0)
    return { item, score }
  })
  const best = Math.max(0, ...scored.map((x) => x.score))
  return best ? scored.filter((x) => x.score === best).map((x) => x.item) : []
}

// Keep signed server payloads intact. Only adapt legacy UI directions when rendering.
export function conversationCopy(text: string) {
  return text
    .replace(/请核对后使用确认按钮执行。/g, '')
    .replace(/请核对后点击确认；目前尚未执行。/g, '还没有修改课表。')
    .replace(/完成后请查看原生方案卡并点击确认按钮/g, '算好后我会把方案发在这里，等你确认')
    .replace(/请查看完整原生方案卡，确认前不会修改课表/g, '请先核对方案，确认前不会修改课表')
    .replace(/选定后仍须预览和按钮确认/g, '选好时间后我会给你看预览，等你确认')
}

// A conversational acknowledgement is never sufficient to authorize a write.
export function explicitWrite(text: string, action: string) {
  const value = clean(text)
  if (!value || value.length > 120 || /[\?？]|不|别|先等|暂|再说|如果|能否|是否|还没/.test(value))
    return false
  const save = '保存|写入|提交|保存修改|保存变更|保存到系统里|保存到系统'
  const specific: Record<string, string> = {
    TEACHER_CREATE: '登记|添加|创建|添加教师|新增教师' + '|' + save,
    COURSE_CREATE: '添加|创建|添加课程|新增课程' + '|' + save,
    SEMESTER_CREATE: '添加|创建|添加学期|新增学期' + '|' + save,
    USER_CREATE: '创建|创建账号|新增账号' + '|' + save,
    TEACHER_UPDATE: '修改|更新|修改教师' + '|' + save,
    COURSE_UPDATE: '修改|更新|修改课程' + '|' + save,
    POSITION_SAVE: '安排|移动|调整|调课' + '|' + save,
    DRAFT_SAVE: '保存草稿' + '|' + save,
    POSITION_DELETE: '移回待排池|移回待排',
    PUBLISH: '发布|保存并发布|应用并发布|发布课表|发布这版课表',
    IMPORT: '覆盖导入|替换并导入|导入教学任务|覆盖教学任务|覆盖现有教学任务',
    PUBLIC_IMPORT: '导入|覆盖导入|导入公共课表?',
    HISTORY_IMPORT: '导入|覆盖导入|导入历史课表',
    USER_ROLE: '变更角色|修改角色|调整角色',
    USER_UPDATE: '修改账号|更新账号',
    RULES: '保存规则|更新规则|修改规则|保存排课规则',
    SEMESTER_CURRENT: '切换学期|切换当前学期',
    REMEMBER: '记住|保存偏好',
    FORGET: '忘记|删除偏好|清除偏好',
    MOVE: '调课|调整|移动|应用调课|按这个时间调课|按这个时间调整',
    OPTIMIZE: '应用|应用方案|应用这个方案|保存课表|应用并保存',
    RESTORE: '恢复|恢复课表|恢复原课表|恢复优化前已保存课表',
  }
  const verb = Object.prototype.hasOwnProperty.call(specific, action)
    ? specific[action]
    : action.endsWith('_DELETE')
      ? '删除|删掉|移除'
      : save
  return new RegExp(
    '^(?:(?:是的?|对|好的?|嗯|行|可以|确认|确定|同意|请|麻烦你|帮我|直接|现在|就|按这个方案|按这个|按上面|按这样|照这个|这样|照这样|按你说的|把它|按预览|按这版))*(?:' +
      verb +
      ')(?:一下|吧|了|就行|下来|进去)?$',
  ).test(value)
}
export function confirmationQuestion(action: string) {
  if (action === 'POSITION_DELETE') return '确定要把这门课移回待排池吗？'
  if (action.endsWith('_DELETE'))
    return '删除后可能无法恢复。你确定要删除预览中的这条记录吗？请明确告诉我是否删除。'
  switch (action) {
    case 'PUBLISH':
      return '这会保存课表并发布新版本。确定要发布这版课表吗？'
    case 'IMPORT':
      return '导入教学任务会替换原有任务并清理关联课表、方案和导出记录。确定要覆盖导入吗？'
    case 'PUBLIC_IMPORT':
    case 'HISTORY_IMPORT':
      return '核对文件和影响范围后，要导入这份课表吗？'
    case 'RULES':
      return '这会影响全系统排课。你确定要保存排课规则吗？'
    case 'USER_ROLE':
      return '你确定要变更角色吗？'
    case 'USER_UPDATE':
      return '请核对账号和启用状态。确定要修改账号吗？'
    case 'SEMESTER_CURRENT':
      return '你确定要切换当前学期吗？'
    case 'REMEMBER':
      return '要我记住这个偏好吗？'
    case 'FORGET':
      return '确定要删除偏好吗？'
    case 'MOVE':
      return '要按上面的时间调课吗？'
    case 'OPTIMIZE':
      return '需要我应用这个方案吗？'
    default:
      return '现在要把这些变更保存到系统里吗？'
  }
}
