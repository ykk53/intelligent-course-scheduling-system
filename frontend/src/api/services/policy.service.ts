import { http } from '../http'
import type { ApiResponse } from '../types'
export interface Article {
  documentId: string
  revision: number
  title: string
  source: string
  body: string
  retired: boolean
}
export interface Edit extends Article {
  requestId: string
  semesterCode: string
}
export interface Ticket {
  previewId: string
  previous?: Article
  proposed: Article
}
const base = '/agent/policies'
async function checked<T>(response: Promise<ApiResponse<T>>) {
  const result = await response
  if (result.code !== 0) throw new Error(result.message || '制度库请求未完成')
  return result.data
}
export const policyApi = {
  search: (semesterCode: string, keyword: string, offset: number) =>
    checked(
      http.get<ApiResponse<Article[]>>(base, {
        query: { semesterCode, keyword, offset },
        cache: 'no-store',
      }),
    ),
  history: (semesterCode: string, id: string) =>
    checked(
      http.get<ApiResponse<Article[]>>(base + '/' + id + '/history', {
        query: { semesterCode },
        cache: 'no-store',
      }),
    ),
  preview: (edit: Edit) => checked(http.post<ApiResponse<Ticket>>(base + '/preview', edit)),
  confirm: (id: string, edit: Edit) =>
    checked(http.post<ApiResponse<Article>>(base + '/' + id + '/confirm', edit)),
}
