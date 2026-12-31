import { readImportSettings } from '@/composables/useCourseImportSettings'
import { useAuthStore } from '@/stores/auth'
import { http } from '../http'
import type { ApiResponse } from '../types'

export interface OperationTool {
  action: string
  label: string
  fields: string[]
  scope: string
}
export interface Target {
  id: number
  name: string
}
export interface Proposal {
  action: string
  fields: Record<string, string>
}
export interface Historical {
  course: string
  teacher: string
  groupName: string
  day: string
  period: number
  span: number
}
export interface Comparison {
  semester: string
  changed: number
  same: number
  unmatched: number
  positions: { position: Historical; previous: Historical[]; result: string }[]
  unmappedHistory: Historical[]
}
export interface Inspection {
  before?: unknown
  after?: unknown
  accepted?: number
  trialCount?: number
  outsideTrial?: Record<string, string>
  repeatedCourses?: Record<string, number[]>
  rejected?: Record<string, string>
  rows?: {
    sourceRow: number
    courseName: string
    teacherName: string
    classGroups: string[]
    weeksText: string
    lessonCount: number
    campus: string
    taskTimeText: string
  }[]
  comparison?: Comparison
  replaceCourses?: number
  preservePublic?: number
  savedPositions?: number
  lessons?: number
  plans?: number
  drafts?: number
  exports?: number
}
export interface ImportDrift {
  stale: boolean
  changes: string[]
  counts: { key: string; before: number; current: number }[]
}
export interface Recent {
  id: string
  action: string
  status: string
  createdAt: string
}
export interface OperationView extends Omit<Recent, 'createdAt'> {
  semesterCode: string
  digest: string
  expiresAt: string
  preview: Inspection
  receipt: unknown
}
const root = '/agent/operations'
async function checked<T>(request: Promise<ApiResponse<T>>) {
  const result = await request
  if (result.code !== 0) throw new Error(result.message || '操作未完成')
  return result.data
}
function query<T>(suffix: string, params: Record<string, string> = {}) {
  return checked(http.get<ApiResponse<T>>(root + suffix, { query: params, cache: 'no-store' }))
}
function send<T>(suffix: string, body: unknown) {
  return checked(http.post<ApiResponse<T>>(root + suffix, body))
}
export const operationApi = {
  byRequest: (id: string) => query<OperationView | null>('/requests/' + id),
  tools: () => query<OperationTool[]>('/tools'),
  targets: (action: string, semesterCode: string) =>
    query<Target[]>('/targets', { action, semesterCode }),
  recent: (semesterCode: string) => query<Recent[]>('', { semesterCode }),
  get: (id: string) => query<OperationView>('/' + id),
  plan: (goal: string) => send<Proposal>('/plan', { goal }),
  preview: (
    semesterCode: string,
    requestId: string,
    action: string,
    fields: Record<string, string>,
    file?: File,
  ) => {
    if (!file) return send<OperationView>('/preview', { semesterCode, requestId, action, fields })
    const body = new FormData()
    body.set('semesterCode', semesterCode)
    body.set('requestId', requestId)
    body.set('action', action)
    if (action === 'IMPORT' || action === 'PUBLIC_IMPORT') {
      const settings = readImportSettings(`course-import-settings:${useAuthStore().username}:${semesterCode}`)
      if (settings.error) throw new Error('无法读取当前学期导入设置，请检查后重试')
      body.set('excludeInternationalStudents', String(settings.excludeInternationalStudents))
      if (action === 'IMPORT') {
        body.set('autoFillCampusByGrade', String(settings.autoFillCampusByGrade))
        body.set('campusGrade', settings.campusGrade)
      }
    }
    body.set('file', file)
    return send<OperationView>('/import', body)
  },
  verify: (view: OperationView) =>
    send<ImportDrift>('/' + view.id + '/verify', { digest: view.digest }),
  control: (view: OperationView, action: 'pause' | 'resume') =>
    send<OperationView>('/' + view.id + '/' + action, { digest: view.digest }),
  decide: (view: OperationView, confirm: boolean, password: string, file?: File, answer?: string) => {
    if (confirm && file) {
      const body = new FormData()
      body.set('digest', view.digest)
      body.set('file', file)
      if(answer!==undefined)body.set('answer',answer)
      return send<OperationView>('/' + view.id + (answer!==undefined?'/dialog-confirm-file':'/confirm-file'), body)
    }
    if(confirm&&answer!==undefined)return send<OperationView>('/'+view.id+'/dialog-confirm',{answer,decision:{digest:view.digest,...(password?{password}:{})}})
    return send<OperationView>('/' + view.id + (confirm ? '/confirm' : '/cancel'), {
      digest: view.digest,
      ...(password && confirm ? { password } : {}),
    })
  },
}
