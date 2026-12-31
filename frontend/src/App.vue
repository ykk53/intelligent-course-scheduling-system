<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus, ArrowRight, ArrowLeft, Setting } from '@element-plus/icons-vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useScheduleStore } from '@/stores/scheduleStore'
import { useSystemSettingsStore } from '@/stores/systemSettings'
import { useSemesterStore } from '@/stores/semesters'
import { assistantFocusKey, focusForQuestion, focusLabel, type AssistantFocus } from '@/composables/assistantFocus'
import { secretPattern } from '@/utils/dialogIntent'
import { choiceReply, consent, decline, agree, conversationCopy, explicitWrite } from '@/utils/agentReplies'
import AgentDialogue from '@/components/AgentDialogue.vue'
import AgentLibrary from '@/components/AgentLibrary.vue'
import { useAgentDialog } from '@/composables/useAgentDialog'
import AgentChoiceList from '@/components/AgentChoiceList.vue'
import { useAgentConversation } from '@/composables/useAgentConversation'
import ScheduleOptimizationPanel from '@/components/ScheduleOptimizationPanel.vue'
import type { SaveSchedulePayload } from '@/api/services/schedule.service'
import { evidenceLabel } from '@/api/services/agent.service'

const router = useRouter()
const route = useRoute()
const authStore = useAuthStore()
const scheduleStore = useScheduleStore()
const systemSettingsStore = useSystemSettingsStore()

const scheduleSteps = [
  { key: 'import', title: '导入数据', path: '/import' },
  { key: 'schedule', title: '智能排课', path: '/schedule' },
  { key: 'export', title: '生成课表', path: '/export' },
]

const routeTitleMap: Record<string, string> = {
  '/import': '导入数据',
  '/schedule': '排课工作台',
  '/export': '课表导出',
  '/history-export': '历史课表查看',
  '/settings': '系统设置',
}

const semesters = useSemesterStore()
const semesterOptions = computed(() => semesters.visible.map(s => ({ value: s.code, label: s.name, needsSchedule: s.needsSchedule })))
const selectedSemester = computed({ get: () => semesters.selectedCode, set: value => { void semesters.select(value) } })
watch(() => authStore.isLoggedIn, value => { if (value) void semesters.load().catch(() => undefined) }, { immediate: true })
function reloadSemesters() {
  if (authStore.isLoggedIn && !scheduleStore.workbenchDirty && !scheduleStore.semesterBusy) void semesters.load().catch(() => undefined)
}
function syncSemesterTabs(event: StorageEvent) {
  if (event.key === 'schedule-semesters-updated') reloadSemesters()
}
onMounted(() => { window.addEventListener('focus', reloadSemesters); window.addEventListener('storage', syncSemesterTabs) })
onBeforeUnmount(() => { window.removeEventListener('focus', reloadSemesters); window.removeEventListener('storage', syncSemesterTabs) })

const isLoginPage = computed(() => route.path === '/login')
const isEntryPage = computed(() => route.path === '/')
const isSettingsPage = computed(() => route.path === '/settings')
const isFullScreenPage = computed(() => isLoginPage.value || isEntryPage.value)

const selectedSemesterMeta = computed(
  () => semesterOptions.value.find((item) => item.value === selectedSemester.value) || { value: '', label: '', needsSchedule: true },
)
const isHistoryMode = computed(() => !selectedSemesterMeta.value.needsSchedule)
let lastSchedulingSemester = semesters.currentCode
let historyNavigationPending = false

function showHistorySemester() {
  if (historyNavigationPending) return
  historyNavigationPending = true
  void router.replace('/history-export').then(failure => {
    if (failure && isHistoryMode.value && route.path !== '/history-export') {
      selectedSemester.value = lastSchedulingSemester
    }
  }).finally(() => { historyNavigationPending = false })
}
const isTrackerVisible = computed(
  () => !isFullScreenPage.value && !isHistoryMode.value && !isSettingsPage.value,
)

const pageTitle = computed(() => {
  if (isSettingsPage.value) return routeTitleMap['/settings']
  if (isHistoryMode.value) return '历史课表查看'
  return routeTitleMap[route.path] || String(route.meta.title || '智能排课系统')
})

const highestUnlockedStepIndex = computed(() => {
  if (!scheduleStore.workflow.importDone) return 0
  if (!scheduleStore.workflow.scheduleDone) return 1
  return 2
})

const currentStepIndex = computed(() => scheduleSteps.findIndex((item) => item.path === route.path))

