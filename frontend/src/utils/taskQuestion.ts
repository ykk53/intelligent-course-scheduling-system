import type { Artifact, TaskInput } from '@/api/services/task.service'

export interface CourseClarification {
  text: string
  revision: number
  hash: string
  choices: number[]
  index: number
  selected: number[]
}
type Question = { answer: string; clarification?: CourseClarification } | { simulation: TaskInput }
const days = ['周一', '周二', '周三', '周四', '周五']

function normalizePeriod(text: string) {
  return text
    .replace(/星期([一二三四五])/g, '周$1')
    .replace(/第([一二三四五六七八九十]{1,3})节/g, (all, n: string) => {
      const units = '零一二三四五六七八九'
      if (!/^(?:[一二]?十[一二三四五六七八九]?|[一二三四五六七八九])$/.test(n)) return all
      const [a, b] = n.split('十')
      return (
        '第' +
        (b === undefined
          ? units.indexOf(n)
          : 10 * units.indexOf(a || '一') + units.indexOf(b || '零')) +
        '节'
      )
    })
}

/** Only read from a single artifact. Free text can never create a variant or carry approval. */
export function taskQuestion(
  text: string,
  artifact?: Artifact,
  pending?: CourseClarification,
): Question | undefined {
  const candidate = artifact?.candidates[0]
  const selected: number[] = []
  const labels = (p: NonNullable<typeof candidate>['placements'][number]) => {
    const teacher = artifact?.policy?.courses[p.courseId]?.teacher
    const when = p.day + '第' + p.startUnit + '节'
    const parts = [
      p.className,
      p.day,
      when,
      p.className + when,
      teacher,
      teacher && teacher + '老师',
      teacher && teacher + '老师的' + p.className,
    ]
    return parts.filter((item): item is string => !!item)
  }
  function weekLabel(text: string) {
    return text
      .replace(/\s/g, '')
      .replace(/^第/, '')
      .replace(/(?:周)?(?:至|到|~|—)/g, '-')
      .replace(/，|、/g, ',')
  }
  if (
    pending &&
    artifact &&
    candidate &&
    pending.revision === artifact.revision &&
    pending.hash === candidate.hash
  ) {
    const words = normalizePeriod(text)
      .trim()
      .replace(/^(?:是|我说的是|我指的是|就选|选)/, '')
      .replace(/(?:的?那[门节个]|的)?[。！!]*$/, '')
    const matching = candidate.placements.filter((p) => {
      if (!pending.choices.includes(p.courseId)) return false
      const weeks = artifact.policy?.courses[p.courseId]?.weeks
      return (
        labels(p).includes(words) ||
        !!(weeks && words.includes('周') && weekLabel(words) === weekLabel(weeks))
      )
    })
    const ids = [...new Set(matching.map((p) => p.courseId))]
    if (ids.length > 1) {
      const weeks = [
        ...new Set(ids.map((id) => artifact.policy?.courses[id]?.weeks).filter(Boolean)),
      ]
      return {
        answer:
          weeks.length > 1
            ? '这些课的上课周次不同，有' + weeks.join('、') + '。你说的是哪几周上的课？'
            : '还有几门课都符合。可以再补充班级、老师或原上课时间吗？',
        clarification: { ...pending, choices: ids },
      }
    }
    if (ids.length === 1) {
      text = pending.text
      selected.push(...pending.selected)
      selected[pending.index] = ids[0]!
    }
  }
  const value = normalizePeriod(text)
    .trim()
    .replace(/[。？?！!]$/, '')

    .trim()
  const move = value.match(
    /^(?:如果|模拟|试试)?(?:把|将)?(.+?)(?:换到|调到|移到|放到|改到|挪到)(?:周|星期)([一二三四五])第?(\d{1,2})节(?:开始)?(?:会怎样|会怎么样|呢|可以吗|行吗|是否可行)?$/,
  )
  const swap = value.match(
    /^(?:如果|模拟|试试)?(?:把|将)?(.+?)(?:和|与)(.+?)(?:互换|交换|对调)(?:位置|课位)?(?:会怎样|会怎么样|呢|可以吗|行吗|是否可行)?$/,
  )
  const why = value.match(
    /^(?:为什么|为何)(?:把|将)?(.+?)(?:会|被)?(?:安排在|排在|排到|放在|放到|在)(?:周|星期)([一二三四五])(?:上午|下午|晚上|第?\d{1,2}节)?$/,
  )
  if (!move && !swap && !why) {
    if (
      /^(?:如果|模拟|为什么|为何)/.test(value) &&
      /(?:调到|排在|移到|对调|交换|换到|改到|放到|排到)/.test(value)
    )
      return {
        answer: '你想把哪门课调到什么时候？比如“高等数学挪到周三第三节可以吗？”',
      }
    return
  }
  if (!artifact || !candidate)
    return { answer: '当前修订还没有候选，试排完成后可查看依据和模拟课位。' }
  const lookup = (raw: string, index: number) => {
    const label = raw.trim()
    const id = label.match(/^(?:课程(?:编号)?\s*#?|#)(\d+)$/)
    const found = candidate.placements.filter((p) => {
      if (selected[index] != null) return p.courseId === selected[index]
      if (id) return p.courseId === Number(id[1])
      const name = artifact.names[p.courseId]
      if (!name) return false
      return (
        name === label ||
        labels(p).some((key) => label === key + '的' + name || label === key + name)
      )
    })
    const choices = [...new Set(found.map((p) => p.courseId))]
    if (!found[0])
      return { answer: '这版课表里没找到“' + label + '”。可以告诉我课表上的课程全名吗？' }
    if (choices.length > 1) {
      const options = found
        .slice(0, 6)
        .map((p) =>
          [
            p.className,
            artifact.policy?.courses[p.courseId]?.teacher,
            artifact.policy?.courses[p.courseId]?.weeks,
            p.day + '第' + p.startUnit + '节',
          ]
            .filter(Boolean)
            .join(' '),
        )
      return {
        answer:
          '有几门同名课程。你说的是哪一门？可以告诉我班级、老师或原来的上课时间。\n' +
          options.join('\n'),
        clarification: {
          text,
          revision: artifact.revision,
          hash: candidate.hash,
          choices,
          index,
          selected: [...selected],
        },
      }
    }
    return found[0]
  }
  const first = lookup((move ?? swap ?? why)![1]!, 0)
  if ('answer' in first) return first
  if (why) {
    const detail = artifact.policy?.courses[first.courseId]
    const summary = [
      first.className +
        '的' +
        artifact.names[first.courseId] +
        ' 实际排在' +
        first.day +
        '第' +
        first.startUnit +
        '–' +
        (first.startUnit + first.span - 1) +
        '节',
      detail?.protection,
      ...(detail?.checks ?? []),
      candidate.validation,
    ]
    return {
      answer:
        summary.filter(Boolean).join('。') +
        '。这些是本版核验记录，无法据此推断唯一选址原因。可指定另一个时段模拟。',
    }
  }
  if (swap) {
    const other = lookup(swap[2]!, 1)
    if ('answer' in other) return other
    if (other.courseId === first.courseId) return { answer: '请指定两门不同的课程。' }
    return {
      simulation: { action: 'QUESTION', courseId: first.courseId, swapCourseId: other.courseId },
    }
  }
  const period = Number(move![3])
  if (period < 1 || period > (artifact.policy?.periods ?? 18))
    return { answer: '起始节次超出当前修订的排课范围。' }
  return {
    simulation: {
      action: 'QUESTION',
      courseId: first.courseId,
      day: days.indexOf('周' + move![2]) + 1,
      period,
    },
  }
}
