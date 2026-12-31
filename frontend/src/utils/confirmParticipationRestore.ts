import { h } from 'vue'
import { ElMessageBox } from 'element-plus'
import { scheduleApi } from '@/api'
import type { SaveSchedulePayload } from '@/api/services/schedule.service'
import ParticipationRestoreList from '@/components/ParticipationRestoreList.vue'

export async function confirmParticipationRestore(payload: SaveSchedulePayload): Promise<SaveSchedulePayload> {
  const response = await scheduleApi.previewScheduleParticipation(payload)
  if (response.code !== 0 || !response.data?.version || !Array.isArray(response.data.courses)) {
    throw new Error(response.message || '受影响课程加载失败，请重试')
  }
  const { version, courses } = response.data
  if (courses.length) {
    await ElMessageBox.confirm(h(ParticipationRestoreList, { courses }), '恢复课程参与排课', {
      type: 'warning', confirmButtonText: '移出名单并保存', cancelButtonText: '取消',
      closeOnClickModal: false, customStyle: { width: '720px', maxWidth: 'calc(100vw - 48px)' },
    })
  }
  return { ...payload, exclusionsVersion: version, confirmedParticipationCourseIds: courses.map(course => course.courseId) }
}