const slideTransitionName = ref('slide-left')
const previousPath = ref(route.path)
const chatContext = computed(() => {
  if (!authStore.initialized) return undefined
  if (!authStore.isLoggedIn) return null
  if (!semesters.loaded || !selectedSemester.value) return undefined
  return { username: authStore.username, semester: selectedSemester.value }
})
const assistantFocus = ref<AssistantFocus>()
watch([() => route.path, selectedSemester, () => authStore.username], () => { assistantFocus.value = undefined }, { flush: 'sync' })
function onAgentScheduleUpdated(event: Event) {
  if ((event as CustomEvent<{operation?: string}>).detail?.operation?.startsWith('SEMESTER_')) reloadSemesters()
  const current = assistantFocus.value
  const semester = (event as CustomEvent<{ semester?: string }>).detail?.semester
  if (!current?.day || (semester && semester !== current.semester)) return
  assistantFocus.value = { ...current, day: undefined, startUnit: undefined, span: undefined }
}
function questionFocus(prompt: string) {
  const current = assistantFocus.value
  if (!current || current.semester !== selectedSemester.value || route.path !== '/schedule') return undefined
  const chosen = focusForQuestion(current, prompt, scheduleStore.classGroups, scheduleStore.courses.map(c => c.name))
  assistantFocus.value = chosen
  return chosen
}
const optimizationApplying = ref(false)
function setOptimizationApplying(value: boolean) {
  optimizationApplying.value = value
  window.dispatchEvent(new CustomEvent('optimization-applying', { detail: value }))
}
const optimizationWorkbench = computed<SaveSchedulePayload | undefined>(() => route.path === '/schedule' && scheduleStore.semesterCode === selectedSemester.value && scheduleStore.workbenchRules ? {
  semester: scheduleStore.semesterCode, placements: scheduleStore.workbenchPlacements,
  rulesVersion: scheduleStore.workbenchRules.version, sourceTaskId: scheduleStore.workbenchSourceTaskId || undefined,
  sourceDraftId: scheduleStore.appliedDraft?.id, sourceDraftSlot: scheduleStore.appliedDraft?.slot, sourceDraftVersion: scheduleStore.appliedDraft?.version,
  participatingCourseIds: scheduleStore.workbenchParticipationIds.length ? [...scheduleStore.workbenchParticipationIds] : undefined,
} : undefined)
const chat = useAgentConversation(chatContext, { workbench: () => optimizationWorkbench.value, focus: questionFocus })
const {
  chatSessionId, messages, chatDraft, isChatOpen, isAsking, isResetting, chatBusy,
  storageWarning, chatBodyRef, atBottom, hasUnread, scrollToLatest, handleChatScroll,
  sendChat, resetChatSession, handlePendingAction,
  stopCurrentRequest, requestControlSupported, chatChoicesSupported, canStop, isStopping, sendChoice,
} = chat

provide(assistantFocusKey, { supported: chatChoicesSupported, focus: assistantFocus, ask(focus) {
  assistantFocus.value = focus
  openChat()
} })

const edgeStyle = ref<Record<string, string>>({})
function handleEdgeHover(e: MouseEvent) {
  const target = e.currentTarget as HTMLElement
  const rect = target.getBoundingClientRect()
  edgeStyle.value = {
    '--x': `${e.clientX - rect.left}px`,
    '--y': `${e.clientY - rect.top}px`,
    '--hover-opacity': '1'
  }
}
function handleEdgeLeave() {
  edgeStyle.value = { ...edgeStyle.value, '--hover-opacity': '0' }
}

function canAccessStep(index: number) {
  return index <= highestUnlockedStepIndex.value
}

function stepState(index: number) {
  if (index === currentStepIndex.value) return 'active'
  if (!canAccessStep(index)) return 'locked'
  return 'pending'
}

function enforceStepGuard(path: string) {
  const targetIndex = scheduleSteps.findIndex((item) => item.path === path)
  if (targetIndex === -1) return true
  if (!semesters.loaded || canAccessStep(targetIndex)) return true
  // A direct export link can restore a previously saved timetable after a reload.
  if (path === '/export' && semesters.selected?.hasSavedSchedule) return true

  const fallbackPath = scheduleSteps[highestUnlockedStepIndex.value]!.path
  if (route.path !== fallbackPath) {
    router.replace(fallbackPath)
  }
  return false
}

watch(selectedSemester, (value, oldValue) => {
  if (semesterOptions.value.some(item => item.value === oldValue && item.needsSchedule)) lastSchedulingSemester = oldValue
  if (isFullScreenPage.value) return

  const current = semesterOptions.value.find((item) => item.value === value)
  if (current && !current.needsSchedule) {
    if (route.path !== '/history-export' && route.path !== '/settings') {
      showHistorySemester()
    }
    return
  }

  const previous = semesterOptions.value.find((item) => item.value === oldValue)
  if (previous && !previous.needsSchedule && route.path === '/history-export') {
    router.replace(scheduleSteps[highestUnlockedStepIndex.value]!.path)
  }
})

watch(
  [() => route.path, isHistoryMode, highestUnlockedStepIndex],
  ([path, historyMode]) => {
    if (isFullScreenPage.value) return

    if (historyMode) {
      if (path !== '/history-export' && path !== '/settings') {
        showHistorySemester()
      }
      return
    }

    enforceStepGuard(path)
  },
  { immediate: true },
)

watch(
  () => route.path,
  (path) => {
    const previousIndex = scheduleSteps.findIndex((item) => item.path === previousPath.value)
    const nextIndex = scheduleSteps.findIndex((item) => item.path === path)

    if (path === '/settings') {
      slideTransitionName.value = 'settings-in'
    } else if (previousPath.value === '/settings') {
      slideTransitionName.value = 'settings-back'
    } else if (previousIndex !== -1 && nextIndex !== -1) {
      slideTransitionName.value = nextIndex >= previousIndex ? 'slide-left' : 'slide-right'
    } else {
      slideTransitionName.value = 'slide-left'
    }

    previousPath.value = path
  },
)

async function handleLogout() {
  try {
    await ElMessageBox.confirm('确认退出登录吗？', '退出登录', {
      type: 'warning',
      confirmButtonText: '确认',
      cancelButtonText: '取消',
    })
    systemSettingsStore.resetSession()
    authStore.logout()
    router.replace('/login')
  } catch {
    // canceled
  }
}

