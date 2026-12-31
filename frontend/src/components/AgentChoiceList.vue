<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { DAYS } from '@/constants/schedule'
import type { AgentChoice, AgentChoiceInput, PoolTask, SlotMove } from '@/api/services/agent.service'

const props = defineProps<{ choice: AgentChoice; disabled: boolean; conversation?: boolean }>()
const emit = defineEmits<{ select: [prompt: string, input: AgentChoiceInput] }>()
const keyword = ref('')
const selected = ref<number[]>([])
watch(() => props.choice.batch, () => { keyword.value = ''; selected.value = [] })
const pool = computed(() => props.choice.kind === 'pool' ? props.choice : undefined)
const taskGroups = computed(() => {
  const tasks = pool.value?.tasks || []
  const byId = new Map(tasks.map(task => [task.id, task]))
  const seen = new Set<number>()
  const groups: PoolTask[][] = []
  for (const task of tasks) {
    if (seen.has(task.id)) continue
    const partner = task.partnerId ? byId.get(task.partnerId) : undefined
    const group = partner ? [task, partner] : [task]
    group.forEach(item => seen.add(item.id))
    if (group.some(item => [item.name, item.kind, item.teacher, item.teachingClass].join(' ').includes(keyword.value.trim()))) groups.push(group)
  }
  return groups
})
function toggle(group: PoolTask[], checked: boolean) {
  const ids = group.map(task => task.id)
  selected.value = checked ? [...selected.value, ...ids] : selected.value.filter(id => !ids.includes(id))
}
function selectTasks() {
  if (!pool.value || !selected.value.length) return
  const names = pool.value.tasks.filter(task => selected.value.includes(task.id)).map(task => '《' + task.name + '》' + task.kind)
  emit('select', '补入' + names.join('、'), { kind: 'pool', batch: pool.value.batch, ids: [...selected.value] })
}
function position(move: SlotMove) {
  return (DAYS[move.targetDay - 1] || '') + ' 第' + move.start + (move.span > 1 ? '–' + (move.start + move.span - 1) : '') + '节'
}
function difference(moves: SlotMove[]) {
  const labels = []
  if (moves.every(move => DAYS[move.targetDay - 1] === move.originDay)) labels.push('保留原上课日')
  const theory = moves.find(move => move.kind === '理论')
  const lab = moves.find(move => move.kind === '实验/实践')
  if (theory && lab && (theory.targetDay < lab.targetDay || (theory.targetDay === lab.targetDay && theory.start + theory.span <= lab.start))) labels.push('先理论后实验')
  return labels.join(' · ')
}
</script>

<template>
  <ol v-if="choice.kind === 'slots'" class="slot-list" aria-label="可预览的调课备选">
    <li v-for="option in choice.options" :key="option.index">
      <strong v-if="!conversation">备选{{ option.index }}</strong> <span>{{ difference(option.moves) }}</span>
      <div v-for="(move, i) in option.moves" :key="i">{{ move.kind }}　{{ position(move) }}</div>
      <el-button v-if="!conversation" size="small" :disabled="disabled" @click="emit('select', '选第' + option.index + '个', { kind: 'slots', batch: choice.batch, index: option.index })">预览此方案</el-button>
    </li>
    <li v-if="conversation">你觉得哪个时间合适？</li>
  </ol>
  <div v-else-if="conversation && pool">
    <p>想先补入哪些课？告诉我课程名就可以，绑定的课会一起安排。一次最多 {{pool.limit}} 门。</p>
    <div class="task-list"><p v-for="item in pool.tasks" :key="item.id">{{item.name}} · {{item.teachingClass}} · {{item.teacher}} {{item.partnerId?'（有绑定课程）':''}}</p></div>
  </div>
  <fieldset v-else class="pool-choice" :disabled="disabled">
    <legend>选择待排课程 · 已选 {{ selected.length }}/{{ choice.limit }} 项</legend>
    <el-input v-model="keyword" clearable aria-label="搜索待排课程" placeholder="搜索课程、教学班或教师" />
    <div class="task-list">
      <label v-for="group in taskGroups" :key="group[0]!.id">
        <input type="checkbox" :checked="selected.includes(group[0]!.id)"
          :disabled="!selected.includes(group[0]!.id) && (selected.length + group.length > choice.limit || group.some(t => t.partnerId && group.length === 1))"
          @change="toggle(group, ($event.target as HTMLInputElement).checked)" />
        <span>{{ group.map(t => [t.name, t.kind, t.teachingClass, t.teacher].filter(Boolean).join(' · ')).join(' ＋ ') }}
          <small v-if="group.length > 1">绑定 · 占 {{ group.length }} 项</small>
          <small v-else-if="group[0]!.partnerId">绑定的另一项不在待排池</small>
        </span>
      </label>
      <p v-if="!taskGroups.length">没有匹配的待排课程</p>
    </div>
    <el-button type="primary" size="small" :disabled="disabled || !selected.length" @click="selectTasks">用这 {{ selected.length }} 项生成方案</el-button>
  </fieldset>
</template>

<style scoped>
.slot-list, .pool-choice { padding: 0; margin: 10px 0; border: 0; list-style: none; }
.slot-list li, .task-list label { display: block; padding: 8px 0; border-bottom: 1px solid var(--el-border-color-lighter); }
.slot-list span, small { color: var(--el-text-color-secondary); }
.slot-list button { margin-top: 4px; }
.task-list { max-height: 230px; overflow: auto; margin-bottom: 8px; }
.task-list label { display: flex; gap: 6px; align-items: baseline; }
</style>
