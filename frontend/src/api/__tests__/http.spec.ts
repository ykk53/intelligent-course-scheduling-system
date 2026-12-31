import { afterEach, describe, expect, it, vi } from 'vitest'
import { http } from '../http'

afterEach(() => { vi.unstubAllGlobals(); vi.useRealTimers() })

function abortableFetch() {
  const fetch = vi.fn((_url: string, options: RequestInit) => new Promise((_resolve, reject) => {
    const abort = () => reject(new DOMException('Aborted', 'AbortError'))
    if (options.signal?.aborted) abort()
    else options.signal?.addEventListener('abort', abort, { once: true })
  }))
  vi.stubGlobal('fetch', fetch)
  return fetch
}

describe('HTTP cancellation and deadline', () => {
  it('still enforces its deadline when an external signal is supplied', async () => {
    vi.useFakeTimers(); const fetch = abortableFetch(); const external = new AbortController()
    const pending = http.get('/test', { signal: external.signal, timeoutMs: 50 })
    const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' })
    await vi.advanceTimersByTimeAsync(50); await rejected
    expect(external.signal.aborted).toBe(false)
    expect(fetch.mock.calls[0]![1].signal?.aborted).toBe(true)
  })
  it('forwards external cancellation and removes the listener when finished', async () => {
    abortableFetch(); const external = new AbortController()
    const remove = vi.spyOn(external.signal, 'removeEventListener')
    const pending = http.get('/test', { signal: external.signal, timeoutMs: 10000 })
    const rejected = expect(pending).rejects.toMatchObject({ name: 'AbortError' })
    external.abort(); await rejected
    expect(remove).toHaveBeenCalledWith('abort', expect.any(Function))
  })
  it('honors an already aborted signal before starting the request', async () => {
    const fetch = abortableFetch(); const external = new AbortController(); external.abort()
    await expect(http.get('/test', { signal: external.signal })).rejects.toMatchObject({ name: 'AbortError' })
    expect(fetch.mock.calls[0]![1].signal?.aborted).toBe(true)
  })
})