function goSettings() {
  if (route.path !== '/settings') {
    router.push('/settings')
  }
}

const library=ref<InstanceType<typeof AgentLibrary>>()
const dialogue=ref<InstanceType<typeof AgentDialogue>>()
const optimizer=ref<InstanceType<typeof ScheduleOptimizationPanel>>()
const blocked=computed(()=>chatBusy.value || optimizationApplying.value || scheduleStore.semesterBusy)
const dialog=reactive(useAgentDialog(chat,()=>({
  username:chatContext.value?.username||'',semester:chatContext.value?.semester||'',
  dirty:scheduleStore.workbenchDirty,blocked:blocked.value,optimizing:optimizer.value?.pending,
})))
const askingReset=ref(false)
watch([isChatOpen,selectedSemester,()=>authStore.username,()=>route.path],()=>{askingReset.value=false})
function newSession(){
  if(askingReset.value||blocked.value||dialog.committing)return
  dialog.park()
  askingReset.value=true
  chat.addMessage('assistant','新建对话会清空这里的聊天记录和未完成的事项，已经保存的业务数据会保留。现在要新建对话吗？')
  void scrollToLatest()
}
async function confirmNewSession(){
  const previous=chatSessionId.value
  await resetChatSession(true)
  if(previous!==chatSessionId.value)dialog.reset()
}
function openLibrary(){
  askingReset.value=false
  dialog.park()
  library.value?.open()
}
function localReply(text:string){
  chatDraft.value=''
  chat.addMessage('user',text)
  void scrollToLatest()
}
async function submitAssistant() {
  const text=chatDraft.value.trim()
  if(!text||dialog.committing||optimizationApplying.value||scheduleStore.semesterBusy)return
  if(secretPattern.test(text)){
    chatDraft.value=''
    ElMessage.warning('请勿把密码或密钥发到对话中。创建账号时会提供安全输入位置。')
    return
  }
  if(isAsking.value){
    if(!dialog.interruptChat())return
    if(/^(?:停止|停一下|先停|先停一下|暂停|取消|算了)[吧。！!]*$/.test(text)){
      chatDraft.value=''
      return
    }
  }
  if(blocked.value)return
  if(askingReset.value){
    askingReset.value=false
    if(agree(text)||/^(?:确认|确定|是的，?)?新建(?:会话|对话)?[吧。！!]*$/.test(text)){
      localReply(text)
      void confirmNewSession()
      return
    }
    if(decline(text)){
      localReply(text)
      chat.addMessage('assistant','好，保留当前对话。')
      return
    }
  }
  if(/^(?:请|帮我|我想)?(?:新建|开启|开个新)(?:一段|一个)?(?:对话|会话)[吧。！!]*$/.test(text)){
    localReply(text)
    newSession()
    return
  }
  if(/^(?:请|麻烦)?(?:帮我|给我)?(?:把|将)?(?:这份|这个|本次|一下)?(?:结果|分析|核验|检查|明细)?(?:下载|导出)(?:一下|成)?(?:分析|核验|检查)?(?:报告|明细|结果|表格|文件)?[吧。！!]*$/.test(text)&&dialogue.value?.download()){
    localReply(text)
    chat.addMessage('assistant','已生成报告，浏览器将下载 CSV 文件。')
    return
  }
  const last=messages.value[messages.value.length - 1]
  if(!dialog.current){
    if(last?.actionStatus==='pending' && last.action && !last.action.type.startsWith('schedule_optimization') && (consent(text)||explicitWrite(text,'MOVE')||decline(text))){
      if(!decline(text)&&!explicitWrite(text,'MOVE')){
        chatDraft.value=''
        last.actionError='还没有调课。请明确告诉我是否按上面的时间调课。'
        return
      }
      localReply(text)
      void handlePendingAction(last,explicitWrite(text,'MOVE'))
      return
    }
    if(last?.choice&&chatChoicesSupported.value){
      const response=choiceReply(last.choice,text,messages.value[messages.value.length - 2]?.content)
      if(typeof response==='string'){
        localReply(text)
        chat.addMessage('assistant',response).choice=last.choice
        return
      }
      if(response){
        chatDraft.value=''
        void sendChoice(text,response)
        return
      }
    }
    if(optimizer.value?.reply(text)){localReply(text);return}
    if(last?.choice||last?.actionStatus==='pending'||optimizer.value?.pending||
      (last?.runtimeStatus==='clarify' && /^(?:先|换|不|另外|算了|再问|帮我查|查询|查看|统计|试排|导入|新增|删除|修改)/.test(text)))dialog.park()
  }
  if(!await dialog.dispatch(text))void sendChat()
}
function assistantKey(event:KeyboardEvent){
  if(!event.isComposing&&event.key==='Enter'&&!event.shiftKey){
    event.preventDefault()
    submitAssistant()
  }
}
watch(()=>route.path,(path,old)=>{
  if(path!==old && !isLoginPage.value && isChatOpen.value && !dialog.committing && !optimizationApplying.value)dialog.park()
})
function openChat() {
  isChatOpen.value = true
}

function closeChat() {
  isChatOpen.value = false
}

