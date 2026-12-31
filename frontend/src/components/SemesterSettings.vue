<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import { useSemesterStore } from '@/stores/semesters'
import type { Semester } from '@/types/semesters'

const semesters = useSemesterStore()
const dialogVisible = ref(false)
const listViewport = ref<HTMLElement | null>(null)
const tableMaxHeight = ref(480)
function updateTableHeight() {
  if (listViewport.value) tableMaxHeight.value = Math.max(160, Math.min(480, window.innerHeight - listViewport.value.getBoundingClientRect().top - 40))
}
watch(() => [semesters.loaded, semesters.error, semesters.currentCode], () => { void nextTick(updateTableHeight) }, { immediate: true, flush: 'post' })
onMounted(() => window.addEventListener('resize', updateTableHeight))
onBeforeUnmount(() => window.removeEventListener('resize', updateTableHeight))
const initialYear = new Date().getFullYear()
const draft = reactive({ startYear: initialYear, endYear: initialYear + 1, term: 1 })
const current = computed(() => semesters.records.find(s => s.code === semesters.currentCode))
function beforeClose(done: () => void) { if (!semesters.saving) done() }
watch(() => draft.startYear, (year, previousYear) => {
  if (draft.endYear === previousYear + 1 || draft.endYear <= year) draft.endYear = year + 1
})
async function reload() { try { await semesters.load() } catch { /* visible retry */ } }
onMounted(reload)
async function create() {
  if (!Number.isInteger(draft.startYear) || !Number.isInteger(draft.endYear) || draft.endYear <= draft.startYear) {
    ElMessage.warning('结束学年必须大于起始学年'); return
  }
  try { await semesters.create({ ...draft }); dialogVisible.value = false; ElMessage.success('学期已新增') }
  catch (e) { ElMessage.error(e instanceof Error ? e.message : '新增失败') }
}
async function changeCurrent(item: Semester) {
  try {
    await ElMessageBox.confirm(`将“${item.name}”设为当前待排学期？原待排学期将转为历史学期，已保存课表和方案将保留。`, '设置当前待排学期', { type: 'warning', confirmButtonText: '确认设置', cancelButtonText: '取消' })
    await semesters.setCurrent(item.id); ElMessage.success('当前待排学期已更新')
  } catch (e) { if (e instanceof Error) ElMessage.error(e.message) }
}
async function visibility(item: Semester) {
  const hidden = !item.hidden
  try { await semesters.setVisibility(item.id, hidden); ElMessage.success(hidden ? '已从首页隐藏' : '已在首页显示') }
  catch (e) { ElMessage.error(e instanceof Error ? e.message : '设置失败') }
}
async function remove(item: Semester) {
  try {
    await ElMessageBox.confirm(`删除“${item.name}”后，将无法查看或使用该学期，已有数据保留。确认删除吗？`, '删除历史学期', { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' })
    await semesters.remove(item.id); ElMessage.success('历史学期已删除')
  } catch (e) { if (e instanceof Error) ElMessage.error(e.message) }
}
</script>

<template>
  <div class="semester-settings">
    <header class="section-header"><h2>学期设置</h2></header>
    <el-alert v-if="semesters.error" :title="semesters.error" type="error" :closable="false" show-icon />
    <el-button v-if="semesters.error" @click="reload">重新加载</el-button>
    <el-skeleton v-if="!semesters.loaded && semesters.loading" :rows="5" animated />
    <template v-if="semesters.loaded">
      <section class="current-semester"><div><span class="current-label">当前待排学期</span><h3>{{ current?.name || '暂未设置' }}</h3><p>各学期的课程、课表及方案独立保存。</p></div><el-tag v-if="!current" type="warning" effect="plain">待设置</el-tag></section>
      <section class="semester-list">
        <div class="list-head"><h3>学期管理</h3><div><el-button :disabled="semesters.saving" @click="reload">刷新</el-button><el-button type="primary" :icon="Plus" :disabled="semesters.saving" @click="dialogVisible = true">新增学期</el-button></div></div>
        <div ref="listViewport" class="semester-table">
        <el-table :data="semesters.records" :max-height="tableMaxHeight" scrollbar-always-on v-loading="semesters.saving" empty-text="暂无学期，请新增学期">
          <el-table-column prop="name" label="学期" min-width="220" />
          <el-table-column label="状态" width="130"><template #default="{ row }"><el-tag :type="row.needsSchedule ? 'warning' : 'info'" effect="plain">{{ row.needsSchedule ? '当前待排' : row.hidden ? '已隐藏' : '历史学期' }}</el-tag></template></el-table-column>
          <el-table-column label="操作" min-width="250"><template #default="{ row }">
            <el-button link type="primary" :disabled="row.needsSchedule || row.hidden || semesters.saving" @click="changeCurrent(row)">设为当前</el-button>
            <el-button link :disabled="row.needsSchedule || semesters.saving" @click="visibility(row)">{{ row.hidden ? '显示' : '隐藏' }}</el-button>
            <el-button link type="danger" :disabled="row.needsSchedule || semesters.saving" @click="remove(row)">删除</el-button>
          </template></el-table-column>
        </el-table>
        </div>
      </section>
    </template>
    <el-dialog v-model="dialogVisible" title="新增学期" width="480px" :close-on-click-modal="false" :close-on-press-escape="!semesters.saving" :show-close="!semesters.saving" :before-close="beforeClose">
      <el-form label-position="top" :disabled="semesters.saving" @submit.prevent="create">
        <el-form-item label="学年"><div class="year-field">
          <el-input-number v-model="draft.startYear" aria-label="起始学年" :min="2000" :max="2098" controls-position="right" />
          <span>—</span>
          <el-input-number v-model="draft.endYear" aria-label="结束学年" :min="draft.startYear + 1" :max="2099" controls-position="right" />
          <span class="year-unit">学年</span>
        </div></el-form-item>
        <el-form-item label="学期"><el-select v-model="draft.term"><el-option :value="1" label="第一学期" /><el-option :value="2" label="第二学期" /></el-select></el-form-item>
      </el-form>
      <template #footer><el-button :disabled="semesters.saving" @click="dialogVisible = false">取消</el-button><el-button type="primary" :loading="semesters.saving" @click="create">新增</el-button></template>
    </el-dialog>
  </div>
</template>

<style scoped>
.section-header h2 { margin: 0; font-size: 20px; color: var(--app-text-main); }
.current-semester p { margin: 6px 0 0; color: var(--app-text-secondary); font-size: 13px; }
.current-semester { display: flex; justify-content: space-between; align-items: center; margin-top: 18px; padding: 20px; border: 1px solid var(--app-border); border-radius: var(--app-card-radius, 10px); background: #fff; }
.current-label { font-size: 13px; color: var(--app-text-secondary); }
.current-semester h3 { margin: 8px 0; font-size: 18px; color: var(--app-text-main); }
.semester-list { margin-top: 24px; }
.list-head { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; }
.list-head h3 { margin: 0; font-size: 15px; }
.year-field { display: flex; gap: 12px; align-items: center; }
.year-field .el-input-number { width: 160px; }
.year-unit { white-space: nowrap; color: var(--app-text-secondary); }
</style>
