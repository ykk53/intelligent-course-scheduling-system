import { http } from '../http'
import type { ApiResponse } from '../types'
import type { Route } from '@/utils/dialogIntent'

export interface DialogDraft {
  goal: string
  route: Route
  plan?: string
  session?: string
  messageId?: string
  interrupted?: boolean
  fileName?: string
  subject?: string
  taskId?: string
  opId?: string
  action?: string
  fields?: Record<string, string>
  requestId?: string
  detail?: string
  term?: string
}
export interface Inbox {
  semester: string
  version: number
  items: DialogDraft[]
}
export interface Decision {
  route: Route | 'answer' | 'clarify' | 'fallback'
  goal: string
  reply: string
  source: 'native' | 'model' | 'guard' | 'preference'
}
async function read<T>(promise: Promise<ApiResponse<T>>) {
  const response = await promise
  if (response.code !== 0) throw new Error(response.message || '无法同步对话')
  return response.data
}
export const dialogApi = {
  load: (semester: string) =>
    read(
      http.get<ApiResponse<Inbox>>('/agent/dialog/inbox', {
        query: { semester },
        cache: 'no-store',
      }),
    ),
  save: (inbox: Inbox) => read(http.put<ApiResponse<Inbox>>('/agent/dialog/inbox', inbox)),
  plan: (semester: string, text: string, signal: AbortSignal, pending = '', missing = '') =>
    read(
      http.post<ApiResponse<Decision>>(
        '/agent/dialog/plan',
        { semester, text, pending, missing },
        { signal, timeoutMs: 28000 },
      ),
    ),
}