function handleGlobalKeydown(e: KeyboardEvent) {
  if (isLoginPage.value || isEntryPage.value || !systemSettingsStore.enableTabShortcut) return
  if (e.key !== 'Tab' || e.shiftKey || e.ctrlKey || e.altKey || e.metaKey || e.isComposing || e.repeat || e.defaultPrevented) return
  const target = e.target
  if (target instanceof Element && target.closest('input, textarea, select, button, a, [contenteditable], [role="textbox"], [role="combobox"], [role="dialog"]')) return
  e.preventDefault()
  if (isChatOpen.value) closeChat()
  else openChat()
}

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown)
  window.addEventListener('agent-schedule-updated', onAgentScheduleUpdated)
})

onBeforeUnmount(() => {
  window.removeEventListener('keydown', handleGlobalKeydown)
  window.removeEventListener('agent-schedule-updated', onAgentScheduleUpdated)
})
</script>

<template>
  <div class="app-root">
    <!-- 左侧折叠边 (默认收起时显示) -->
    <div
      v-if="!isLoginPage"
      class="sidebar-toggle-edge"
      :class="{ 'is-hidden': isChatOpen }"
      @mousemove="handleEdgeHover"
      @mouseleave="handleEdgeLeave"
      @click="openChat"
      :style="edgeStyle"
      title="展开排课助手"
    >
      <el-icon class="toggle-icon"><ArrowRight /></el-icon>
      <span class="vertical-text">排课助手</span>
    </div>

    <!-- Agent 侧边栏 -->
    <aside v-if="!isLoginPage" class="agent-sidebar" :class="{ 'is-open': isChatOpen }">
      <header class="assistant-header">
        <h3>智能助手</h3>
        <el-button v-if="dialog.caps?.library" link type="primary" :disabled="blocked || dialog.committing" @click="openLibrary">制度库</el-button>
        <button class="assistant-close" type="button" aria-label="收起面板" @click="closeChat">
          <el-icon><ArrowLeft /></el-icon>
        </button>
      </header>

      <AgentLibrary v-if="dialog.caps?.library" ref="library" :semester="selectedSemester" :username="authStore.username"
        :write="dialog.caps.write" :blocked="blocked || dialog.committing || scheduleStore.workbenchDirty" />

      <div ref="chatBodyRef" class="assistant-body" role="log" aria-label="本轮聊天记录" aria-live="polite" tabindex="0" @scroll="handleChatScroll">
        <p v-if="!messages.length" class="assistant-empty">直接告诉我你想查什么，或希望怎样排课。</p>
        <article v-for="message in messages" :key="message.id" class="assistant-msg"
          :class="[message.role === 'user' ? 'user' : 'bot', { 'is-error': message.status === 'error' || message.status === 'interrupted' }]"
          :data-message-id="message.id">
          <span class="role">{{ message.role === 'user' ? '你' : '助手' }}</span>
          <p v-if="message.provider && !message.runtimeStatus" class="engine-hint">引擎：{{ message.provider }} / {{ message.model || '-' }}</p>
          <div v-if="message.status === 'pending'" class="reply-thinking" role="status">
            <span class="thinking-dots" aria-hidden="true"><i></i><i></i><i></i></span>
            <span class="thinking-label">正在处理</span>
          </div>
          <p v-else-if="message.choice?.kind === 'slots'" class="reply-content">{{ conversationCopy(message.choice.summary) }}</p>
          <div v-else-if="message.html" class="reply-content" v-html="conversationCopy(message.html)"></div>
          <p v-else class="reply-content">{{ message.role === 'assistant' ? conversationCopy(message.content) : message.content }}</p>
          <AgentChoiceList v-if="message.choice && message.id === messages[messages.length - 1]?.id && !dialog.current" conversation :choice="message.choice" :disabled="chatBusy || optimizationApplying || !chatChoicesSupported"
            @select="sendChoice" />
          <details v-if="message.details" class="reply-content">
            <summary>查看课程明细、统计与范围说明</summary>
            <div v-if="message.detailsHtml" v-html="message.detailsHtml"></div>
            <p v-else>{{ message.details }}</p>
          </details>
          <p v-if="message.runtimeStatus === 'partial'" class="action-state">本次仅完成部分分析，限制见回答说明。</p>
          <details v-if="message.evidence?.length" class="reply-content">
            <summary>数据来源（{{ message.evidence.length }}）</summary>
            <ol><li v-for="source in message.evidence" :key="source.evidence_ref">{{ evidenceLabel(source) }}</li></ol>
          </details>
          <div v-if="message.action && !message.action.type.startsWith('schedule_optimization')" class="assistant-confirm">
            <div class="confirm-title">调课操作</div>
            <pre>{{ conversationCopy(message.action.summary || '') }}</pre>
            <p v-if="message.actionStatus === 'confirmed'" class="action-state">已执行</p>
            <p v-else-if="message.actionStatus === 'cancelled'" class="action-state">已取消</p>
            <p v-else-if="message.actionStatus === 'superseded'" class="action-state">此预览已被替换或已失效，请以最新预览为准。</p>
            <p v-if="message.actionError" class="action-error" role="alert">{{ message.actionError }}</p>
            <p v-if="message.actionStatus === 'pending' && message.id === messages[messages.length - 1]?.id">按上面的安排调课，可以吗？</p>
            <p v-if="message.actionStatus === 'applying'">正在提交…</p>
          </div>
        </article>
        <AgentDialogue ref="dialogue" :dialog="dialog" />
        <ScheduleOptimizationPanel ref="optimizer" conversation v-if="!dialog.current && isChatOpen && selectedSemester && chatSessionId && authStore.isLoggedIn"
          :semester="selectedSemester" :session-id="chatSessionId" :workbench="optimizationWorkbench"
          :can-edit="authStore.roles.includes('ADMIN')" :chat-busy="chatBusy" @applying="setOptimizationApplying" />
      </div>

      <footer class="assistant-footer">
        <el-button v-if="hasUnread || !atBottom" class="assistant-latest" size="small" @click="scrollToLatest">
          {{ hasUnread ? '有新消息，回到最新' : '回到最新消息' }}
        </el-button>
        <el-tag v-if="chatChoicesSupported && assistantFocus" closable @close="assistantFocus = undefined">
          {{ focusLabel(assistantFocus) }}
        </el-tag>
        <p v-if="storageWarning" class="assistant-storage-warning" role="alert">{{ storageWarning }}</p>
        <el-input
          :disabled="optimizationApplying || dialog.committing"
          v-model="chatDraft"
          type="textarea"
          :rows="3"
          resize="none"
          maxlength="4000"
          show-word-limit
          placeholder="输入需求或回复助手，Shift + Enter 换行"
          @keydown="assistantKey"
        />
        <div class="assistant-actions">
          <el-tooltip content="新建会话" placement="top">
            <el-button
              class="assistant-new-session"
              :icon="Plus"
              circle
              :disabled="blocked || dialog.committing"
              :loading="isResetting"
              aria-label="新建会话"
              @click="newSession"
            />
          </el-tooltip>
          <el-button v-if="isAsking && requestControlSupported" :disabled="!canStop || isStopping" :loading="isStopping" @click="stopCurrentRequest">停止本轮</el-button>
          <el-button type="primary" :disabled="(blocked && !isAsking) || dialog.committing || optimizationApplying || scheduleStore.semesterBusy" @click="submitAssistant">发送</el-button>
        </div>
      </footer>
    </aside>

    <!-- 主界面 -->
    <main class="app-main" :inert="optimizationApplying || undefined">
      <router-view v-if="isFullScreenPage" />
      <section v-else class="layout">
        <div class="bg-layer"></div>

        <header class="top-header">
          <div class="header-left">
            <h1>智能排课平台</h1>
            <span class="header-title">{{ pageTitle }}</span>
          </div>

          <div class="header-right">
            <div
              class="semester-controls"
              :class="{ 'is-hidden': isSettingsPage }"
              :aria-hidden="isSettingsPage"
            >
              <el-select v-model="selectedSemester" class="semester-select" placeholder="选择学期" :disabled="!semesters.loaded || scheduleStore.semesterBusy">
                <el-option
                  v-for="item in semesterOptions"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                >
                  <div class="semester-option">
                    <span>{{ item.label }}</span>
                    <el-tag size="small" :type="item.needsSchedule ? 'warning' : 'info'">
                      {{ item.needsSchedule ? '需排课' : '历史课表' }}
                    </el-tag>
                  </div>
                </el-option>
              </el-select>

              <el-tag
                class="semester-state"
                :type="selectedSemesterMeta.needsSchedule ? 'warning' : 'info'"
              >
                {{ selectedSemesterMeta.needsSchedule ? '当前为排课学期' : '当前为历史课表' }}
              </el-tag>
            </div>
            <span class="username">{{ authStore.username || 'admin' }}</span>
            <el-button class="settings-entry" :icon="Setting" @click="goSettings">设置</el-button>
            <el-button text type="primary" @click="handleLogout">退出登录</el-button>
          </div>
        </header>

        <div class="layout-body">
          <main class="main" :class="{ immersive: isHistoryMode }">
            <div
              class="tracker-slot"
              :class="{ 'is-collapsed': !isTrackerVisible }"
              :aria-hidden="!isTrackerVisible"
            >
              <div class="tracker-clip">
                <div class="tracker">
                  <div class="tracker-flow">
                    <template v-for="(item, index) in scheduleSteps" :key="item.key">
                      <div class="flow-step" :class="`state-${stepState(index)}`">
                        <span class="flow-dot" aria-hidden="true">{{ index + 1 }}</span>
                        <span class="step-name">{{ item.title }}</span>
                      </div>
                      <span
                        v-if="index < scheduleSteps.length - 1"
                        class="flow-connector"
                        :class="{ active: index < currentStepIndex }"
                      ></span>
                    </template>
                  </div>
                </div>
              </div>
            </div>

            <el-alert v-if="semesters.error && !isSettingsPage" :title="semesters.error" type="error" :closable="false" show-icon />
            <el-button v-if="semesters.error && !isSettingsPage" @click="reloadSemesters">重新加载学期</el-button>
            <router-view v-if="semesters.loaded || isSettingsPage" v-slot="{ Component, route: currentRoute }">
              <transition :name="slideTransitionName" mode="out-in">
                <component :is="Component" :key="currentRoute.path + (isSettingsPage ? '' : ':' + selectedSemester)" />
              </transition>
            </router-view>
          </main>
        </div>
      </section>
    </main>
  </div>
