import { dialogApi, type DialogDraft } from '@/api/services/dialog.service'

// Serialize updates per authenticated scope. A stale tab must never clobber another tab.
export function dialogInbox(
  semester: string,
  valid: () => boolean,
  warning: (msg: string) => void,
) {
  let version: number | undefined
  let pending: DialogDraft[] | undefined
  let inflight = false
  let saved = ''
  let conflict = false
  let remember: () => void = () => {}
  const key = 'icss-dialog-sync:'
  const pack = (items: DialogDraft[]) =>
    JSON.stringify(items, (k, v) => (v == null ? undefined : v))
  async function drain() {
    if (inflight || conflict || version === undefined || !valid()) return
    inflight = true
    try {
      while (pending && valid()) {
        const items = pending
        pending = undefined
        const next = pack(items)
        if (next === saved) continue
        const result = await dialogApi.save({ semester, version, items })
        if (!valid()) return
        version = result.version
        saved = next
      }
    } catch (e) {
      conflict = true
      if (valid())
        warning(e instanceof Error ? e.message : '对话草稿同步失败，当前标签页保留本地副本。')
    } finally {
      inflight = false
    }
  }
  return {
    async load(local: DialogDraft[], storageKey: string) {
      try {
        const state = await dialogApi.load(semester)
        if (!valid() || state.semester !== semester) return
        version = state.version
        const remote = JSON.parse(pack(state.items)) as DialogDraft[]
        saved = pack(remote)
        const known = Number(sessionStorage.getItem(key + storageKey) || 0)
        // Old cached items must not reappear after a reset on another device.
        const useLocal = state.version === 0 || known === state.version
        const items = useLocal ? local : remote
        if (pending && !useLocal && pack(pending) !== saved) {
          conflict = true
          warning('另一窗口更新了未完成的工作。当前草稿只在此页保留，刷新后可核对服务器记录。')
          return
        }
        if (!pending && useLocal) pending = local
        remember = () => {
          try {
            sessionStorage.setItem(key + storageKey, String(version))
          } catch {
            warning('浏览器无法保存当前对话进度。')
          }
        }
        remember()
        void drain().then(() => {
          if (valid() && !conflict) remember()
        })
        return items
      } catch {
        if (valid()) warning('暂时无法同步未完成事项，仍可在本页继续。')
      }
    },
    write(items: DialogDraft[]) {
      pending = JSON.parse(pack(items))
      void drain().then(() => {
        if (valid() && !conflict && version !== undefined) remember()
      })
    },
  }
}
