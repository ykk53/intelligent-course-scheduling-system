import { effectScope, reactive } from 'vue'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { flushPromises } from '@vue/test-utils'
import { useAgentTasks } from '../useAgentTasks'

const api = vi.hoisted(() => ({
  tools: vi.fn(),
  list: vi.fn(),
  get: vi.fn(),
  events: vi.fn(),
  command: vi.fn(),
  create: vi.fn(),
  artifact: vi.fn(),
}))
vi.mock('@/api/services/task.service', () => ({ taskApi: api }))
let scope = effectScope()
const task = {
  id: 'one',
  runId: 'a',
  revision: 2,
  semesterCode: 'term',
  state: 'WAITING_APPROVAL',
  checkpoints: [],
}
function setup() {
  const props = reactive({ semester: 'term', username: 'owner', dirty: false, open: true })
  const agent = scope.run(() => useAgentTasks(props))!
  return { props, agent }
}
beforeEach(() => {
  scope = effectScope()
  vi.resetAllMocks()
  sessionStorage.clear()
  api.tools.mockResolvedValue({ enabled: true, trial: true, write: true })
  api.list.mockResolvedValue([task])
  api.get.mockResolvedValue({ task, events: [] })
})
afterEach(() => scope.stop())
describe('workspace recovery', () => {
  it('keeps an explicitly resolved next semester separate from the page semester', async () => {
    const { agent, props } = setup()
    await flushPromises()
    const next = { ...task, semesterCode: 'next', id: 'next-task' }
    api.create.mockResolvedValue(next)
    api.get.mockResolvedValue({ task: next, events: [] })
    await agent.create('帮我完成下学期排课', 'TRIAL', 'AUTO', '', [], 'next')
    await flushPromises()
    expect(props.semester).toBe('term')
    expect(agent.task.value?.semesterCode).toBe('next')
    expect(sessionStorage.getItem('icss-task:' + JSON.stringify(['owner', 'next']))).toBe(
      'next-task',
    )
    expect(sessionStorage.getItem('icss-task:' + JSON.stringify(['owner', 'term']))).toBeNull()
  })
  it('never posts a confirmation over unsaved changes', async () => {
    const { agent, props } = setup()
    await flushPromises()
    await agent.select('one')
    await flushPromises()
    props.dirty = true
    expect(await agent.command('approve')).toBe(false)
    expect(api.command).not.toHaveBeenCalled()
  })
  it('discards a late snapshot after switching semesters', async () => {
    let finish!: (value: unknown) => void
    api.get.mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finish = resolve
        }),
    )
    const { agent, props } = setup()
    await flushPromises()
    await agent.select('one')
    props.semester = 'different'
    await flushPromises()
    finish({ task, events: [] })
    await flushPromises()
    expect(agent.task.value).toBeUndefined()
  })
  it('reuses the idempotency key after an uncertain result', async () => {
    const { agent } = setup()
    await flushPromises()
    await agent.select('one')
    await flushPromises()
    api.command.mockRejectedValue(new Error('timeout'))
    await agent.command('approve', { candidateHash: 'hash' })
    await agent.command('approve', { candidateHash: 'hash' })
    expect(api.command.mock.calls[0]![2]).toEqual(api.command.mock.calls[1]![2])
    expect(api.command.mock.calls[0]![0]).toMatchObject({ revision: 2, runId: 'a' })
  })
  it('deduplicates events and follows the database snapshot', async () => {
    api.get
      .mockResolvedValueOnce({ task: { ...task, state: 'RUNNING' }, events: [{ sequence: 4 }] })
      .mockResolvedValue({ task, events: [{ sequence: 4 }, { sequence: 5 }] })
    api.events.mockImplementation(
      (_id: string, after: number, _signal: AbortSignal, event: (n: number) => void) => {
        expect(after).toBe(4)
        event(4)
        event(5)
        event(5)
        return new Promise(() => {})
      },
    )
    const { agent } = setup()
    await flushPromises()
    await agent.select('one')
    await flushPromises()
    expect(api.get).toHaveBeenCalledTimes(2)
    expect(agent.task.value?.state).toEqual('WAITING_APPROVAL')
  })
})
