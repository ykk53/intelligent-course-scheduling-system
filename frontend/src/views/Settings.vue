<script setup lang="ts">
import SemesterSettings from '@/components/SemesterSettings.vue'
import { computed, onMounted, reactive, ref, watch } from 'vue'
import type { Component } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { ArrowLeft, Calendar, ChatDotRound, InfoFilled, SetUp } from '@element-plus/icons-vue'
import { onBeforeRouteLeave, useRouter } from 'vue-router'
import { useSystemSettingsStore } from '@/stores/systemSettings'
import type { PeriodKey } from '@/stores/systemSettings'
import { useAuthStore } from '@/stores/auth'
import { useSemesterStore } from '@/stores/semesters'
import { useCourseImportSettings } from '@/composables/useCourseImportSettings'
import { defaultScheduleRules, totalPeriods } from '@/utils/scheduleRules'
import { SYSTEM_NAME, SYSTEM_VERSION, versionHistory } from '@/constants/version'

defineOptions({ name: 'SystemSettings' })

type SettingsSectionKey = 'rules' | 'semesters' | 'assistant' | 'about'

const settings = useSystemSettingsStore()
const router = useRouter()
const activeSection = ref<SettingsSectionKey>('rules')

const auth = useAuthStore()
const semesters = useSemesterStore()
const { excludeInternationalStudents, autoFillCampusByGrade, campusGrade, storageError } = useCourseImportSettings(() => semesters.selectedCode)
// The memory always keeps a valid two-digit grade; the input may hold a partial value until blur.
const gradeInput = ref(campusGrade.value)
const campusGradeExample = computed(() => `软工${campusGrade.value}1`)
watch(campusGrade, value => { if (gradeInput.value !== value) gradeInput.value = value })
watch(gradeInput, value => {
  const digits = value.replace(/\D/g, '').slice(0, 2)
  if (digits !== value) gradeInput.value = digits
  if (/^\d{2}$/.test(digits)) campusGrade.value = digits
})
function restoreGradeInput() { if (!/^\d{2}$/.test(gradeInput.value)) gradeInput.value = campusGrade.value }
const draft = reactive(defaultScheduleRules())
const saving = ref(false)
const isAdmin = computed(() => auth.roles.includes('ADMIN'))
const total = computed(() => totalPeriods(draft))
const dirty = computed(() => settings.rules !== null && JSON.stringify(draft) !== JSON.stringify(settings.rules))
const canEdit = computed(() => isAdmin.value && settings.rules !== null && !saving.value)
const supportsSolveTime = computed(() => settings.rules?.solveTimeLimitMinutes != null)
const customSolveTime = ref(false)
const solveTimePreset = computed({
  get: () => customSolveTime.value || ![2, 5, 10].includes(draft.solveTimeLimitMinutes ?? 2)
    ? 'custom' : String(draft.solveTimeLimitMinutes ?? 2),
  set: (value: string) => {
    customSolveTime.value = value === 'custom'
    if (value !== 'custom') draft.solveTimeLimitMinutes = Number(value)
  },
})
const validSolveTime = computed(() => !supportsSolveTime.value ||
  (Number.isInteger(draft.solveTimeLimitMinutes) && draft.solveTimeLimitMinutes! >= 1 && draft.solveTimeLimitMinutes! <= 10))

function cancelChanges() {
  if (settings.rules) Object.assign(draft, JSON.parse(JSON.stringify(settings.rules)))
  customSolveTime.value = false
}

function restoreDefaults() {
  const version = draft.version
  Object.assign(draft, defaultScheduleRules(), { version })
  if (!supportsSolveTime.value) delete draft.solveTimeLimitMinutes
  customSolveTime.value = false
}

async function loadRules() {
  try {
    const loaded = await settings.loadSettings()
    Object.assign(draft, JSON.parse(JSON.stringify(loaded)))
    if (loaded.solveTimeLimitMinutes == null) delete draft.solveTimeLimitMinutes
  }
  catch { /* The visible error includes retry and keeps editing disabled. */ }
}

async function saveRules() {
  if (!canEdit.value || !dirty.value || !validSolveTime.value) return
  saving.value = true
  try {
    // Construct a plain payload because reactive proxies cannot be structured-cloned.
    await settings.saveSettings(JSON.parse(JSON.stringify(draft)))
    cancelChanges()
    await ElMessageBox.alert(
      '最长求解时间从下一次启动排课起生效，包括补排；正在运行的任务保持原时长。时段节数、重合及跨段规则将在清空已排课程后的下一次全量重排时生效。',
      '排课规则已保存',
      { type: 'success', confirmButtonText: '我知道了' },
    ).catch(() => undefined)
  } catch (error) { ElMessage.error(error instanceof Error ? error.message : '保存失败') }
  finally { saving.value = false }
}

