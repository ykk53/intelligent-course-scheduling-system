<script setup lang="ts">
import type { TaskFlow, TaskGate } from '@/api/services/task.service'
const props = defineProps<{ flow: TaskFlow; state: string; blocked: boolean; wrongTerm: boolean }>()
defineEmits<{ open: [step: TaskGate] }>()
const labels = { REPORT: '数据分析', POLICY: '制度检索', OPERATION: '业务变更', TRIAL: '独立试排' }
function result(index: number) {
  return props.flow.results.find((r) => r.index === index)
}
</script>
<template>
  <section class="flow">
    <h3>组合任务</h3>
    <article v-for="(step, i) in flow.steps" :key="i">
      <strong
        >{{ i + 1 }} · {{ labels[step.type] }}
        {{ step.requireEmpty ? '（上一步无匹配项时执行）' : '' }}</strong
      >
      <p>{{ step.text }}</p>
      <p v-if="result(i)">{{ result(i)?.summary }}</p>
      <blockquote v-for="item in result(i)?.citations" :key="item.documentId">
        <strong>{{ item.title }} · 第 {{ item.revision }} 版</strong>
        <p>{{ item.excerpt }}</p>
        <small>出处 · {{ item.source }}</small>
      </blockquote>
      <details v-if="result(i)?.counts && Object.keys(result(i)?.counts ?? {}).length">
        <summary>查看分组统计</summary>
        <p v-for="(count, name) in result(i)?.counts" :key="name">{{ name }} · {{ count }} 项</p>
      </details>
      <details v-if="result(i)?.rows.length">
        <summary>查看数据明细（最多显示前 50 项）</summary>
        <p v-for="row in result(i)?.rows" :key="row.courseId">
          #{{ row.courseId }} · {{ row.course }} · {{ row.teacher || '缺教师' }} ·
          {{ row.classes.join('、') }}
        </p>
      </details>
      <template v-if="flow.cursor === i && flow.gate && state === 'NEEDS_INPUT'">
        <p v-if="wrongTerm">请先切换到任务对应的学期。</p>
        <el-button type="primary" :disabled="blocked || wrongTerm" @click="$emit('open', flow.gate)"
          >核对本步操作</el-button
        >
      </template>
    </article>
  </section>
</template>
<style scoped>
.flow article {
  padding: 12px 0;
  border-bottom: 1px solid var(--el-border-color);
  overflow-wrap: anywhere;
}
.flow p {
  margin: 6px 0;
}
.flow blockquote {
  margin: 10px 0;
  padding: 8px 14px;
  border-left: 3px solid var(--el-color-primary);
  background: var(--el-fill-color-light);
  white-space: pre-wrap;
}
summary {
  cursor: pointer;
  color: var(--el-color-primary);
}
</style>
