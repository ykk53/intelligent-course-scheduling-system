<script setup lang="ts">
import { ref, watch, onBeforeUnmount } from 'vue'
import { policyApi, type Article, type Edit, type Ticket } from '@/api/services/policy.service'
import { createRequestId } from '@/utils/requestId'
const props = defineProps<{
  semester: string
  username: string
  write: boolean
  blocked: boolean
}>()
const visible = ref(false)
const busy = ref(false)
const error = ref('')
const notice = ref('')
const keyword = ref('')
const offset = ref(0)
const list = ref<Article[]>([])
const history = ref<Article[]>([])
const draft = ref<Edit>()
const ticket = ref<Ticket>()
let generation = 0
function reset() {
  generation++
  busy.value = false
  error.value = ''
  notice.value = ''
  draft.value = undefined
  ticket.value = undefined
  history.value = []
}
function close() {
  reset()
  visible.value = false
  list.value = []
  keyword.value = ''
  offset.value = 0
}
watch(() => [props.semester, props.username, props.write], close)
onBeforeUnmount(close)
async function run<T>(load: () => Promise<T>, apply: (value: T) => void) {
  if (busy.value) return
  const stamp = generation
  busy.value = true
  error.value = ''
  try {
    const data = await load()
    if (stamp === generation) apply(data)
  } catch (e) {
    if (stamp === generation)
      error.value = e instanceof Error ? e.message : '请求失败，请重新检索核对'
  } finally {
    if (stamp === generation) busy.value = false
  }
}
async function search(page = 0) {
  reset()
  list.value = []
  offset.value = page
  await run(
    () => policyApi.search(props.semester, keyword.value.trim(), page),
    (data) => {
      list.value = data
    },
  )
}
function open() {
  close()
  visible.value = true
  void search()
}
defineExpose({ open })
function edit(item?: Article, retired = false) {
  reset()
  draft.value = {
    documentId: item?.documentId ?? createRequestId(),
    revision: item?.revision ?? 0,
    title: item?.title ?? '',
    body: item?.body ?? '',
    source: item?.source ?? '',
    retired,
    semesterCode: props.semester,
    requestId: createRequestId(),
  }
  if (retired) preview()
}
function preview() {
  const data = draft.value
  if (!data || props.blocked || !props.write) return
  void run(
    () => policyApi.preview({ ...data }),
    (result) => {
      ticket.value = result
    },
  )
}
async function confirm() {
  const data = draft.value
  const id = ticket.value?.previewId
  if (!id || !data || props.blocked || !props.write) return
  let saved = false
  await run(
    () => policyApi.confirm(id, data),
    () => {
      saved = true
    },
  )
  if (saved) {
    keyword.value = ''
    void search()
    notice.value = data.retired ? '已停用，历史引用仍保留' : '新版本已发布'
  }
}
function versions(item: Article) {
  reset()
  void run(
    () => policyApi.history(props.semester, item.documentId),
    (data) => {
      history.value = data
    },
  )
}
function attach(e: Event) {
  const file = (e.target as HTMLInputElement).files?.[0]
  const data = draft.value
  if (!data || !file) return
  void run(
    async () => {
      if (file.size > 64000 || !/\.(txt|md)$/i.test(file.name))
        throw new Error('请选择 64 KB 内的 UTF-8 文本或 Markdown')
      const body = new TextDecoder('utf-8', { fatal: true }).decode(await file.arrayBuffer())
      if (body.length > 16000 || body.includes('\u0000'))
        throw new Error('请使用不超过 16000 字的纯文本条款')
      return body
    },
    (body) => {
      data.body = body
      data.source ||= file.name
      data.title ||= file.name.replace(/\.[^.]+$/, '').slice(0, 160)
    },
  )
}
</script>
<template>
  <el-dialog
    v-model="visible"
    append-to-body
    destroy-on-close
    :close-on-click-modal="false"
    width="min(820px,95vw)"
    top="6vh"
    title="学期制度库"
    @close="close"
  >
    <div class="library">
      <p>{{ semester }} · 仅供查阅和引用，条款不会自动改写排课规则。</p>
      <p v-if="error" role="alert">{{ error }}</p>
      <p v-if="notice" role="status">{{ notice }}</p>
      <template v-if="draft">
        <template v-if="ticket">
          <h3>{{ draft.retired ? '确认停用条款' : '核对发布内容' }}</h3>
          <article
            v-for="item in ticket.previous ? [ticket.previous, ticket.proposed] : [ticket.proposed]"
            :key="item.revision"
          >
            <strong
              >第 {{ item.revision }} 版 · {{ item.title }}
              {{ item.retired ? '（停用）' : '' }}</strong
            >
            <p>出处 · {{ item.source }}</p>
            <pre>{{ item.body }}</pre>
          </article>
          <el-button :disabled="busy" @click="reset">取消</el-button>
          <el-button v-if="!draft.retired" :disabled="busy" @click="ticket = undefined"
            >返回编辑</el-button
          >
          <el-button
            type="primary"
            :loading="busy"
            :disabled="blocked || !write"
            @click="confirm"
            >{{ draft.retired ? '确认停用' : '确认发布' }}</el-button
          >
        </template>
        <template v-else>
          <label v-if="!draft.retired"
            >从本机读取纯文本或 Markdown
            <input type="file" accept=".txt,.md" :disabled="busy" @change="attach"
          /></label>
          <label
            >标题<el-input v-model="draft.title" :disabled="busy || draft.retired" maxlength="160"
          /></label>
          <label
            >出处或文件编号<el-input
              v-model="draft.source"
              :disabled="busy || draft.retired"
              maxlength="512"
          /></label>
          <label
            >条款正文<el-input
              v-model="draft.body"
              :disabled="busy || draft.retired"
              type="textarea"
              :rows="10"
              maxlength="16000"
              show-word-limit
          /></label>
          <el-button :disabled="busy" @click="reset">返回</el-button>
          <el-button
            type="primary"
            :loading="busy"
            :disabled="blocked || !draft.body.trim() || !draft.title.trim() || !draft.source.trim()"
            @click="preview"
            >预览变更</el-button
          >
        </template>
      </template>
      <template v-else>
        <div class="bar">
          <el-button v-if="history.length" @click="reset">返回检索</el-button>
          <template v-else>
            <el-input
              v-model="keyword"
              maxlength="100"
              placeholder="按标题、出处或正文检索"
              clearable
              @keyup.enter="search()"
              @input="offset = 0"
            />
            <el-button :loading="busy" @click="search()">检索</el-button>
            <el-button v-if="write" type="primary" :disabled="busy || blocked" @click="edit()"
              >新增条款</el-button
            >
          </template>
        </div>
        <p v-if="!busy && !list.length && !error">暂无匹配条款。</p>
        <article
          v-for="item in history.length ? history : list"
          :key="item.documentId + item.revision"
        >
          <strong
            >{{ item.title }} · 第 {{ item.revision }} 版
            {{ item.retired ? '（已停用）' : '' }}</strong
          >
          <p>出处 · {{ item.source }}</p>
          <pre>{{ item.body }}</pre>
          <template v-if="write && !history.length">
            <el-button link :disabled="busy" @click="versions(item)">版本记录</el-button>
            <el-button link type="primary" :disabled="busy || blocked" @click="edit(item)"
              >修订</el-button
            >
            <el-button link type="danger" :disabled="busy || blocked" @click="edit(item, true)"
              >停用</el-button
            >
          </template>
        </article>
        <template v-if="!history.length">
          <el-button v-if="offset" :disabled="busy" @click="search(offset - 20)">上一页</el-button>
          <el-button v-if="list.length === 20" :disabled="busy" @click="search(offset + 20)"
            >下一页</el-button
          >
        </template>
      </template>
    </div>
  </el-dialog>
</template>
<style scoped>
.library {
  max-height: 73vh;
  overflow: auto;
  overflow-wrap: anywhere;
  line-height: 1.65;
  padding: 0 8px;
}
.bar {
  display: flex;
  align-items: center;
  gap: 8px;
}
label {
  display: block;
  margin: 14px 0;
}
article {
  border-top: 1px solid var(--el-border-color);
  padding: 16px 0;
}
pre {
  white-space: pre-wrap;
  font: inherit;
  background: var(--el-fill-color-light);
  padding: 10px;
  max-height: 32vh;
  overflow: auto;
}
[role='alert'] {
  color: var(--el-color-danger);
}
</style>
