import { computed, ref, toValue, watch, type MaybeRefOrGetter } from 'vue'
import { useAuthStore } from '@/stores/auth'

export const DEFAULT_CAMPUS_GRADE = '26'
const CAMPUS_GRADE = /^\d{2}$/

export function readImportSettings(value: string) {
  let error = ''
  let enabled = true
  let fillCampus = true
  let grade = DEFAULT_CAMPUS_GRADE
  try {
    const stored: unknown = value ? JSON.parse(localStorage.getItem(value) ?? 'null') : null
    if (stored && typeof stored === 'object' && 'excludeInternationalStudents' in stored) {
      enabled = stored.excludeInternationalStudents !== false
    }
    if (stored && typeof stored === 'object' && 'autoFillCampusByGrade' in stored) {
      fillCampus = stored.autoFillCampusByGrade !== false
    }
    if (stored && typeof stored === 'object' && 'campusGrade' in stored
        && typeof stored.campusGrade === 'string' && CAMPUS_GRADE.test(stored.campusGrade)) {
      grade = stored.campusGrade
    }
  } catch { error = '无法读取导入设置，本次默认排除留学生课程并按年级填充校区' }
  return { excludeInternationalStudents: enabled, autoFillCampusByGrade: fillCampus, campusGrade: grade, error }
}

export function useCourseImportSettings(semester: MaybeRefOrGetter<string>) {
  const auth = useAuthStore()
  const key = computed(() => auth.username && toValue(semester)
    ? `course-import-settings:${auth.username}:${toValue(semester)}` : '')
  const excludeInternationalStudents = ref(true)
  const autoFillCampusByGrade = ref(true)
  const campusGrade = ref(DEFAULT_CAMPUS_GRADE)
  const storageError = ref('')
  let restoring = false

  watch(key, value => {
    restoring = true
    storageError.value = ''
    const settings = readImportSettings(value)
    storageError.value = settings.error
    const { excludeInternationalStudents: enabled, autoFillCampusByGrade: fillCampus, campusGrade: grade } = settings
    excludeInternationalStudents.value = enabled
    autoFillCampusByGrade.value = fillCampus
    campusGrade.value = grade
    restoring = false
  }, { immediate: true, flush: 'sync' })

  watch([excludeInternationalStudents, autoFillCampusByGrade, campusGrade], ([enabled, fillCampus, grade]) => {
    if (restoring || !key.value) return
    try {
      localStorage.setItem(key.value, JSON.stringify({
        excludeInternationalStudents: enabled,
        autoFillCampusByGrade: fillCampus,
        campusGrade: grade,
      }))
      storageError.value = ''
    } catch { storageError.value = '导入设置无法记忆，当前选择仅对本页有效' }
  }, { flush: 'sync' })

  return { excludeInternationalStudents, autoFillCampusByGrade, campusGrade, storageError }
}
