<script setup lang="ts">
import type { OptimizationChange, OptimizationPosition } from '@/api/services/optimization.service'

defineProps<{ changes: Array<OptimizationChange & { sources?: string[] }> }>()

function position(value: OptimizationPosition | null) {
  if (!value) return '待排'
  const end = value.startUnit + value.span - 1
  const units = value.span === 1 ? value.startUnit : `${value.startUnit}–${end}`
  return `${value.day} ${units} 节`
}
</script>

<template>
  <ul class="optimization-changes">
    <li v-for="change in changes" :key="`${change.courseId}:${change.sources?.join('/') || ''}`">
      <div class="change-course">
        <p class="change-name">{{ change.name }}</p>
        <p class="change-meta">{{ [change.taskType, change.teacher, change.classes.join('、')].filter(Boolean).join(' · ') }}</p>
        <p v-if="change.sources?.length" class="change-meta">{{ change.sources.join('、') }}</p>
      </div>
      <p class="change-time">
        <span>{{ position(change.before) }}</span>
        <span aria-hidden="true">→</span>
        <span class="visually-hidden">调整为</span>
        <strong>{{ position(change.after) }}</strong>
      </p>
    </li>
  </ul>
</template>

<style scoped>
.optimization-changes { margin: 0; padding: 0; list-style: none; }
.optimization-changes li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 4px 16px;
  padding: 10px 0;
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.change-course { flex: 1 1 215px; min-width: 0; overflow-wrap: anywhere; }
.change-name { margin: 0; font-weight: 600; }
.change-meta { margin: 2px 0 0; color: var(--app-text-regular); font-size: 13px; }
.change-time { display: flex; flex-wrap: wrap; align-items: baseline; gap: 0 7px; margin: 0; }
.change-time span { color: var(--app-text-regular); }
.change-time strong { font-weight: 600; }
.visually-hidden { position: absolute; width: 1px; height: 1px; overflow: hidden; clip-path: inset(50%); }
</style>
