<script setup lang="ts">
import { trialGaps } from '@/utils/trialGaps'
import { csvCell } from '@/utils/operationFields'
import { computed, ref, watch } from 'vue'
import type { AgentTask, Artifact, TaskInput } from '@/api/services/task.service'
import type { OptimizationPosition } from '@/api/services/optimization.service'

const props = defineProps<{
  task: AgentTask
  artifact?: Artifact
  other?: Artifact
  busy: boolean
  editable?: boolean
  conversation?: boolean
}>()
const emit = defineEmits<{
  question: [input: TaskInput]
  variant: [input: TaskInput]
  locate: [id: number]
  compare: [revision: number]
}>()
const candidate = computed(() => props.artifact?.candidates[0])
const gaps = computed(() =>
  candidate.value
    ? trialGaps(candidate.value.placements, props.artifact?.policy, candidate.value.after.gaps)
    : [],
)
function neighbours(ids: number[]) {
  const data = props.artifact
  return ids
    .map((id) =>
      [data?.names[id] || '#' + id, data?.policy?.courses[id]?.protection]
        .filter(Boolean)
        .join(' · '),
    )
    .join('、')
}
const comparison = computed(() => props.other?.candidates[0])
const others = computed(() =>
  props.task.checkpoints.filter((p) => p.candidate && p.revision !== props.task.revision),
)
const groups = computed(() => [
  { title: '已保存课表', rows: candidate.value?.formalChanges ?? [] },
  { title: '实际课节', rows: candidate.value?.actualSynchronization ?? [] },
  { title: '发布版本', rows: candidate.value?.publishedSynchronization ?? [] },
])
const scope = ref('')
const classPicker = ref<HTMLSelectElement>()
function showClass(name: string) {
  scope.value = name
  classPicker.value?.focus()
  classPicker.value?.scrollIntoView?.({ block: 'center' })
}
const courseId = ref<number>()
const day = ref(3),
  period = ref(1)
