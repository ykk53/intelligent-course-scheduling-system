<script setup lang="ts">
import { computed } from 'vue'
import type { Historical, Inspection } from '@/api/services/operation.service'
import { csvCell } from '@/utils/operationFields'

const props = defineProps<{ data: Inspection; conversation?: boolean }>()
const problems = computed(() => Object.entries(props.data.rejected ?? {}))
function time(p?: Historical) {
  return p ? p.day + ' 第' + p.period + '–' + (p.period + p.span - 1) + '节' : '—'
}
function download() {
  const data = props.data
  const rows: unknown[][] = [['原行号', '课程', '教师', '班级', '周次', '节数', '问题']]
  for (const r of data.rows ?? [])
    rows.push([
      r.sourceRow,
      r.courseName,
      r.teacherName,
      r.classGroups.join('、'),
      r.weeksText,
      r.lessonCount,
      '',
    ])
  for (const [row, issue] of problems.value) rows.push([row, '', '', '', '', '', issue])
  rows.push([], ['课程', '教师', '班级', '独立试排', data.comparison?.semester || '上学期', '比较'])
  for (const { position: p, previous, result } of data.comparison?.positions ?? [])
    rows.push([p.course, p.teacher, p.groupName, time(p), time(previous[0]), result])
  for (const p of data.comparison?.unmappedHistory ?? [])
    rows.push([p.course, p.teacher, p.groupName, '', time(p), '历史未映射'])
  const content = rows.map((r) => r.map(csvCell).join(',')).join('\r\n')
  const url = URL.createObjectURL(new Blob(['\uFEFF', content], { type: 'text/csv;charset=utf-8' }))
  const a = document.createElement('a')
  a.href = url
  a.download = '教学任务预检与试排.csv'
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
defineExpose({ download })
</script>

<template>
  <header>
    <strong
      >拟导入 {{ data.accepted }} 个课块 · 参与试排 {{ data.trialCount ?? data.accepted }} 个 · 排除
      {{ problems.length }} 行</strong
    >
    <details v-if="Object.keys(data.outsideTrial ?? {}).length" open>
      <summary>以下任务仍会导入，仅跳过本次试排。超长实习课请在导入后手动设置不参排。</summary>
      <p v-for="(reason, row) of data.outsideTrial" :key="row">第 {{ row }} 行 · {{ reason }}</p>
    </details>
    <el-button v-if="!conversation" link type="primary" @click="download">导出检查报告</el-button>
  </header>
  <p class="warning">
    确认后将替换 {{ data.replaceCourses }} 门普通课程，清理
    {{ data.savedPositions }} 个已保存位置、{{ data.lessons }} 个实际课节、{{ data.plans }} 份方案和
    {{ data.exports }} 条导出记录。保留 {{ data.preservePublic }} 门公共课。现有
    {{ data.drafts }} 份草稿可能失效。仅导入有效课块，试排结果需另行发布。
  </p>
  <section v-if="problems.length" class="scroll">
    <table>
      <thead>
        <tr>
          <th>原行号</th>
          <th>排除原因</th>
        </tr>
      </thead>
      <tbody>
        <tr v-for="[row, issue] of problems" :key="row">
          <td>{{ row }}</td>
          <td>{{ issue }}</td>
        </tr>
      </tbody>
    </table>
  </section>
  <details v-if="Object.keys(data.repeatedCourses ?? {}).length">
    <summary>同名课程核对（按教学班、教师及来源行区分）</summary>
    <p v-for="(rows, name) of data.repeatedCourses" :key="name">
      {{ name }} · 第 {{ rows.join('、') }} 行
    </p>
  </details>
  <details v-if="data.accepted">
    <summary>核对导入明细（合班合并后显示首行）</summary>
    <section class="scroll">
      <table>
        <thead>
          <tr>
            <th>行</th>
            <th>课程</th>
            <th>教师</th>
            <th>班级</th>
            <th>校区</th>
            <th>周次 / 节数</th>
            <th>原时间</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(row, i) of data.rows" :key="i">
            <td>{{ row.sourceRow }}</td>
            <td>{{ row.courseName }}</td>
            <td>{{ row.teacherName }}</td>
            <td>{{ row.classGroups.join('、') }}</td>
            <td>{{ row.campus }}</td>
            <td>{{ row.weeksText }} / {{ row.lessonCount }}</td>
            <td>{{ row.taskTimeText || '—' }}</td>
          </tr>
        </tbody>
      </table>
    </section>
  </details>
  <template v-if="data.comparison">
    <h4>与 {{ data.comparison.semester || '上学期（无可用记录）' }} 比较</h4>
    <p>
      按课程、教师、班级唯一匹配，优先使用已保存课表，其次使用历史导入。固定文件时间和公共课，按班级统计位置。
    </p>
    <p>
      相同 {{ data.comparison.same }} · 变化 {{ data.comparison.changed }} · 无法唯一匹配
      {{ data.comparison.unmatched }}
    </p>
    <section class="scroll">
      <table>
        <thead>
          <tr>
            <th>课程 / 教师</th>
            <th>班级</th>
            <th>独立试排</th>
            <th>上学期</th>
            <th>比较</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="({ position: p, previous, result }, i) of data.comparison.positions" :key="i">
            <td>{{ p.course }} · {{ p.teacher }}</td>
            <td>{{ p.groupName }}</td>
            <td>{{ time(p) }}</td>
            <td>{{ time(previous[0]) }}</td>
            <td>{{ result }}</td>
          </tr>
        </tbody>
      </table>
    </section>
    <details v-if="data.comparison.unmappedHistory.length">
      <summary>未映射的历史位置 {{ data.comparison.unmappedHistory.length }}</summary>
      <p v-for="(p, i) of data.comparison.unmappedHistory" :key="i">
        {{ p.groupName }} · {{ p.course }} · {{ p.teacher }} · {{ time(p) }}
      </p>
    </details>
  </template>
</template>

<style scoped>
header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.warning {
  color: var(--el-color-warning-dark-2);
  line-height: 1.7;
}
.scroll {
  overflow: auto;
  max-height: 270px;
}
table {
  border-collapse: collapse;
  width: 100%;
  font-size: 13px;
}
th,
td {
  padding: 8px;
  text-align: left;
  border-bottom: 1px solid var(--el-border-color-lighter);
  min-width: 46px;
}
th {
  position: sticky;
  top: 0;
  background: var(--el-fill-color-light);
}
details {
  margin: 14px 0;
}
summary {
  cursor: pointer;
  color: var(--el-color-primary);
}
</style>