onMounted(loadRules)
onBeforeRouteLeave(async () => {
  if (!dirty.value) return true
  try {
    await ElMessageBox.confirm('有尚未保存的排课规则，确认放弃修改并离开吗？', '未保存的修改', { type: 'warning' })
    return true
  } catch { return false }
})

function goBack() {
  const state = window.history.state as { back?: string | null } | null
  if (state?.back) {
    router.back()
    return
  }
  router.push('/')
}

const navItems: Array<{ key: SettingsSectionKey; label: string; icon: Component }> = [
  { key: 'rules', label: '排课规则', icon: SetUp },
  { key: 'semesters', label: '学期设置', icon: Calendar },
  { key: 'assistant', label: '排课助手设置', icon: ChatDotRound },
  { key: 'about', label: '关于', icon: InfoFilled },
]

const periodSlots = computed(() => {
  const slots: Array<{ key: PeriodKey; label: string }> = [
    { key: 'morning', label: '上午' },
    { key: 'afternoon', label: '下午' },
    { key: 'evening', label: '晚上' },
  ]

  let start = 1
  return slots.map((slot) => {
    const count = draft.periodCounts[slot.key]
    const range = `第 ${start}-${start + count - 1} 节`
    start += count
    return { ...slot, range }
  })
})

async function onToggleCourseOverlap(value: string | number | boolean) {
  if (value !== true) {
    draft.allowCourseOverlap = false
    return
  }

  try {
    await ElMessageBox.confirm(
      '开启后仍优先减少课程重合，其次避免时段内空一节或从第二节开课、教师同日不跨校区（无校区信息时跳过）。未绑定理论与实验/实践先争取同段连续、其次同天，再尽量理论在前。之后考虑教师偏好、课程偏好、课量均衡、避开周五下午和减少晚课。重合节次将标红。确认开启吗？',
      '允许课程重合',
      {
        type: 'warning',
        confirmButtonText: '确认开启',
        cancelButtonText: '取消',
      },
    )
    draft.allowCourseOverlap = true

  } catch {
    draft.allowCourseOverlap = false
  }
}
</script>