const swap = ref<number>()
const selected = ref<number[]>([])
const search = ref('')
const evidence = computed(() =>
  courseId.value ? props.artifact?.policy?.courses[courseId.value] : undefined,
)
const policyFacts = computed(
  () => props.artifact?.policy?.facts.filter((line) => line.includes(search.value.trim())) ?? [],
)
const swapChoices = computed(() =>
  [...new Map(candidate.value?.placements.map((p) => [p.courseId, p])).values()].filter(
    (p) => p.courseId !== courseId.value,
  ),
)
const move = computed<TaskInput>(() =>
  swap.value
    ? { courseId: courseId.value, swapCourseId: swap.value }
    : { courseId: courseId.value, day: day.value, period: period.value },
)
watch([courseId, () => props.artifact], () => {
  swap.value = undefined
})
watch([() => props.other, () => props.artifact], () => {
  selected.value = []
})
const classes = computed(() => Object.keys(candidate.value?.after.dailyLoads ?? {}))
const positions = computed(
  () =>
    candidate.value?.placements
      .filter((p) => p.className === scope.value)
      .sort((a, b) => a.day.localeCompare(b.day, 'zh') || a.startUnit - b.startUnit) ?? [],
)
watch(
  classes,
  (names) => {
    scope.value = names[0] || ''
  },
  { immediate: true },
)
watch(scope, () => {
  courseId.value = undefined
})
function pos(p: OptimizationPosition | null) {
  return p ? p.day + '第' + p.startUnit + '–' + (p.startUnit + p.span - 1) + '节' : '待排'
}
const filters: Record<string, string> = {
  MISSING_TEACHER: '缺教师',
  SCHEDULED: '已排',
  PENDING: '待排',
  IN_SCOPE: '参排',
  EXCLUDED: '已排除',
}
const groupNames: Record<string, string> = { CLASS: '班级', TEACHER: '教师', COURSE: '课程' }
const days = ['周一', '周二', '周三', '周四', '周五']
const teacherLoads = computed(() => {
  const rows = new Map<string, number[]>()
  const seen = new Set<number>()
  for (const p of candidate.value?.placements ?? []) {
    if (seen.has(p.courseId)) continue
    seen.add(p.courseId)
    const teacher = props.artifact?.policy?.courses[p.courseId]?.teacher || '未登记'
    const load = rows.get(teacher) ?? [0, 0, 0, 0, 0]
    const index = days.indexOf(p.day)
    if (index >= 0) load[index] = (load[index] ?? 0) + p.span
    rows.set(teacher, load)
  }
  return [...rows].sort(([a], [b]) => a.localeCompare(b, 'zh'))
})
function downloadReport() {
  const task = props.task
  const data = props.artifact
  const output: unknown[][] = [
    ['学期', task.semesterCode, '任务', task.id, '修订', task.revision],
    ['目标', task.goal],
  ]
  if (task.report) {
    output.push(['课程编号', '课程', '教师', '班级', '参排', '已排', '默认连排节数'])
    for (const p of task.report.rows)
      output.push([
        p.courseId,
        p.course,
        p.teacher,
        p.classes.join('、'),
        p.participating ? '是' : '否',
        p.scheduled ? '是' : '否',
        p.span,
      ])
  } else if (data && candidate.value) {
    output.push(
      ['工作区候选', candidate.value.label, '评分版本', data.scoreVersion, '基线', data.baseline],
      ['课程编号', '课程', '教师', '班级', '周次', '星期', '起始节', '节数'],
    )
    for (const p of candidate.value.placements) {
      const course = data.policy?.courses[p.courseId]
      output.push([
        p.courseId,
        data.names[p.courseId],
        course?.teacher,
        p.className,
        course?.weeks,
        p.day,
        p.startUnit,
        p.span,
      ])
    }
    output.push(
      [],
      ['教师课块节数（合班去重）', ...days],
      ...teacherLoads.value.map(([name, row]) => [name, ...row]),
    )
    output.push([], ['要求', '证据', '核验指标', '数量', '适用总量'])
    for (const rule of data.report)
      output.push([
        rule.ruleId,
        rule.evidence.join('、'),
        rule.metricName,
        rule.metric,
        rule.totalUnits,
      ])
  } else return
  const text = output.map((row) => row.map(csvCell).join(',')).join('\r\n')
  const link = document.createElement('a')
  link.href = URL.createObjectURL(new Blob(['\uFEFF', text], { type: 'text/csv;charset=utf-8' }))
  link.download = (task.report ? '教学任务报告' : '工作区候选') + '-R' + task.revision + '.csv'
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 1000)
}
const positionDiff = computed(() => {
  if (!comparison.value || !candidate.value) return []
  const before = new Map(comparison.value.placements.map((p) => [p.courseId, p]))
  const after = new Map(candidate.value.placements.map((p) => [p.courseId, p]))
  return Array.from(new Set([...before.keys(), ...after.keys()]))
    .filter((id) => pos(before.get(id) ?? null) !== pos(after.get(id) ?? null))
    .map((id) => ({ id, before: pos(before.get(id) ?? null), after: pos(after.get(id) ?? null) }))
})
defineExpose({ downloadReport })
</script>