</template>
<style scoped>
/* ================= 全局基础容器 ================= */
.app-root {
  display: flex;
  height: 100vh;
  width: 100vw;
  overflow: hidden;
  background: #f4f6fa;
}

.app-main {
  flex: 1;
  min-width: 0;
  height: 100vh;
  overflow-y: auto;
  scrollbar-gutter: stable;
  position: relative;
  background: #f4f6fa;
  contain: layout style;
}

/* ================= 左侧折叠边 ================= */
.sidebar-toggle-edge {
  width: 36px;
  background: #fff;
  border-right: 1px solid #e0e7f0;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding-top: 20px;
  cursor: pointer;
  transition: all 0.4s cubic-bezier(0.16, 1, 0.3, 1);
  z-index: 10;
  flex-shrink: 0;
  position: relative;
  overflow: hidden;
  opacity: 1;
  filter: blur(0);
}

.sidebar-toggle-edge.is-hidden {
  width: 0;
  opacity: 0;
  filter: blur(8px);
  border-right-color: transparent;
  padding-top: 20px; /* Keep padding to avoid vertical jump */
  pointer-events: none;
}

.sidebar-toggle-edge::before {
  content: '';
  position: absolute;
  top: 0; left: 0; right: 0; bottom: 0;
  pointer-events: none;
  background: radial-gradient(
    circle 60px at var(--x, 50%) var(--y, 50%),
    rgba(99, 102, 241, 0.15) 0%,
    rgba(236, 72, 153, 0.1) 50%,
    transparent 100%
  );
  opacity: var(--hover-opacity, 0);
  transition: opacity 0.3s ease;
  z-index: 0;
}