<template>
  <section class="page-section settings-page">
    <div class="settings-shell workspace-shell">
      <aside class="settings-nav">
        <button type="button" class="nav-back" @click="goBack">
          <el-icon><ArrowLeft /></el-icon>
          <span>返回</span>
        </button>
        <p class="nav-caption">系统设置</p>
        <button
          v-for="item in navItems"
          :key="item.key"
          type="button"
          class="nav-item"
          :class="{ 'is-active': activeSection === item.key }"
          @click="activeSection = item.key"
        >
          <el-icon><component :is="item.icon" /></el-icon>
          <span>{{ item.label }}</span>
        </button>
      </aside>

      <main class="settings-content">
        <template v-if="activeSection === 'rules'">
          <header class="section-header">
            <h2>排课规则</h2>
            <p>求解时间保存后供下次排课使用；时段节数、重合及跨段规则需清空已排课程后全量重排才生效。</p>
          </header>

          <el-alert v-if="settings.error" :title="settings.error" type="error" :closable="false" show-icon />
          <el-button v-if="settings.error" @click="loadRules">重新加载</el-button>
          <el-alert v-if="!isAdmin" title="当前账号可查看排课规则，修改需要管理员权限。" type="info" :closable="false" />
          <el-skeleton v-if="settings.loading" :rows="5" animated />
          <el-form v-if="settings.rules && !settings.loading" :disabled="!canEdit">
          <section class="setting-card">
            <div class="setting-card-head">
              <div>
                <h3>时间段节数设置</h3>
                <p>分别设置上午、下午、晚上三个时间段的节数。</p>
              </div>
              <el-tag type="info" effect="plain">共 {{ total }} 节</el-tag>
            </div>

            <div class="period-grid">
              <div v-for="slot in periodSlots" :key="slot.key" class="period-item">
                <span class="period-label">{{ slot.label }}</span>
                <el-input-number
                  v-model="draft.periodCounts[slot.key]"
                  :min="1"
                  :max="6"
                  controls-position="right"
                />
                <span class="period-range">{{ slot.range }}</span>
              </div>
            </div>
          </section>

          <section class="setting-card">
            <div class="switch-row">
              <div class="switch-info">
                <h3>排除留学生课程</h3>
                <p>导入任务表时整行跳过“教学班组成”含“留学生”的任务；导入公共课表时忽略留学生班级及其课程。修改后自动记忆，对当前所选学期下次导入生效。</p>
              </div>
              <el-switch v-model="excludeInternationalStudents" aria-label="排除留学生课程" class="setting-switch"
                :disabled="!isAdmin || !semesters.selectedCode" />
            </div>
            <div class="switch-row">
              <div class="switch-info">
                <h3>按年级自动填充校区</h3>
                <p>任务表无校区列时，教学班组成含<input
                  v-model="gradeInput"
                  class="grade-input"
                  type="text"
                  inputmode="numeric"
                  maxlength="2"
                  aria-label="校区填充年级"
                  :disabled="!isAdmin || !semesters.selectedCode"
                  @blur="restoreGradeInput"
                >级（如{{ campusGradeExample }}）的课程填“下沙”，其余填“仓前”；有校区列时以表内值为准。修改后自动记忆，对当前所选学期下次导入生效。</p>
              </div>
              <el-switch v-model="autoFillCampusByGrade" aria-label="按年级自动填充校区" class="setting-switch"
                :disabled="!isAdmin || !semesters.selectedCode" />
            </div>
            <el-alert v-if="storageError" :title="storageError" type="warning" :closable="false" />
          </section>

          <section class="setting-card">
            <div class="switch-row">
              <div class="switch-info">
                <h3>允许课程重合</h3>
                <p>优先排白天，排不下再用晚上；开启后，全天仍排不下时才尽量少量重合，重合节次标红。</p>
              </div>
              <el-switch
                class="setting-switch"
                :model-value="draft.allowCourseOverlap"
                @change="onToggleCourseOverlap"
              />
            </div>

            <div class="switch-row">
              <div class="switch-info">
                <h3>允许跨时间段排课</h3>
                <p>
                  关闭时，同一门课需完整安排在上午、下午或晚上其中一段内；开启后允许课程跨越时间段连续排课。
                </p>
              </div>
              <el-switch v-model="draft.allowCrossPeriod" class="setting-switch" />
            </div>
            <div class="switch-row solve-time-row">
              <div class="switch-info">
                <h3 id="solve-time-label">最长求解时间</h3>
                <p>默认 2 分钟。保存规则后，下次全量排课或补排生效；长时间无改进时可能提前结束。</p>
                <p v-if="!supportsSolveTime">当前后端暂不支持配置求解时间。</p>
              </div>
              <div class="solve-time-controls">
                <el-select v-model="solveTimePreset" aria-label="最长求解时间" :disabled="!supportsSolveTime">
                  <el-option label="2 分钟（默认）" value="2" />
                  <el-option label="5 分钟" value="5" />
                  <el-option label="10 分钟" value="10" />
                  <el-option label="自定义" value="custom" />
                </el-select>
                <template v-if="solveTimePreset === 'custom'">
                  <el-input-number v-model="draft.solveTimeLimitMinutes" aria-label="自定义求解分钟数"
                    :min="1" :max="10" :step="1" :precision="0" :disabled="!supportsSolveTime" controls-position="right" />
                  <span>分钟</span>
                </template>
              </div>
            </div>
          </section>
          <div class="rules-actions">
            <el-button @click="restoreDefaults">恢复默认</el-button>
            <el-button :disabled="!dirty" @click="cancelChanges">取消修改</el-button>
            <el-button type="primary" :disabled="!dirty || !validSolveTime" :loading="saving" @click="saveRules">保存规则</el-button>
          </div>
          </el-form>

        </template>

        <SemesterSettings v-else-if="activeSection === 'semesters'" />
        <template v-else-if="activeSection === 'assistant'">
          <header class="section-header">
            <h2>排课助手设置</h2>
          </header>

          <section class="setting-card">
            <div class="switch-row">
              <div class="switch-info">
                <h3>开启 Tab 键快捷键</h3>
                <p>开启后，在非输入状态下按 <kbd>Tab</kbd> 键可快速展开或收起排课助手侧边栏。</p>
              </div>
              <el-switch v-model="settings.enableTabShortcut" class="setting-switch" />
            </div>
          </section>
        </template>

        <template v-else>
          <header class="section-header">
            <h2>关于</h2>
          </header>

          <section class="about-hero">
            <div class="brand-mark">
              <el-icon><Calendar /></el-icon>
            </div>
            <div class="brand-info">
              <h3>{{ SYSTEM_NAME }}</h3>
              <p>面向高校教务的智能排课与课表管理平台</p>
            </div>
            <el-tag class="version-tag" type="primary" effect="plain">v{{ SYSTEM_VERSION }}</el-tag>
          </section>

          <section class="setting-card">
            <h3 id="changelog-title" class="card-title">版本更新日志</h3>
            <div class="changelog-scroll" role="region" aria-labelledby="changelog-title" tabindex="0">
              <ul class="changelog-list">
                <li v-for="item in versionHistory" :key="item.version">
                  <div class="version-line">
                    <span class="version-number">v{{ item.version }}</span>
                    <el-tag v-if="item.current" type="success" size="small" effect="plain">
                      当前版本
                    </el-tag>
                    <span class="version-date">{{ item.date }}</span>
                  </div>
                  <p class="version-desc">{{ item.description }}</p>
                </li>
              </ul>
            </div>
          </section>
        </template>
      </main>
    </div>
  </section>