<template>
  <div v-if="task.report && task.plan">
    <h3>教学任务汇总</h3>
    <el-button v-if="!conversation" link type="primary" @click="downloadReport"
      >导出分析报告</el-button
    >
    <p>
      按{{ groupNames[task.plan.groupBy] }}汇总 · {{ task.report.rows.length }} /
      {{ task.report.examined }} 项
    </p>
    <p>
      {{
        [
          ...task.plan.filters.map((k) => filters[k]),
          task.plan.teacher,
          task.plan.course,
          task.plan.className,
        ]
          .filter(Boolean)
          .join(' · ') || '全部有效课程'
      }}。合班任务在各班分别计数。
    </p>
    <details open>
      <summary>分组统计</summary>
      <table>
        <tbody>
          <tr v-for="(n, name) in task.report.counts" :key="name">
            <td>{{ name }}</td>
            <td>{{ n }} 项</td>
          </tr>
        </tbody>
      </table>
    </details>
    <table>
      <thead>
        <tr>
          <th>课程{{ conversation ? '' : ' · 定位原页面' }}</th>
          <th>班级</th>
          <th>教师</th>
          <th>状态</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="r in task.report.rows" :key="r.courseId">
          <td>
            <span v-if="conversation">{{ r.course }} #{{ r.courseId }}</span>
            <el-button v-else link type="primary" @click="emit('locate', r.courseId)"
              >{{ r.course }} #{{ r.courseId }}</el-button
            >
          </td>
          <td>{{ r.classes.join('、') || '未登记' }}</td>
          <td>{{ r.teacher || '未分配' }}</td>
          <td>{{ !r.participating ? '排除' : r.scheduled ? '已排' : '待排' }}</td>
        </tr>
      </tbody>
    </table>
  </div>
  <div v-else-if="artifact && candidate">
    <h3>R{{ artifact.revision }} · {{ candidate.label }}</h3>
    <el-button v-if="!conversation" link type="primary" @click="downloadReport"
      >导出候选与核验报告</el-button
    >
    <p>{{ candidate.validation }} · {{ (artifact.elapsedMillis / 1000).toFixed(1) }} 秒</p>
    <p>
      基线 {{ artifact.baseline.slice(0, 10) }} · 评分版本 {{ artifact.scoreVersion }} · 影响
      {{ candidate.affectedClasses.length }} 个班级、{{ candidate.affectedTeachers.length }} 位教师
    </p>
    <details v-if="artifact.policy">
      <summary>本次排课规则 · {{ task.semesterCode }} · 版本 {{ artifact.policy.version }}</summary>
      <p>来源为当前修订的规则快照与原生评分策略。正式设置变化后需重新试排。</p>
      <el-input
        v-if="!conversation"
        v-model="search"
        placeholder="查找规则，例如重合、连排、导入"
        maxlength="50"
        clearable
      />
      <p v-for="fact in policyFacts" :key="fact">{{ fact }}</p>
      <p v-if="!policyFacts.length">快照中未找到匹配规则。</p>
    </details>
    <p v-if="artifact.missingTeachers" class="warning">
      本学期有 {{ artifact.missingTeachers }} 项未分配教师，无法核对其真实教师冲突。
    </p>
    <details v-if="artifact.overlap.units" open class="warning">
      <summary>
        班级重合 {{ artifact.overlap.units }} 节，其中已接受的公共课重合
        {{ artifact.overlap.acceptedPublicUnits }} 节
      </summary>
      <p v-for="(d, i) in artifact.overlap.details" :key="i">
        {{ d.className }} · {{ days[d.dayOfWeek - 1] }}第{{ d.startUnit }}–{{ d.endUnit }}节 ·
        {{ d.firstCourse }} / {{ d.secondCourse }}
      </p>
      <p v-if="artifact.overlap.truncated">仅列出前 20 处重合</p>
    </details>
    <label v-if="!conversation && others.length"
      >对比修订
      <select
        aria-label="对比修订"
        :value="other?.revision || 0"
        @change="emit('compare', Number(($event.target as HTMLSelectElement).value))"
      >
        <option :value="0">选择历史候选</option>
        <option v-for="cp in others" :key="cp.revision" :value="cp.revision">
          R{{ cp.revision }} · {{ cp.goal.slice(0, 20) }}
        </option>
      </select>
    </label>
    <p
      v-if="
        other &&
        (other.baseline !== artifact.baseline || other.scoreVersion !== artifact.scoreVersion)
      "
    >
      基线或规则版本不同，仅展示各自数据与位置差异。
    </p>
    <table>
      <thead>
        <tr>
          <th>方案</th>
          <th>已排项</th>
          <th>班级课时</th>
          <th>空档</th>
          <th>晚课</th>
        </tr>
      </thead>
      <tbody>
        <tr>
          <td>已保存</td>
          <td>{{ candidate.before.taskCount }}</td>
          <td>{{ candidate.before.totalUnits }}</td>
          <td>{{ candidate.before.gaps }}</td>
          <td>{{ candidate.before.eveningUnits }}</td>
        </tr>
        <tr v-if="comparison && other">
          <td>R{{ other.revision }}</td>
          <td>{{ comparison.after.taskCount }}</td>
          <td>{{ comparison.after.totalUnits }}</td>
          <td>{{ comparison.after.gaps }}</td>
          <td>{{ comparison.after.eveningUnits }}</td>
        </tr>
        <tr>
          <td>R{{ artifact.revision }}</td>
          <td>{{ candidate.after.taskCount }}</td>
          <td>{{ candidate.after.totalUnits }}</td>
          <td>{{ candidate.after.gaps }}</td>
          <td>{{ candidate.after.eveningUnits }}</td>
        </tr>
      </tbody>
    </table>
    <details v-if="candidate.after.gaps">
      <summary>班级空档明细 · 共 {{ candidate.after.gaps }} 节</summary>
      <p v-if="!gaps">当前快照无法复核空档位置，请查看班级课表。</p>
      <template v-else>
        <p>只计算同一班级在同一天、同一时段内两门课之间的空节。</p>
        <article v-for="(gap, index) in gaps" :key="index">
          <strong
            >{{ gap.className }} · {{ gap.day }}第
            {{ gap.start === gap.end ? gap.start : gap.start + '–' + gap.end }} 节</strong
          >
          <p>前一节 · {{ neighbours(gap.before) }}</p>
          <p>后一节 · {{ neighbours(gap.after) }}</p>
          <el-button v-if="!conversation" link type="primary" @click="showClass(gap.className)"
            >查看该班课表</el-button
          >
        </article>
      </template>
    </details>
    <details v-if="comparison">
      <summary>两版位置差异 · {{ positionDiff.length }} 项</summary>
      <p v-for="p in positionDiff" :key="p.id">
        <label>
          <input
            v-if="
              editable &&
              other?.baseline === artifact.baseline &&
              p.before !== '待排' &&
              p.after !== '待排'
            "
            v-model="selected"
            type="checkbox"
            :value="p.id"
            :disabled="selected.length >= 200 && !selected.includes(p.id)"
          />
          {{ artifact.names[p.id] || other?.names[p.id] }} #{{ p.id }} · {{ p.before }} →
          {{ p.after }}
        </label>
      </p>
      <div v-if="editable && other && selected.length">
        <p>
          勾选的 {{ selected.length }} 门沿用 R{{ other.revision }}
          位置，其他课程及全部要求保留当前版本，核验通过后新建修订。
        </p>
        <el-button
          :disabled="busy"
          @click="
            emit('variant', {
              action: 'VARIANT',
              checkpointId: other.revision,
              sourceCourseIds: [...selected],
            })
          "
          >核验并组合候选</el-button
        >
      </div>
    </details>
    <details v-for="g in groups" :key="g.title" :open="g.title === '已保存课表'">
      <summary>{{ g.title }}变更 · {{ g.rows.length }} 项</summary>
      <div class="changes">
        <table v-if="g.rows.length">
          <tbody>
            <tr v-for="p in g.rows" :key="p.courseId">
              <td>
                {{ p.name }} #{{ p.courseId }}<br />{{ p.classes.join('、') }} ·
                {{ p.teacher || '未分配教师' }}
              </td>
              <td>{{ pos(p.before) }} → {{ pos(p.after) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </details>
    <details v-if="artifact.policy">
      <summary>教师和班级课时分布</summary>
      <p>按周课表的课块节数统计，教师合班课只计一次，各班分别计入。未按教学周展开。</p>
      <table>
        <thead>
          <tr>
            <th>教师</th>
            <th v-for="dayName in days" :key="dayName">{{ dayName }}</th>
            <th>合计</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="[teacher, load] in teacherLoads" :key="teacher">
            <td>{{ teacher }}</td>
            <td v-for="(n, i) in load" :key="i">{{ n }}</td>
            <td>{{ load.reduce((a, b) => a + b, 0) }}</td>
          </tr>
        </tbody>
      </table>
      <table>
        <thead>
          <tr>
            <th>班级</th>
            <th v-for="dayName in days" :key="dayName">{{ dayName }}</th>
            <th>合计</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(load, name) in candidate.after.dailyLoads" :key="name">
            <td>{{ name }}</td>
            <td v-for="(n, i) in load" :key="i">{{ n }}</td>
            <td>{{ load.reduce((a, b) => a + b, 0) }}</td>
          </tr>
        </tbody>
      </table>
    </details>
    <details v-if="artifact.report.length" open>
      <summary>要求核验</summary>
      <p v-for="r in artifact.report" :key="r.ruleId">
        {{ r.priorityClass === 'MUST' ? '必须' : '偏好' }} · {{ r.evidence.join('、') }} ·
        {{ r.totalUnits ? r.metricName + ' ' + r.metric + ' / ' + r.totalUnits : '不适用' }}
      </p>
    </details>
    <template v-if="!conversation"
      ><h3>查看课表与模拟移动</h3>
      <select ref="classPicker" v-model="scope" aria-label="查看班级">
        <option v-for="name in classes" :key="name">{{ name }}</option>
      </select>
      <table>
        <tbody>
          <tr v-for="d in days" :key="d">
            <th>{{ d }}</th>
            <td>
              <button
                v-for="p in positions.filter((v) => v.day === d)"
                :key="p.courseId"
                :class="{ chosen: p.courseId === courseId }"
                @click="courseId = p.courseId"
              >
                {{ p.startUnit }}–{{ p.startUnit + p.span - 1 }} 节 ·
                {{ artifact.names[p.courseId] }}
              </button>
            </td>
          </tr>
        </tbody>
      </table>
      <div v-if="courseId && evidence">
        <h4>{{ artifact.names[courseId] }} #{{ courseId }} · 位置依据</h4>
        <p>
          {{ evidence.teacher || '未分配教师' }} · {{ evidence.weeks || '未登记周次' }} ·
          {{ evidence.protection }}
        </p>
        <p v-for="line in evidence.checks" :key="line">{{ line }}</p>
        <p>本位置已通过当前修订的硬约束检查。不能据此判断它是唯一可行位置。</p>
      </div>
      <div v-if="courseId && !task.undo" class="simulation">
        <select v-model="swap" aria-label="移动或交换">
          <option :value="undefined">单独移动</option>
          <option v-for="p in swapChoices" :key="p.courseId" :value="p.courseId">
            与 {{ artifact.names[p.courseId] }} #{{ p.courseId }} 交换 · {{ pos(p) }}
          </option>
        </select>
        <template v-if="!swap">
          <select v-model="day" aria-label="目标星期">
            <option v-for="(d, i) in days" :key="d" :value="i + 1">{{ d }}</option>
          </select>
          <input
            v-model.number="period"
            aria-label="起始节次"
            type="number"
            min="1"
            :max="artifact.policy?.periods || 18"
          />
          节
        </template>
        <el-button :disabled="busy" @click="emit('question', { action: 'QUESTION', ...move })">{{
          swap ? '模拟交换' : '模拟移动'
        }}</el-button>
        <el-button
          v-if="editable"
          :disabled="busy"
          @click="emit('variant', { action: 'VARIANT', ...move })"
          >核验并另存候选</el-button
        >
      </div>
      <p v-else-if="!task.undo">选择一节课可验证其他时段，不改变候选。</p></template
    >
  </div>
  <div v-else>
    <h3>{{ task.kind === 'TRIAL' ? '试排工作区' : '只读分析' }}</h3>
    <p>{{ task.summary }}</p>
    <p v-if="task.kind === 'TRIAL'">
      试排按照系统现有约束排序进行。正式应用前会展示保存记录、实际课节和发布版本的差异。
    </p>
  </div>
</template>

<style scoped>
.warning {
  color: #964800;
}
table {
  width: 100%;
  font-size: 13px;
  border-collapse: collapse;
  margin: 12px 0 18px;
}
th,
td {
  text-align: left;
  padding: 10px 6px;
  border-bottom: 1px solid #e6ebf1;
  overflow-wrap: anywhere;
}
th {
  white-space: nowrap;
  color: #53667e;
  font-weight: 500;
}
thead {
  background: #f5f8fc;
}
.changes {
  max-height: 260px;
  overflow: auto;
}
summary {
  cursor: pointer;
  font-weight: 600;
  padding: 10px 0;
  color: #314763;
}
details {
  border-top: 1px solid #e3eaf3;
}
button,
select,
input {
  font: inherit;
  background: white;
  border: 1px solid #d8e1ed;
  border-radius: 5px;
  color: #25415e;
  padding: 6px;
  max-width: 100%;
}
button {
  margin: 3px;
  cursor: pointer;
}
.chosen,
button:hover {
  border-color: #2564ab;
  background: #eff6ff;
}
.simulation {
  display: flex;
  gap: 6px;
  flex-wrap: wrap;
  align-items: center;
}
input[type='number'] {
  width: 55px;
}
</style>
