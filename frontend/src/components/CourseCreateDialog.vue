<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import type { FormInstance, FormRules } from 'element-plus'
import { courseApi } from '@/api'
import { useAuthStore } from '@/stores/auth'
import type { Course } from '@/types/domain'
import type { ScheduleRules } from '@/types/systemSettings'
import { totalPeriods } from '@/utils/scheduleRules'

const props = defineProps<{
  modelValue: boolean
  semester: string
  classGroups: string[]
  selectedClass: string
  rules: ScheduleRules | null
}>()
const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  created: [course: Course]
}>()
const auth = useAuthStore()
const formRef = ref<FormInstance>()
const saving = ref(false)
const errorMessage = ref('')
const requestId = ref('')
let disposed = false
onBeforeUnmount(() => { disposed = true })
const form = ref({ name: '', courseCode: '', teacher: '', classes: [] as string[], duration: 32, weeks: '1-16', lessonCount: 2 })
const maxSpan = computed(() => !props.rules ? 1 : props.rules.allowCrossPeriod
  ? totalPeriods(props.rules) : Math.max(...Object.values(props.rules.periodCounts)))
const validation: FormRules = {
  name: [{ required: true, whitespace: true, message: '请输入课程名称', trigger: 'blur' }],
  classes: [{ required: true, validator: (_rule, value: string[], callback) => {
    if (!value.length) callback(new Error('请选择或输入班级'))
    else if (value.some(name => !name.trim() || name.trim().length > 100 || /[;；,，、\s]/u.test(name.trim()))
      || value.join(';').length > 255) callback(new Error('每个班级名称不超过100字且不含分隔符，合计不超过255字'))
    else callback()
  }, trigger: 'change' }],
  duration: [{ required: true, type: 'integer', min: 1, max: 100000, message: '请输入1–100000的整数', trigger: 'change' }],
  lessonCount: [{ validator: (_rule, value: number, callback) => {
    callback(Number.isInteger(value) && value >= 1 && value <= maxSpan.value ? undefined : new Error(`连续节数须为1–${maxSpan.value}的整数`))
  }, trigger: 'change' }],
}

watch(() => props.modelValue, visible => {
  if (!visible) return
  form.value = { name: '', courseCode: '', teacher: '', classes: props.selectedClass ? [props.selectedClass] : [],
    duration: 32, weeks: '1-16', lessonCount: Math.min(2, maxSpan.value) }
  requestId.value = crypto.randomUUID()
  errorMessage.value = ''
  formRef.value?.clearValidate()
})

function close() {
  if (!saving.value) emit('update:modelValue', false)
}

async function submit() {
  if (saving.value || !auth.roles.includes('ADMIN') || !props.rules) return
  saving.value = true
  errorMessage.value = ''
  try {
    if (!await formRef.value?.validate().catch(() => false)) return
    const res = await courseApi.createCourse({
      name: form.value.name.trim(), courseCode: form.value.courseCode.trim(), semesterCode: props.semester,
      teacher: form.value.teacher.trim(), classGroup: [...new Set(form.value.classes.map(name => name.trim()))].join(';'),
      duration: form.value.duration, weeks: form.value.weeks.trim(), lessonCount: form.value.lessonCount,
      requestId: requestId.value,
    })
    if (disposed) return
    if (res.code !== 0 || !res.data?.id) throw new Error(res.message || '新增课程失败，请重试')
    emit('created', res.data)
    emit('update:modelValue', false)
    ElMessage.success(res.data.weeklyScheduled === false ? '课程已新增，按现有规则不参与每周排课' : '课程已新增到待排池')
  } catch (error) {
    errorMessage.value = error instanceof Error ? error.message : '新增课程失败，请重试'
  } finally { saving.value = false }
}
</script>

<template>
  <el-dialog :model-value="modelValue" title="新增课程" width="560px" append-to-body align-center :close-on-click-modal="false"
    :close-on-press-escape="!saving" :show-close="!saving" :before-close="close" @update:model-value="close">
    <p class="course-create-hint">新增后可拖入课表；已有确定时间的课程，请先手动安排并保存，再自动补排其他课程。</p>
    <el-alert v-if="errorMessage" :title="errorMessage" type="error" :closable="false" show-icon role="alert" />
    <el-form ref="formRef" :model="form" :rules="validation" label-width="100px" :disabled="saving" @submit.prevent="submit">
      <el-form-item label="当前学期"><span>{{ semester }}</span></el-form-item>
      <el-form-item label="课程名称" prop="name"><el-input v-model="form.name" aria-label="课程名称" maxlength="200" placeholder="请输入课程名称" /></el-form-item>
      <el-form-item label="课程代码"><el-input v-model="form.courseCode" aria-label="课程代码" maxlength="100" placeholder="选填" /></el-form-item>
      <el-form-item label="适用班级" prop="classes">
        <el-select v-model="form.classes" aria-label="适用班级" multiple filterable allow-create default-first-option style="width: 100%" placeholder="选择班级，也可输入后按回车新增">
          <el-option v-for="name in classGroups" :key="name" :label="name" :value="name" />
        </el-select>
      </el-form-item>
      <el-form-item label="任课教师"><el-input v-model="form.teacher" aria-label="任课教师" maxlength="100" placeholder="选填，未知时仅占用班级时间" /></el-form-item>
      <el-form-item label="总学时" prop="duration"><el-input-number v-model="form.duration" aria-label="总学时" :min="1" :max="100000" :precision="0" /></el-form-item>
      <el-form-item label="上课周次"><el-input v-model="form.weeks" aria-label="上课周次" maxlength="100" placeholder="例如：1-16" /><span class="course-create-hint">按现有每周课表排课，周次作为课程信息保留。</span></el-form-item>
      <el-form-item label="连续节数" prop="lessonCount"><el-input-number v-model="form.lessonCount" aria-label="连续节数" :min="1" :max="maxSpan" :precision="0" /><span class="course-create-hint">每张卡对应一次连续上课。</span></el-form-item>
    </el-form>
    <template #footer>
      <el-button :disabled="saving" @click="close">取消</el-button>
      <el-button type="primary" :loading="saving" :disabled="!rules || !auth.roles.includes('ADMIN')" @click="submit">新增课程</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.course-create-hint { color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.6; margin: 0 0 16px; }
.el-form { margin-top: 16px; }
.el-form-item .course-create-hint { display: block; width: 100%; margin: 4px 0 0; }
</style>