</template>

<style scoped>
.rules-actions { display: flex; justify-content: flex-end; gap: 8px; margin-top: 20px; }
.solve-time-controls { display: flex; align-items: center; gap: 10px; flex-shrink: 0; }
.solve-time-controls .el-select { width: 170px; }
.solve-time-controls .el-input-number { width: 120px; }
.settings-page {
  min-height: calc(100vh - 178px);
}

.settings-shell {
  display: grid;
  grid-template-columns: 232px minmax(0, 1fr);
  min-height: calc(100vh - 178px);
  overflow: hidden;
}

/* ================= 左侧设置项 ================= */
.settings-nav {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 20px 14px;
  border-right: 1px solid var(--app-border, #dbe2ec);
  background: linear-gradient(180deg, #f8fafc 0%, #ffffff 100%);
}

.nav-back {
  display: inline-flex;
  align-items: center;
  align-self: flex-start;
  gap: 6px;
  margin: 0 6px 14px;
  padding: 6px 10px;
  border: 1px solid transparent;
  border-radius: 8px;
  background: transparent;
  color: var(--app-text-secondary, #6a7b92);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  transition:
    background 0.2s,
    border-color 0.2s,
    color 0.2s;
}

.nav-back:hover {
  border-color: #e2e8f0;
  background: #f1f5f9;
  color: var(--app-text-main, #1e2a3b);
}

.nav-caption {
  margin: 0 10px 10px;
  color: #94a3b8;
  font-size: 12px;
  font-weight: 700;
  letter-spacing: 1px;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  width: 100%;
  min-height: 42px;
  padding: 0 12px;
  border: 1px solid transparent;
  border-radius: 10px;
  background: transparent;
  color: var(--app-text-regular, #44546a);
  font-family: inherit;
  font-size: 14px;
  font-weight: 600;
  text-align: left;
  cursor: pointer;
  transition:
    background 0.2s,
    color 0.2s,
    border-color 0.2s;
}

.nav-item:hover {
  background: #f1f5f9;
  color: var(--app-text-main, #1e2a3b);
}

.nav-item.is-active {
  border-color: rgba(31, 95, 191, 0.16);
  background: var(--app-primary-soft, #eaf1fb);
  color: var(--app-primary, #1f5fbf);
}

.nav-item .el-icon {
  font-size: 16px;
}

/* ================= 右侧设置内容 ================= */
.settings-content {
  min-width: 0;
  padding: 24px 28px 32px;
  overflow-y: auto;
}

.section-header h2 {
  margin: 0;
  color: var(--app-text-main, #1e2a3b);
  font-size: 20px;
  font-weight: 700;
}

.section-header p {
  margin: 6px 0 0;
  color: var(--app-text-secondary, #6a7b92);
  font-size: 13px;
}

.setting-card {
  margin-top: 18px;
  padding: 20px;
  border: 1px solid var(--app-border, #dbe2ec);
  border-radius: var(--app-card-radius, 10px);
  background: #ffffff;
}

.setting-card + .setting-card {
  margin-top: 12px;
}

.setting-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.setting-card-head h3,
.switch-info h3,
.card-title {
  margin: 0;
  color: var(--app-text-main, #1e2a3b);
  font-size: 15px;
  font-weight: 700;
}

.setting-card-head p,
.switch-info p {
  margin: 6px 0 0;
  color: var(--app-text-secondary, #6a7b92);
  font-size: 13px;
  line-height: 1.6;
}

.period-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-top: 18px;
}

.period-item {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px 16px;
  border: 1px solid #e2e8f0;
  border-radius: 10px;
  background: #f8fafc;
}

.period-label {
  color: #334155;
  font-size: 13px;
  font-weight: 700;
}

.period-range {
  color: #64748b;
  font-size: 12px;
}

.switch-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 24px;
  padding: 18px 0;
  border-bottom: 1px solid #f1f5f9;
}

.switch-row:first-child {
  padding-top: 0;
}

.switch-row:last-child {
  padding-bottom: 0;
  border-bottom: none;
}

.switch-info h3 {
  display: flex;
  align-items: center;
  gap: 8px;
}

.setting-switch {
  flex-shrink: 0;
}

.grade-input {
  width: 40px;
  margin: 0 2px;
  padding: 1px 4px;
  border: 1px solid #cbd5e1;
  border-radius: 4px;
  background: #ffffff;
  color: var(--app-text-main, #1e2a3b);
  font-family: inherit;
  font-size: 13px;
  font-weight: 600;
  line-height: 1.4;
  text-align: center;
  vertical-align: baseline;
}

.grade-input:focus {
  border-color: var(--app-primary, #1f5fbf);
  outline: none;
  box-shadow: 0 0 0 3px rgba(31, 95, 191, 0.12);
}

.grade-input:disabled {
  background: #f1f5f9;
  color: #94a3b8;
  cursor: not-allowed;
}

kbd {
  padding: 1px 6px;
  border: 1px solid #cbd5e1;
  border-bottom-width: 2px;
  border-radius: 4px;
  background: #f8fafc;
  color: #334155;
  font-family: 'Consolas', 'Courier New', monospace;
  font-size: 12px;
}

/* ================= 关于 ================= */
.about-hero {
  display: flex;
  align-items: center;
  gap: 16px;
  margin-top: 18px;
  padding: 22px 24px;
  border: 1px solid var(--app-card-border-strong, #cfd9e7);
  border-radius: var(--app-card-radius, 10px);
  background: linear-gradient(135deg, #f8fafc 0%, #eef4ff 100%);
}

.brand-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 52px;
  height: 52px;
  border-radius: 14px;
  background: var(--app-primary-soft, #eaf1fb);
  color: var(--app-primary, #1f5fbf);
  font-size: 24px;
}

.brand-info h3 {
  margin: 0;
  color: var(--app-text-main, #1e2a3b);
  font-size: 18px;
  font-weight: 700;
}

.brand-info p {
  margin: 6px 0 0;
  color: var(--app-text-secondary, #6a7b92);
  font-size: 13px;
}

.version-tag {
  margin-left: auto;
  font-weight: 700;
}

.card-title {
  margin-bottom: 12px;
}

.changelog-scroll {
  max-height: min(420px, 55vh);
  overflow-y: auto;
  padding: 4px 8px 4px 4px;
  scrollbar-gutter: stable;
  scrollbar-width: thin;
  scrollbar-color: var(--app-text-secondary, #6a7b92) transparent;
}

.changelog-scroll:focus-visible {
  outline: 2px solid var(--app-primary, #1f5fbf);
  outline-offset: 2px;
}

.changelog-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.changelog-list li {
  position: relative;
  padding: 16px 0 16px 20px;
  border-bottom: 1px solid #f1f5f9;
}

.changelog-list li:first-child {
  padding-top: 4px;
}

.changelog-list li:last-child {
  padding-bottom: 0;
  border-bottom: none;
}

.changelog-list li::before {
  content: '';
  position: absolute;
  top: 24px;
  left: 0;
  width: 8px;
  height: 8px;
  border-radius: 50%;
  background: #cbd5e1;
}

.changelog-list li:first-child::before {
  top: 12px;
  background: var(--app-primary, #1f5fbf);
  box-shadow: 0 0 0 4px rgba(31, 95, 191, 0.12);
}

.version-line {
  display: flex;
  align-items: center;
  gap: 10px;
}

.version-number {
  color: var(--app-text-main, #1e2a3b);
  font-size: 15px;
  font-weight: 700;
}

.version-date {
  margin-left: auto;
  color: #94a3b8;
  font-size: 12px;
}

.version-desc {
  margin: 8px 0 0;
  color: var(--app-text-regular, #44546a);
  font-size: 13px;
  line-height: 1.7;
}

@media (max-width: 900px) {
  .settings-shell {
    grid-template-columns: 1fr;
  }

  .settings-nav {
    flex-direction: row;
    flex-wrap: wrap;
    border-right: none;
    border-bottom: 1px solid var(--app-border, #dbe2ec);
  }

  .nav-caption {
    display: none;
  }

  .nav-back {
    margin: 0 6px 0 0;
  }

  .nav-item {
    width: auto;
  }

  .period-grid {
    grid-template-columns: 1fr;
  }
}
</style>
