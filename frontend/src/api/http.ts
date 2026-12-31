import { clearTokens, getAccessToken } from './token'

export type HttpMethod = 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE'

export interface RequestOptions {
  method?: HttpMethod
  query?: Record<string, string | number | boolean | null | undefined>
  body?: unknown
  headers?: Record<string, string>
  signal?: AbortSignal
  cache?: RequestCache
  timeoutMs?: number
  onEventId?: (id: number) => void
}

export class HttpError extends Error {
  status: number
  data: unknown

  constructor(message: string, status: number, data: unknown) {
    super(message)
    this.name = 'HttpError'
    this.status = status
    this.data = data
  }
}

const DEFAULT_TIMEOUT = Number(import.meta.env.VITE_API_TIMEOUT || 60000)
const API_BASE_URL = String(import.meta.env.VITE_API_BASE_URL || '/api')

function buildQueryString(query?: RequestOptions['query']) {
  if (!query) return ''
  const params = new URLSearchParams()

  Object.entries(query).forEach(([key, value]) => {
    if (value === null || value === undefined) return
    params.append(key, String(value))
  })

  const text = params.toString()
  return text ? `?${text}` : ''
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const controller = new AbortController()
  const timeout = setTimeout(() => controller.abort(), options.timeoutMs ?? DEFAULT_TIMEOUT)
  const forwardAbort = () => controller.abort()
  if (options.signal?.aborted) controller.abort()
  else options.signal?.addEventListener('abort', forwardAbort, { once: true })
  const token = getAccessToken()

  const method = options.method || 'GET'
  const isFormData = typeof FormData !== 'undefined' && options.body instanceof FormData

  const headers: Record<string, string> = {
    ...(isFormData ? {} : { 'Content-Type': 'application/json' }),
    ...(token ? { Authorization: `Bearer ${token}` } : {}),
    ...(options.headers || {}),
  }

  try {
    const response = await fetch(`${API_BASE_URL}${path}${buildQueryString(options.query)}`, {
      method,
      headers,
      body: options.body === undefined ? undefined : isFormData ? (options.body as BodyInit) : JSON.stringify(options.body),
      signal: controller.signal,
      credentials: 'include',
      cache: options.cache,
    })

    const contentType = response.headers.get('content-type') || ''
    if (options.onEventId && response.ok && response.body && contentType.includes('text/event-stream')) {
      const reader = response.body.pipeThrough(new TextDecoderStream()).getReader()
      let buffer = ''
      try {
        while (true) {
          const { value, done } = await reader.read()
          if (done) break
          const frames = (buffer + value).split(/\r?\n\r?\n/)
          buffer = frames.pop() || ''
          for (const frame of frames) {
            const id = /^id:\s*(\d+)\s*$/m.exec(frame)?.[1]
            if (id && Number.isSafeInteger(Number(id))) options.onEventId(Number(id))
          }
        }
        return undefined as T
      } finally {
        await reader.cancel()
      }
    }
    const isJson = contentType.includes('application/json')
    const data = isJson ? await response.json() : await response.text()

    if (!response.ok) {
      if (response.status === 401) {
        clearTokens()
        if (typeof window !== 'undefined' && window.location.pathname !== '/login') {
          window.location.assign('/login')
        }
      }
      throw new HttpError(response.statusText || 'Request failed', response.status, data)
    }

    if (options.onEventId) throw new HttpError('事件连接中断', response.status, data)
    return data as T
  } finally {
    clearTimeout(timeout)
    options.signal?.removeEventListener('abort', forwardAbort)
  }
}

export const http = {
  get<T>(path: string, options?: Omit<RequestOptions, 'method' | 'body'>) {
    return request<T>(path, { ...options, method: 'GET' })
  },
  post<T>(path: string, body?: unknown, options?: Omit<RequestOptions, 'method' | 'body'>) {
    return request<T>(path, { ...options, method: 'POST', body })
  },
  put<T>(path: string, body?: unknown, options?: Omit<RequestOptions, 'method' | 'body'>) {
    return request<T>(path, { ...options, method: 'PUT', body })
  },
  patch<T>(path: string, body?: unknown, options?: Omit<RequestOptions, 'method' | 'body'>) {
    return request<T>(path, { ...options, method: 'PATCH', body })
  },
  delete<T>(path: string, options?: Omit<RequestOptions, 'method' | 'body'>) {
    return request<T>(path, { ...options, method: 'DELETE' })
  },
}