.sidebar-toggle-edge:hover {
  background: #f8fafc;
  width: 40px;
}

.toggle-icon, .vertical-text {
  position: relative;
  z-index: 1;
}

.toggle-icon {
  font-size: 16px;
  color: #64748b;
  margin-bottom: 24px;
}

.vertical-text {
  writing-mode: vertical-rl;
  text-orientation: mixed;
  color: #334155;
  font-size: 13px;
  font-weight: 600;
  letter-spacing: 4px;
}

/* ================= Agent 侧边栏 ================= */
.agent-sidebar {
  width: 0;
  flex-shrink: 0;
  background: #fff;
  border-right: 1px solid #e0e7f0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  transition: width 0.4s cubic-bezier(0.16, 1, 0.3, 1);
  will-change: width;
  transform: translateZ(0);
  contain: strict;
}

.agent-sidebar.is-open {
  width: 380px;
}

.assistant-header {
  padding: 12px 20px;
  border-bottom: 1px solid #edf2f7;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-shrink: 0;
  min-width: 380px;
}

.assistant-header h3 {
  flex: 1;
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: #1e293b;
}

.assistant-close {
  width: 32px;
  height: 32px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: #64748b;
  font-size: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.2s;
}

.assistant-close:hover {
  background: #f1f5f9;
  border-color: #e2e8f0;
  color: #0f172a;
}

.assistant-body {
  padding: 16px 20px;
  display: flex;
  flex-direction: column;
  gap: 16px;
  flex: 1;
  min-height: 0;
  overflow-y: scroll;
  scrollbar-gutter: stable;
  overflow-anchor: none;
  overscroll-behavior: contain;
  min-width: 380px;
}

.assistant-body::-webkit-scrollbar { width: 8px; }
.assistant-body::-webkit-scrollbar-track { background: var(--app-bg-start); }
.assistant-body::-webkit-scrollbar-thumb { background: var(--app-text-secondary); border-radius: 8px; border: 2px solid var(--app-bg-start); }

.assistant-msg {
  flex-shrink: 0;
  min-width: 0;
  border-radius: 12px;
  padding: 12px 16px;
}

.assistant-empty { color: var(--app-text-secondary); font-size: 13px; line-height: 1.6; }
.assistant-storage-warning, .assistant-msg .action-error { margin: 6px 0 0; color: var(--el-color-danger); font-size: 12px; }
.assistant-msg .action-state { margin-top: 8px; font-size: 12px; }
.assistant-latest { justify-self: center; }

.assistant-msg.user {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  align-self: flex-end;
  max-width: 90%;
}

.assistant-msg.bot {
  background: #fff;
  border: 1px solid #e2e8f0;
  align-self: flex-start;
  width: 100%;
}

.assistant-msg.is-error { border-color: var(--el-color-danger); }

.assistant-msg .role {
  display: inline-block;
  margin-bottom: 6px;
  font-size: 11px;
  color: #64748b;
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.5px;
}

.assistant-msg p {
  margin: 0;
  font-size: 14px;
  line-height: 1.6;
  color: #334155;
  white-space: pre-wrap;
}

.assistant-msg .engine-hint {
  margin-bottom: 8px;
  font-size: 11px;
  color: #94a3b8;
}

.assistant-msg .reply-content {
  font-size: 14px;
  line-height: 1.65;
  color: #1e293b;
  word-break: break-word;
}

