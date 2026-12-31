<script setup lang="ts">
import { computed } from 'vue'
import { periodGroups, legacyScheduleRules } from '@/utils/scheduleRules'
import type { ScheduleRules } from '@/types/systemSettings'

const DAYS_FULL = ['周一', '周二', '周三', '周四', '周五', '周六', '周日']

type CellInfo = { info: string; conflict: boolean } | null

const props = defineProps<{
  className: string
  major: string
  semester: string
  termStart: string
  termEnd: string
  printTime: string
  rules?: ScheduleRules
  getCell: (day: string, period: { label: string; start: number; end: number }) => CellInfo
}>()
const PERIOD_GROUPS = computed(() => periodGroups(props.rules || legacyScheduleRules()).map(group => ({
  ...group,
  periods: group.periods.flatMap(period => {
    if ((props.rules?.version ?? -1) < 0 || period.start === period.end) return [period]
    const units = Array.from({ length: period.end - period.start + 1 }, (_, index) => ({
      label: `第${period.start + index}节`, start: period.start + index, end: period.start + index,
    }))
    const partialOverlap = DAYS_FULL.some(day => {
      const overlaps = units.map(unit => props.getCell(day, unit)?.conflict === true)
      return overlaps.some(Boolean) && overlaps.some(value => !value)
    })
    return partialOverlap ? units : [period]
  }),
})))
</script>

<template>
  <div class="paper">
    <div class="header-row">
      <div class="semester">{{ semester }}</div>
      <div class="title">{{ className }}课表</div>
      <div class="major">专业：{{ major }}</div>
    </div>

    <table class="pdf-grid">
      <thead>
        <tr>
          <th class="time-col">时间</th>
          <th class="period-col">节次</th>
          <th v-for="day in DAYS_FULL" :key="day">{{ day }}</th>
        </tr>
      </thead>
      <tbody>
        <template v-for="group in PERIOD_GROUPS" :key="group.label">
          <tr v-for="(period, periodIndex) in group.periods" :key="period.label">
            <td v-if="periodIndex === 0" class="time-col" :rowspan="group.periods.length">
              <div class="time-vertical">{{ group.label }}</div>
            </td>
            <td class="period-col">
              <template v-if="(rules?.version ?? -1) >= 0">
                <div class="period-char">{{ period.start }}<template v-if="period.end !== period.start">–{{ period.end }}</template></div>
                <div class="period-char">节</div>
              </template>
              <template v-else>
                <div v-for="(char, index) in period.label.split('')" :key="index" class="period-char">{{ char }}</div>
              </template>
            </td>
            <td v-for="day in DAYS_FULL" :key="day" :class="{ conflict: getCell(day, period)?.conflict }">
              <template v-if="getCell(day, period)">
                <div class="cell-content">{{ getCell(day, period)?.info }}</div>
              </template>
            </td>
          </tr>
        </template>
      </tbody>
    </table>

    <div class="footer">
      <div class="note">本学期 {{ termStart }} 正式上课至 {{ termEnd }} 结束，共 20 周</div>
      <div class="print-time">打印时间：{{ printTime }}</div>
    </div>
  </div>
</template>

<style scoped>
.paper {
  width: 100%;
  min-width: 980px;
  margin: 0 auto;
  padding: 20px;
  background: #fff;
  font-family: 'SimSun', '宋体', serif;
}

.header-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 16px;
  padding-bottom: 8px;
  border-bottom: 1px solid #303133;
}

.semester,
.major {
  font-size: 14px;
  color: #303133;
}

.title {
  font-size: 20px;
  font-weight: 700;
  text-align: center;
  flex: 1;
}

.pdf-grid {
  width: 100%;
  border-collapse: collapse;
  table-layout: fixed;
  margin-top: 8px;
}

.pdf-grid th,
.pdf-grid td {
  border: 2px solid #303133;
  height: 56px;
  min-height: 56px;
  vertical-align: middle;
  text-align: center;
  padding: 6px 8px;
  word-break: break-all;
  font-size: 13px;
}

.time-col {
  width: 60px;
  text-align: center;
  font-weight: 700;
  background-color: #e4e7ed;
  vertical-align: middle;
  padding: 0;
}

.time-vertical {
  writing-mode: vertical-rl;
  text-orientation: mixed;
  font-size: 14px;
  font-weight: 700;
  letter-spacing: 2px;
  margin: 0 auto;
  height: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
}

.period-col {
  width: 64px;
  font-weight: 700;
  background-color: #f5f7fa;
  vertical-align: middle;
}

.period-char {
  line-height: 1.6;
  font-size: 12px;
  color: #303133;
}

.cell-content {
  font-size: 13px;
  white-space: pre-wrap;
  word-break: break-all;
  line-height: 1.5;
}

.conflict {
  background-color: #fef0f0;
  color: #f56c6c;
}

.footer {
  margin-top: 20px;
  padding-top: 10px;
  border-top: 1px solid #303133;
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.note {
  font-size: 14px;
  color: #303133;
}

.print-time {
  font-size: 13px;
  color: #909399;
}
</style>
