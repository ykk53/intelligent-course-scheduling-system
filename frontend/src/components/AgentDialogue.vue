<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import type { DialogController } from '@/composables/useAgentDialog'
import { display, items, fieldText } from '@/utils/operationFields'
import AgentTaskResult from './AgentTaskResult.vue'
import AgentImportReport from './AgentImportReport.vue'

const props = defineProps<{ dialog: DialogController }>()
const t = computed(() => props.dialog.current)
const report = ref<InstanceType<typeof AgentTaskResult>>()
const inspection = ref<InstanceType<typeof AgentImportReport>>()
const password = ref('')
watch(
  () => [t.value, t.value?.password],
  () => {
    password.value = ''
  },
)
function secure() {
  if (password.value.length < 10 || new TextEncoder().encode(password.value).length > 72) return
  props.dialog.approve(password.value)
  password.value = ''
}
function attach(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (file) props.dialog.file(file)
}
function download() {
  if (inspection.value) inspection.value.download()
  else if (report.value) report.value.downloadReport()
  else return false
  return true
}
defineExpose({ download })
</script>

<template>
  <div v-if="t || dialog.askingResume || dialog.planning" class="dialog-reply">
    <div v-if="dialog.planning" role="status">
      <p>{{ dialog.planning }}</p>
      <p class="hint">正在核对你的需求…</p>
    </div>
    <template v-if="t">
      <details v-if="t.task?.attempts?.length" :open="!!t.task.unmet">
        <summary>试排比较与取舍</summary>
        <p v-for="a in t.task.attempts" :key="a.revision + '-' + a.round">
          修订 {{ a.revision }} · 第 {{ a.round }} 轮，空档 {{ a.gaps }} 节，晚课
          {{ a.evening }} 节，移动 {{ a.moved }} 个课块，待核对重合 {{ a.overlaps }} 节。{{
            a.reason
          }}
        </p>
      </details>
      <div v-if="t.task?.flow" class="steps">
        <p
          v-for="(step, i) in t.task.flow.steps"
          :key="i"
          :class="{ now: i === t.task.flow.cursor && !t.finished }"
        >
          {{ i < t.task.flow.cursor ? '已完成' : i === t.task.flow.cursor ? '当前' : '接下来' }} ·
          {{ step.text }}
        </p>
        <details v-for="result in t.task.flow.results" :key="result.index">
          <summary>{{ result.summary }}</summary>
          <p v-for="r in result.rows" :key="r.courseId">
            {{ r.course }} · {{ r.teacher }} · {{ r.classes.join('、') }}
          </p>
          <p v-for="c in result.citations" :key="c.documentId">
            {{ c.title }} · {{ c.source }}<br />{{ c.excerpt }}
          </p>
        </details>
      </div>
      <div v-if="t.task && (t.task.report || t.artifact)">
        <details>
          <summary>查看本次结果与核验明细</summary>
          <div class="report">
            <AgentTaskResult
              ref="report"
              conversation
              :task="t.task"
              :artifact="t.artifact"
              :other="t.other"
              :busy="dialog.busy"
            />
          </div>
        </details>
        <p class="hint">
          我也可以把明细导出成报告。<template v-if="t.artifact"
            >也可以用课程名问我调到其他时间是否可行。</template
          >
        </p>
      </div>
      <div v-if="t.op && !t.finished && t.op.status === 'PENDING'" class="preview">
        <template v-if="t.op.action === 'IMPORT'">
          <div class="report">
            <AgentImportReport ref="inspection" :data="t.op.preview" conversation />
          </div>
          <p class="hint">需要的话，我可以把检查结果导出成报告。</p>
        </template>
        <template v-else>
          <div v-for="key in ['before', 'after'] as const" :key="key">
            <template v-if="t.op.preview[key] != null">
              <strong>{{ key === 'before' ? '变更前' : '变更后' }}</strong>
              <p v-for="[k, v] in items(t.op.preview[key])" :key="k">
                {{ fieldText[k] || k }} {{ display(v) }}
              </p>
            </template>
          </div>
        </template>
      </div>
      <p v-if="t.status || dialog.busy" role="status" class="progress">
        {{ t.status || (dialog.committing ? '正在写入…' : '正在核对…') }}
      </p>
      <p v-if="t.question">{{ t.question }}</p>
      <p v-if="t.error" role="alert" class="warning">
        {{ t.error }} 可以让我再试一次，或重新说说你的需求。
      </p>
      <p v-if="t.terms && t.missing === 'term'">{{ t.terms.join('、') }}</p>
      <p v-if="t.task?.teacherChoice">{{ t.task.teacherChoice.names.join('、') }}</p>
      <p v-for="item in t.history" :key="item.taskId || item.opId">{{ item.goal }}</p>
      <div v-if="t.options?.length && t.missing === 'id'" class="targets">
        <p v-for="item in t.options.slice(0, 8)" :key="item.id">{{ item.name }}</p>
        <p v-if="t.options.length > 8" class="hint">还有其他匹配的记录，告诉我名字就可以。</p>
      </div>
      <label v-if="['original', 'file'].includes(t.missing || '')" class="attach"
        >附加 Excel 文件
        <input type="file" accept=".xls,.xlsx" :disabled="dialog.busy" @change="attach" />
      </label>
      <label v-if="t.password"
        >请安全输入 初始密码（至少 10 个字符，最多 72 字节）并按回车创建账号。此内容不会进入对话。
        <input
          type="password"
          autocomplete="new-password"
          minlength="10"
          maxlength="72"
          v-model="password"
          @keydown.enter.prevent="secure"
        />
      </label>
    </template>
    <p v-if="dialog.resumePrompt" class="resume">{{ dialog.resumePrompt }}</p>
  </div>
</template>
<style scoped>
.dialog-reply {
  flex: none;
  min-width: 0;
  font-size: 14px;
  line-height: 1.7;
  color: #26364c;
  overflow-wrap: anywhere;
}
p,
ol,
details {
  margin: 5px 0;
}
ol {
  padding-left: 22px;
}
.hint,
.steps,
.progress {
  color: #596b80;
  font-size: 13px;
}
.steps,
.preview,
.resume {
  margin: 6px 0 10px;
  padding-left: 12px;
  border-left: 2px solid #dbe7f9;
}
.now,
summary,
.attach {
  color: #235cb2;
}
summary,
.attach {
  cursor: pointer;
}
.warning {
  color: #a93820;
}
.report,
.targets,
.preview {
  max-height: 42vh;
  overflow: auto;
}
input {
  max-width: 100%;
  display: block;
  margin: 8px 0;
}
input[type='password'] {
  padding: 7px;
  border: 1px solid #a7bbd8;
  border-radius: 6px;
}
</style>