.reply-content :deep(h1), .reply-content :deep(h2), .reply-content :deep(h3), .reply-content :deep(h4) {
  margin: 12px 0 8px;
  font-weight: 700;
  color: #0f172a;
}
.reply-content :deep(h1) { font-size: 18px; }
.reply-content :deep(h2) { font-size: 16px; }
.reply-content :deep(h3) { font-size: 14px; }
.reply-content :deep(p) { margin: 6px 0; }
.reply-content :deep(ul), .reply-content :deep(ol) { margin: 6px 0; padding-left: 20px; }
.reply-content :deep(li) { margin: 4px 0; }
.reply-content :deep(code) {
  background: #f1f5f9;
  color: #be123c;
  padding: 2px 6px;
  border-radius: 4px;
  font-size: 13px;
  font-family: 'Consolas', 'Courier New', monospace;
}
.reply-content :deep(pre) {
  background: #f8fafc;
  border: 1px solid #e2e8f0;
  border-radius: 8px;
  padding: 12px 16px;
  overflow-x: auto;
  margin: 8px 0;
}
.reply-content :deep(pre code) { background: transparent; color: #334155; padding: 0; }
.reply-content :deep(table) { border-collapse: collapse; margin: 8px 0; font-size: 13px; width: 100%; }
.reply-content :deep(th), .reply-content :deep(td) { border: 1px solid #e2e8f0; padding: 6px 10px; text-align: left; }
.reply-content :deep(th) { background: #f8fafc; font-weight: 600; }
.reply-content :deep(blockquote) { border-left: 3px solid #cbd5e1; margin: 8px 0; padding: 4px 14px; color: #64748b; background: #f8fafc; border-radius: 0 6px 6px 0; }

/* ================= 助手回复动效 ================= */
.reply-thinking {
  display: flex;
  width: fit-content;
  align-items: center;
  gap: 9px;
  padding: 3px 0;
  color: #64748b;
  font-size: 13px;
  line-height: 1.6;
  animation: thinking-in 0.24s ease;
}

.thinking-dots {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.thinking-dots i {
  width: 4px;
  height: 4px;
  border-radius: 999px;
  background: #94a3b8;
  animation: thinking-breathe 1.5s cubic-bezier(0.4, 0, 0.2, 1) infinite;
}

.thinking-dots i:nth-child(2) { animation-delay: 0.18s; }
.thinking-dots i:nth-child(3) { animation-delay: 0.36s; }

.thinking-label {
  letter-spacing: 0.02em;
  opacity: 0.9;
}

@keyframes thinking-breathe {
  0%, 100% { opacity: 0.28; transform: translateY(0); }
  45% { opacity: 1; transform: translateY(-1px); }
}

@keyframes thinking-in {
  from { opacity: 0; transform: translateY(3px); }
  to { opacity: 1; transform: translateY(0); }
}

@keyframes soft-in {
  from { opacity: 0; transform: translateY(6px); }
  to { opacity: 1; transform: translateY(0); }
}

@media (prefers-reduced-motion: reduce) {
  .thinking-dots i { animation: none; opacity: 0.6; }
  .reply-thinking,
  .assistant-confirm {
    animation: none;
  }
}

.assistant-confirm { margin-top: 12px; padding: 12px; border: 1px solid #bae6fd; border-radius: 8px; background: #f0f9ff; animation: soft-in 0.28s cubic-bezier(0.16, 1, 0.3, 1); }
.confirm-title { margin-bottom: 8px; font-size: 13px; font-weight: 700; color: #0369a1; }
.assistant-confirm pre { margin: 0; white-space: pre-wrap; font-size: 13px; line-height: 1.5; color: #0c4a6e; font-family: inherit; }
.confirm-actions { margin-top: 12px; display: flex; justify-content: flex-end; gap: 8px; }

.assistant-footer {
  flex-shrink: 0;
  padding: 16px 20px 20px;
  border-top: 1px solid #edf2f7;
  display: grid;
  gap: 12px;
  background: #fff;
  min-width: 380px;
}

.assistant-footer :deep(.el-textarea__inner) {
  border-radius: 12px;
  border: 1px solid #cbd5e1;
  box-shadow: none;
  font-size: 14px;
  padding: 10px 12px;
  transition: border-color 0.2s, box-shadow 0.2s;
}

.assistant-footer :deep(.el-textarea__inner:focus) {
  border-color: #3b82f6;
  box-shadow: 0 0 0 3px rgba(59, 130, 246, 0.1);
}

.assistant-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.assistant-actions :deep(.el-button) { border-radius: 10px; }
.assistant-new-session { border-color: #cbd5e1; color: #475569; }
.assistant-new-session:hover { border-color: #94a3b8; color: #0f172a; background: #f8fafc; }

/* ================= 业务主内容区 ================= */
.layout {
  min-height: 100vh;
  padding: 16px 24px;
  position: relative;
  background: linear-gradient(160deg, #f8fafc 0%, #f1f5f9 58%, #f8fafc 100%);
}

.bg-layer {
  position: absolute;
  inset: 0;
  pointer-events: none;
  background-image: linear-gradient(rgba(148, 163, 184, 0.08) 1px, transparent 1px), linear-gradient(90deg, rgba(148, 163, 184, 0.08) 1px, transparent 1px);
  background-size: 44px 44px;
  mask-image: radial-gradient(circle at 50% 50%, #000 42%, transparent 90%);
}

.top-header, .layout-body { position: relative; z-index: 1; }

.top-header {
  min-height: 66px;
  padding: 0 16px;
  border-radius: 12px;
  border: 1px solid rgba(203, 213, 225, 0.6);
  background: rgba(255, 255, 255, 0.94);
  box-shadow: 0 4px 16px rgba(15, 23, 42, 0.04);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.header-left { display: flex; align-items: center; gap: 14px; }
.header-left h1 { margin: 0; font-size: 18px; color: #0f172a; font-weight: 700; }
.header-title { color: #64748b; font-size: 13px; font-weight: 500; }

.header-right { display: flex; align-items: center; gap: 12px; }

.semester-controls {
  display: flex;
  align-items: center;
  gap: 12px;
  max-width: 360px;
  margin-right: 0;
  overflow: hidden;
  opacity: 1;
  filter: blur(0);
  visibility: visible;
  transition:
    max-width 220ms cubic-bezier(0.4, 0, 0.2, 1),
    margin-right 220ms cubic-bezier(0.4, 0, 0.2, 1),
    opacity 200ms ease,
    filter 220ms ease,
    visibility 0s linear 0s;
}

.semester-controls.is-hidden {
  max-width: 0;
  margin-right: -12px;
  opacity: 0;
  filter: blur(5px);
  visibility: hidden;
  pointer-events: none;
  transition:
    max-width 220ms cubic-bezier(0.4, 0, 0.2, 1),
    margin-right 220ms cubic-bezier(0.4, 0, 0.2, 1),
    opacity 200ms ease,
    filter 220ms ease,
    visibility 0s linear 220ms;
}

.semester-select { width: 240px; }
.semester-option { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.semester-state {
  min-width: 104px;
  justify-content: center;
  border-radius: 999px;
  transition: background-color 180ms ease, border-color 180ms ease, color 180ms ease;
}
.username {
  min-height: 34px;
  padding: 0 14px;
  border-radius: 999px;
  border: 1px solid #e2e8f0;
  background: #f8fafc;
  color: #334155;
  display: inline-flex;
  align-items: center;
  font-size: 13px;
  font-weight: 600;
}

.settings-entry {
  height: 34px;
  padding: 0 14px;
  border-radius: 999px;
  border-color: #e2e8f0;
  background: #ffffff;
  color: #334155;
  font-size: 13px;
  font-weight: 600;
}

.settings-entry:hover {
  border-color: #cbd5e1;
  background: #f8fafc;
  color: #0f172a;
}

.layout-body {
  margin-top: 16px;
  min-height: calc(100vh - 114px);
  padding-bottom: 12px;
}

.main {
  min-width: 0;
  border-radius: 12px;
  border: 1px solid rgba(203, 213, 225, 0.6);
  background: rgba(255, 255, 255, 0.96);
  box-shadow: 0 8px 24px rgba(15, 23, 42, 0.05);
  padding: 16px;
  overflow: hidden;
}

.main.immersive { padding: 12px; }

.tracker-slot {
  display: grid;
  grid-template-rows: 1fr;
  margin-bottom: 16px;
  transition:
    grid-template-rows 220ms cubic-bezier(0.4, 0, 0.2, 1),
    margin-bottom 220ms cubic-bezier(0.4, 0, 0.2, 1),
    opacity 160ms ease;
}

.tracker-slot.is-collapsed {
  grid-template-rows: 0fr;
  margin-bottom: 0;
  opacity: 0;
  pointer-events: none;
}

.tracker-clip {
  min-height: 0;
  overflow: hidden;
}

.tracker {
  border-radius: 10px;
  border: 1px solid #e2e8f0;
  background: rgba(248, 250, 252, 0.6);
  padding: 12px 16px;
}
.tracker-flow { display: flex; align-items: center; gap: 0; }
.flow-step { flex: 0 0 auto; display: flex; align-items: center; gap: 8px; }
.flow-dot {
  width: 20px; height: 20px; border-radius: 50%;
  background: #e2e8f0; color: #64748b;
  display: inline-flex; align-items: center; justify-content: center;
  font-size: 11px; font-weight: 700; z-index: 1;
}
.step-name { font-size: 13px; color: #64748b; font-weight: 600; white-space: nowrap; }
.flow-connector { flex: 1; min-width: 32px; height: 1px; margin: 0 12px; background: #e2e8f0; }
.flow-connector.active { background: #94a3b8; }
.state-active .flow-dot { background: #cbd5e1; color: #1e293b; }
.state-active .step-name { color: #1e293b; }
.state-locked { opacity: 0.5; }

.slide-left-enter-active, .slide-left-leave-active, .slide-right-enter-active, .slide-right-leave-active {
  transition: opacity 220ms ease, transform 220ms cubic-bezier(0.4, 0, 0.2, 1);
}
.slide-left-enter-from, .slide-right-leave-to { opacity: 0; transform: translateX(20px); }
.slide-left-leave-to, .slide-right-enter-from { opacity: 0; transform: translateX(-20px); }

/* 设置页竖向翻页：进入从上往下，返回从下往上 */
.settings-in-enter-active,
.settings-in-leave-active,
.settings-back-enter-active,
.settings-back-leave-active {
  transition: opacity 220ms ease, transform 220ms cubic-bezier(0.4, 0, 0.2, 1);
  will-change: opacity, transform;
  backface-visibility: hidden;
}

/* 进入设置从下往上，返回从上往下 */
.settings-in-enter-from { opacity: 0; transform: translateY(20px); }
.settings-in-leave-to { opacity: 0; transform: translateY(-10px); }
.settings-back-enter-from { opacity: 0; transform: translateY(-20px); }
.settings-back-leave-to { opacity: 0; transform: translateY(10px); }

@media (max-width: 1100px) {
  .top-header { height: auto; padding: 14px; flex-direction: column; align-items: flex-start; }
  .header-right { width: 100%; flex-wrap: wrap; }
}
@media (max-width: 920px) {
  .agent-sidebar.is-open { position: absolute; left: 0; top: 0; height: 100vh; z-index: 100; box-shadow: 10px 0 30px rgba(0,0,0,0.1); }
  .layout { padding: 10px; }
}
</style>
