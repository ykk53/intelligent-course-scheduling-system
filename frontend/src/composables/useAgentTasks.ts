import { computed, onScopeDispose, ref, shallowRef, watch } from 'vue'
import { createRequestId } from '@/utils/requestId'
import {
  taskApi,
  type AgentTask,
  type Artifact,
  type Operation,
  type TaskEvent,
  type TaskHeader,
  type TaskInput,
  type TaskKind,
  type TaskMode,
  type TaskTools,
} from '@/api/services/task.service'

function lastSequence(events: TaskEvent[]) {
  return events[events.length - 1]?.sequence ?? 0
}

export function useAgentTasks(props: {
  semester: string
  session?: string
  username: string
  dirty: boolean
  open: boolean
}) {
  const tools = ref<TaskTools>()
  const tasks = ref<TaskHeader[]>([])
  const task = shallowRef<AgentTask>()
  const events = shallowRef<TaskEvent[]>([])
  const artifact = shallowRef<Artifact>()
  const other = shallowRef<Artifact>()
  const busy = ref(false)
  const error = ref('')
  const offline = ref(false)
  const hasMore = ref(false)
  const active = computed(
    () => !!task.value && ['QUEUED', 'RUNNING', 'PAUSING'].includes(task.value.state),
  )
  const candidate = computed(() => artifact.value?.candidates[0])
  const key = computed(() => 'icss-task:' + JSON.stringify([props.username, props.semester]))
  let generation = 0
  let controller: AbortController | undefined
  let retry: ReturnType<typeof setTimeout> | undefined
  let disposed = false
  let selected = ''
  let selectedTerm = ''
  let previous = ''
  let requestId = ''
  let compareSeq = 0
  let want = 0
  function failure(e: unknown) {
    error.value = e instanceof Error ? e.message : '连接失败，请重新核对任务状态'
  }
  function reset() {
    ++generation
    ++compareSeq
    selected = ''
    controller?.abort()
    clearTimeout(retry)
    task.value = undefined
    events.value = []
    artifact.value = other.value = undefined
    offline.value = false
    error.value = ''
    want = 0
  }
  function identity(input: unknown) {
    const signature = JSON.stringify(input)
    if (signature !== previous) {
      previous = signature
      requestId = createRequestId()
    }
    return requestId
  }
  async function list(append = false) {
    const scope = key.value
    const result = await taskApi.list(props.semester, append ? tasks.value.length : 0)
    if (disposed || scope !== key.value) return
    hasMore.value = result.length === 30
    tasks.value = append ? [...tasks.value, ...result] : result
  }
  async function refresh(epoch: number) {
    const view = await taskApi.get(selected)
    if (epoch !== generation || disposed || view.task.semesterCode !== selectedTerm) return
    if (lastSequence(events.value) > lastSequence(view.events)) return
    if (view.task.revision !== task.value?.revision) {
      artifact.value = other.value = undefined
      ++compareSeq
    }
    task.value = view.task
    events.value = view.events
    tasks.value = tasks.value.map((row) =>
      row.id === selected
        ? { ...row, state: view.task.state, revision: view.task.revision, goal: view.task.goal }
        : row,
    )
    if (
      !artifact.value &&
      view.task.checkpoints.some((c) => c.revision === view.task.revision && c.candidate)
    ) {
      const item = await taskApi.artifact(selected, view.task.revision)
      if (epoch === generation && task.value?.revision === item.revision) artifact.value = item
    }
  }
  async function follow(epoch: number) {
    if (epoch !== generation || disposed || !props.open || !selected) return
    controller = new AbortController()
    const signal = controller.signal
    try {
      await refresh(epoch)
      if (signal.aborted || epoch !== generation) return
      offline.value = false
      if (!active.value) return
      want = lastSequence(events.value)
      let pending = false
      await taskApi.events(selected, want, signal, (seq) => {
        if (signal.aborted || seq <= want) return
        want = seq
        if (pending) return
        pending = true
        void (async () => {
          try {
            while (!signal.aborted && lastSequence(events.value) < want) {
              await refresh(epoch)
              if (epoch !== generation || signal.aborted) break
              if (!active.value) {
                controller?.abort()
                break
              }
            }
          } catch {
            if (epoch === generation) {
              offline.value = true
              controller?.abort()
            }
          } finally {
            pending = false
          }
        })()
      })
    } catch (e) {
      if (!signal.aborted && epoch === generation) {
        offline.value = true
        if (!task.value) failure(e)
      }
    }
    if (epoch === generation && !disposed && (active.value || offline.value))
      retry = setTimeout(() => void follow(epoch), offline.value ? 3000 : 500)
  }
  async function select(id: string, semester = props.semester) {
    reset()
    selected = id
    selectedTerm = semester
    if (id) {
      sessionStorage.setItem('icss-task:' + JSON.stringify([props.username, semester]), id)
      void follow(generation)
    } else sessionStorage.removeItem(key.value)
  }
  async function compare(revision: number) {
    const order = ++compareSeq
    other.value = undefined
    if (!revision) return
    try {
      const item = await taskApi.artifact(selected, revision)
      if (order === compareSeq) other.value = item
    } catch (e) {
      if (order === compareSeq) failure(e)
    }
  }
  async function perform(run: () => Promise<AgentTask>, publish = false) {
    if (busy.value) return false
    const scope = key.value
    busy.value = true
    error.value = ''
    try {
      const result = await run()
      if (disposed || key.value !== scope) return false
      previous = ''
      if (publish && result.applied)
        window.dispatchEvent(
          new CustomEvent('agent-schedule-updated', {
            detail: { semester: result.semesterCode, taskId: result.id },
          }),
        )
      if (result.id !== selected) await select(result.id, result.semesterCode)
      else {
        controller?.abort()
        clearTimeout(retry)
        task.value = result
        if (artifact.value?.revision !== result.revision) {
          artifact.value = other.value = undefined
          ++compareSeq
        }
        void follow(++generation)
      }
      void list().catch(failure)
      return true
    } catch (e) {
      if (scope === key.value && !disposed) {
        failure(e)
        if (selected)
          void refresh(generation).catch(() => {
            offline.value = true
          })
      }
      return false
    } finally {
      busy.value = false
    }
  }
  function create(
    goal: string,
    kind: TaskKind,
    mode: TaskMode,
    className: string,
    locks: number[] = [],
    semesterCode = props.semester,
  ) {
    const input = {
      semesterCode,
      goal,
      kind,
      mode,
      className,
      locks,
      sessionId: props.session || undefined,
    }
    return perform(() => taskApi.create({ ...input, requestId: identity(input) }))
  }
  function command(op: Operation, input: TaskInput = {}) {
    const t = task.value
    if (!t || (props.dirty && op === 'approve')) return Promise.resolve(false)
    return perform(
      () => taskApi.command(t, op, identity([t.id, t.revision, t.runId, op, input]), input),
      op === 'approve',
    )
  }
  watch(
    [key, () => props.open],
    async ([, open]) => {
      reset()
      tasks.value = []
      tools.value = undefined
      if (!open || !props.semester) return
      const epoch = generation
      try {
        const capabilities = await taskApi.tools()
        if (disposed || epoch !== generation) return
        tools.value = capabilities
        if (!capabilities.enabled) return
        await list()
        if (disposed || epoch !== generation) return
        const id = sessionStorage.getItem(key.value)
        if (id && tasks.value.some((t) => t.id === id)) await select(id)
      } catch (e) {
        if (epoch === generation) failure(e)
      }
    },
    { immediate: true },
  )
  onScopeDispose(() => {
    disposed = true
    reset()
  })
  return {
    tools,
    tasks,
    task,
    active,
    events,
    artifact,
    candidate,
    other,
    busy,
    error,
    offline,
    hasMore,
    command,
    create,
    select,
    compare,
    more: () => list(true).catch(failure),
  }
}
