import { test, expect } from '@playwright/test'
import type { Page } from '@playwright/test'

const storageKey = 'icss-agent-conversation'
const rules = { periodCounts: { morning: 4, afternoon: 4, evening: 4 }, allowCourseOverlap: false, allowCrossPeriod: false, version: 1 }
function deferred() {
  let resolve = () => {}
  const promise = new Promise<void>(done => { resolve = done })
  return { promise, resolve }
}

async function setup(page: Page) {
  const state = {
    username: 'chat-user', authCode: 0,
    chatMode: 'html' as 'html' | 'text' | 'error' | 'network',
    resetMode: 'success' as 'success' | 'error' | 'network' | 'missing',
    actionMode: 'success' as 'success' | 'error' | 'network',
    nullMetadata: false,
    chatGate: undefined as Promise<void> | undefined,
    actionGate: undefined as Promise<void> | undefined,
    resetGate: undefined as Promise<void> | undefined,
    authGate: undefined as Promise<void> | undefined,
    requests: [] as { prompt: string; sessionId: string; inputs: { semesterCode: string } }[],
    resets: [] as { sessionId?: string }[], confirms: 0, cancels: 0,
    actionRequests: [] as { actionId: string; sessionId: string; semesterCode: string; action?: unknown }[],
    errors: [] as string[],
  }
  page.on('pageerror', error => state.errors.push(error.message))
  await page.addInitScript(() => {
    localStorage.setItem('icss_access_token', 'chat-browser-test-token')
    if (!localStorage.getItem('schedule-semester-selection')) localStorage.setItem('schedule-semester-selection', '2025-2026-2')
    window.addEventListener('agent-schedule-updated', () => {
      document.body.dataset.scheduleUpdates = String(Number(document.body.dataset.scheduleUpdates || 0) + 1)
    })
  })
  await page.route('**/api/**', async route => {
    const path = new URL(route.request().url()).pathname
    if (!path.startsWith('/api/')) { await route.continue(); return }
    let data: unknown = null
    let code = 0
    let message = 'success'
    if (path === '/api/auth/me') {
      await state.authGate
      code = state.authCode
      data = { userId: 1, username: state.username, roles: ['ADMIN'] }
    } else if (path === '/api/semesters') data = {
      version: 1, currentSemesterCode: '2025-2026-2', semesters: [
        { id: 1, code: '2025-2026-2', name: '2025-2026 学年第二学期', needsSchedule: true, hidden: false },
        { id: 2, code: '2025-2026-1', name: '2025-2026 学年第一学期', needsSchedule: true, hidden: false },
      ],
    }
    else if (path === '/api/system/settings') data = rules
    else if (path === '/api/courses') data = { records: [], total: 0, page: 1, pageSize: 1000 }
    else if (path === '/api/schedules') data = { placements: [], rules }
    else if (path === '/api/agent/chat') {
      const request = route.request().postDataJSON() as typeof state.requests[number]
      state.requests.push(request)
      await state.chatGate
      if (state.chatMode === 'network') { await route.abort(); return }
      if (state.chatMode === 'error') { code = 4100; message = '模型暂时不可用' }
      data = { sessionId: request.sessionId, provider: state.nullMetadata ? null : 'fixture', model: state.nullMetadata ? null : 'browser-test',
        answer: `回复：${request.prompt}`, answerHtml: state.chatMode === 'text' ? '' : `<p>回复：${request.prompt}</p>`,
        pendingAction: request.prompt === '调课预览' ? { type: 'MOVE_LESSON', actionId: 'server-preview-id', sessionId: request.sessionId, semesterCode: request.inputs.semesterCode, summary: '测试课程移至周二第一节', payload: { lessonId: 1 } } : undefined }
    } else if (path === '/api/agent/conversation/reset') {
      state.resets.push(route.request().postDataJSON() as { sessionId?: string })
      await state.resetGate
      if (state.resetMode === 'network') { await route.abort(); return }
      if (state.resetMode === 'error') { code = 4100; message = '会话重置失败' }
      data = state.resetMode === 'missing' ? {} : { sessionId: `reset-session-${state.resets.length}` }
    } else if (path.startsWith('/api/agent/actions/')) {
      state.actionRequests.push(route.request().postDataJSON() as typeof state.actionRequests[number])
      if (path.endsWith('/confirm')) state.confirms += 1
      else state.cancels += 1
      await state.actionGate
      if (state.actionMode === 'network') { await route.abort(); return }
      if (state.actionMode === 'error') { code = 4001; message = '课表已变更，请重新预览' }
      data = { provider: 'local', model: 'rules', answer: path.endsWith('/confirm') ? '调课执行成功' : '调课已取消' }
    }
    await route.fulfill({ json: { code, message, data } })
  })
  return state
}

async function open(page: Page) {
  await page.goto('/import')
  await expect(page.getByRole('button', { name: '新建会话', exact: true })).toBeEnabled()
  await page.locator('.sidebar-toggle-edge').click()
  await expect(page.locator('.agent-sidebar')).toHaveClass(/is-open/)
}
const draft = (page: Page) => page.locator('.assistant-footer textarea')
const send = (page: Page) => page.locator('.assistant-footer').getByRole('button', { name: '发送', exact: true })
const reset = (page: Page) => page.getByRole('button', { name: '新建会话', exact: true })
const dialog = (page: Page) => page.getByRole('dialog', { name: '新建会话', exact: true })
async function ask(page: Page, prompt: string) {
  await draft(page).fill(prompt)
  await send(page).click()
  await expect(send(page)).toBeEnabled()
}
async function snapshot(page: Page) {
  return page.evaluate(key => JSON.parse(sessionStorage.getItem(key) || '{}') as { sessionId: string; draft: string; messages: { content: string; status: string; actionStatus?: string }[] }, storageKey)
}

test('all rounds remain ordered, HTML and plain text render, session is reused', async ({ page }) => {
  const state = await setup(page); await open(page)
  await ask(page, '第一问'); state.chatMode = 'text'; await ask(page, '第二问 <仅文本>')
  await expect(page.locator('.assistant-msg')).toHaveCount(4)
  await expect(page.locator('.assistant-msg .reply-content')).toHaveText(['第一问', '回复：第一问', '第二问 <仅文本>', '回复：第二问 <仅文本>'])
  expect(state.requests[0]?.sessionId).toMatch(/^icss-/)
  expect(state.requests[1]?.sessionId).toBe(state.requests[0]?.sessionId)
  await page.getByRole('button', { name: '收起面板' }).click()
  await page.locator('.sidebar-toggle-edge').click()
  await expect(page.locator('.assistant-msg')).toHaveCount(4)
  await page.getByRole('button', { name: '设置', exact: true }).click()
  await expect(page.locator('.assistant-msg')).toHaveCount(4)
  expect(state.errors).toEqual([])
})

test('nullable provider metadata does not invalidate conversation restoration', async ({ page }) => {
  const state = await setup(page); state.nullMetadata = true; await open(page)
  await ask(page, '取消刚才的操作')
  await page.reload()
  await expect(page.locator('.assistant-msg')).toHaveCount(2)
  await expect(page.locator('.assistant-msg .reply-content')).toHaveText(['取消刚才的操作', '回复：取消刚才的操作'])
  expect(state.errors).toEqual([])
})

test('refresh restores all messages, open panel, draft and original session after delayed login', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '刷新之前')
  await draft(page).fill('尚未发送的草稿')
  const gate = deferred(); state.authGate = gate.promise
  await page.reload({ waitUntil: 'domcontentloaded' }); gate.resolve()
  await expect(page.locator('.agent-sidebar')).toHaveClass(/is-open/)
  await expect(page.locator('.assistant-msg')).toHaveCount(2)
  await expect(draft(page)).toHaveValue('尚未发送的草稿')
  await send(page).click(); await expect(send(page)).toBeEnabled()
  expect(state.requests[1]?.sessionId).toBe(state.requests[0]?.sessionId)
  await expect(page.locator('.assistant-msg')).toHaveCount(4)
  expect(state.errors).toEqual([])
})

test('new conversation cancel, Escape and close retain history and make no reset request', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '保留的记录'); await draft(page).fill('保留的草稿')
  const dismissers = [
    () => dialog(page).getByRole('button', { name: '取消', exact: true }).click(),
    () => page.keyboard.press('Escape'),
    () => dialog(page).getByRole('button', { name: '关闭此对话框' }).click(),
  ]
  for (const dismiss of dismissers) {
    await reset(page).click(); await expect(dialog(page)).toContainText('删除当前会话的全部历史记录')
    await dismiss()
    await expect(dialog(page)).toBeHidden(); await expect(reset(page)).toBeEnabled()
    await expect(page.locator('.assistant-msg')).toHaveCount(2); await expect(draft(page)).toHaveValue('保留的草稿')
  }
  expect(state.resets).toEqual([])
})

test('confirmed new conversation clears only after backend success and stays empty after refresh', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '旧会话'); await draft(page).fill('旧草稿')
  const gate = deferred(); state.resetGate = gate.promise
  await reset(page).click(); await dialog(page).getByRole('button', { name: '确认新建' }).click()
  await expect.poll(() => state.resets.length).toBe(1)
  await expect(page.locator('.assistant-msg')).toHaveCount(2); await expect(send(page)).toBeDisabled()
  gate.resolve(); await expect(page.locator('.assistant-msg')).toHaveCount(0); await expect(draft(page)).toHaveValue('')
  expect(state.resets[0]?.sessionId).toBe(state.requests[0]?.sessionId)
  await page.reload(); await expect(reset(page)).toBeEnabled()
  await expect(page.locator('.assistant-msg')).toHaveCount(0)
  await ask(page, '新会话问题'); expect(state.requests[1]?.sessionId).toBe('reset-session-1')
})

for (const mode of ['error', 'network', 'missing'] as const) {
  test(`new conversation ${mode} failure preserves session, records and draft`, async ({ page }) => {
    const state = await setup(page); await open(page); await ask(page, '不能丢失'); await draft(page).fill('草稿仍在')
    state.resetMode = mode
    await reset(page).click(); await dialog(page).getByRole('button', { name: '确认新建' }).click()
    await expect(reset(page)).toBeEnabled(); await expect(page.locator('.el-message--error')).toBeVisible()
    await expect(page.locator('.assistant-msg')).toHaveCount(2); await expect(draft(page)).toHaveValue('草稿仍在')
    expect((await snapshot(page)).sessionId).toBe(state.requests[0]?.sessionId)
    await page.reload(); await expect(page.locator('.assistant-msg')).toHaveCount(2)
  })
}

test('refresh during request restores an interrupted row without automatic resending', async ({ page }) => {
  const state = await setup(page); await open(page)
  const gate = deferred(); state.chatGate = gate.promise
  await draft(page).fill('刷新中的问题'); await send(page).click()
  await expect(page.getByText('正在处理', { exact: true })).toBeVisible(); await expect(reset(page)).toBeDisabled()
  await page.reload(); await expect(page.getByText('请求已中断或网络连接失败，请重新提问。')).toBeVisible()
  gate.resolve(); state.chatGate = undefined
  expect(state.requests).toHaveLength(1)
  await ask(page, '继续提问'); await expect(page.locator('.assistant-msg')).toHaveCount(4)
  expect(state.requests[1]?.sessionId).toBe(state.requests[0]?.sessionId)
})

for (const mode of ['error', 'network'] as const) {
  test(`chat ${mode} failure keeps older messages and permits the next question`, async ({ page }) => {
    const state = await setup(page); await open(page); await ask(page, '成功问题')
    state.chatMode = mode; await ask(page, '失败问题')
    await expect(page.locator('.assistant-msg.is-error')).toHaveCount(1)
    await expect(page.locator('.assistant-msg')).toHaveCount(4)
    state.chatMode = 'html'; await ask(page, '再次提问')
    await expect(page.locator('.assistant-msg')).toHaveCount(6)
    await page.reload(); await expect(page.locator('.assistant-msg')).toHaveCount(6)
  })
}

test('Enter sends once, Shift+Enter inserts newline and IME Enter does not send', async ({ page }) => {
  const state = await setup(page); await open(page)
  await draft(page).fill('中文输入'); await draft(page).dispatchEvent('keydown', { key: 'Enter', isComposing: true })
  expect(state.requests).toHaveLength(0)
  await draft(page).press('Shift+Enter'); await expect(draft(page)).toHaveValue('中文输入\n')
  const gate = deferred(); state.chatGate = gate.promise
  await draft(page).press('Enter'); await expect.poll(() => state.requests.length).toBe(1)
  await draft(page).fill('等待时输入的下一问'); await draft(page).press('Enter')
  expect(state.requests).toHaveLength(1); await expect(send(page)).toBeDisabled()
  gate.resolve(); await expect(send(page)).toBeEnabled(); await expect(draft(page)).toHaveValue('等待时输入的下一问')
})

test('long history scrolls independently and new answer does not pull a reader from old messages', async ({ page }) => {
  const state = await setup(page); await page.setViewportSize({ width: 1366, height: 768 }); await open(page)
  for (let i = 1; i <= 12; i++) await ask(page, `第${i}轮：${'长消息内容。'.repeat(15)}`)
  const body = page.getByRole('log', { name: '本轮聊天记录' })
  expect(await body.evaluate(el => el.scrollHeight > el.clientHeight)).toBe(true)
  await expect(send(page)).toBeInViewport()
  const gate = deferred(); state.chatGate = gate.promise
  await draft(page).fill('等待期间阅读历史'); await send(page).click()
  await body.evaluate(el => { el.scrollTop = 0 }); await expect(page.getByRole('button', { name: '回到最新消息', exact: true })).toBeVisible()
  gate.resolve(); await expect(page.getByRole('button', { name: '有新消息，回到最新' })).toBeVisible()
  expect(await body.evaluate(el => el.scrollTop)).toBeLessThan(30)
  await page.getByRole('button', { name: '有新消息，回到最新' }).click()
  await expect.poll(() => body.evaluate(el => el.scrollHeight - el.scrollTop - el.clientHeight)).toBeLessThan(5)
  await page.screenshot({ path: 'test-results/assistant-long-history-768.png', animations: 'disabled' })
  await body.evaluate(el => { el.scrollTop = 0 }); await expect(page.locator('.assistant-msg').first()).toContainText('第1轮')
  expect((await snapshot(page)).messages).toHaveLength(26)
  expect(state.errors).toEqual([])
})

test('semester switch and switch back reject a late old reply', async ({ page }) => {
  const state = await setup(page); await open(page)
  const gate = deferred(); state.chatGate = gate.promise
  await draft(page).fill('旧学期回复'); await send(page).click(); await expect.poll(() => state.requests.length).toBe(1)
  for (const name of ['2025-2026 学年第一学期', '2025-2026 学年第二学期']) {
    await page.locator('.semester-select').click(); await page.getByRole('option').filter({ hasText: name }).click()
    await expect(page.locator('.assistant-msg')).toHaveCount(0)
  }
  state.chatGate = undefined; gate.resolve(); await ask(page, '新上下文')
  await expect(page.locator('.assistant-msg')).toHaveCount(2)
  await expect(page.getByRole('log')).not.toContainText('旧学期回复')
  expect(state.requests[1]?.sessionId).not.toBe(state.requests[0]?.sessionId)
})

test('account switch and expired login clear cached history', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '甲账号隐私')
  state.username = 'another-user'; await page.reload(); await expect(reset(page)).toBeEnabled()
  await expect(page.locator('.assistant-msg')).toHaveCount(0)
  await page.locator('.sidebar-toggle-edge').click()
  await ask(page, '乙账号问题'); state.authCode = 4010; await page.reload(); await expect(page).toHaveURL(/login/)
  expect(await page.evaluate(key => sessionStorage.getItem(key), storageKey)).toBeNull()
  state.authCode = 0; await page.goto('/import'); await expect(reset(page)).toBeEnabled()
  await expect(page.locator('.assistant-msg')).toHaveCount(0)
})

test('logout clears history before another login', async ({ page }) => {
  await setup(page); await open(page); await ask(page, '退出前记录')
  await page.getByRole('button', { name: '退出登录', exact: true }).click()
  await page.getByRole('dialog', { name: '退出登录', exact: true }).getByRole('button', { name: '确认', exact: true }).click()
  await expect(page).toHaveURL(/login/)
  expect(await page.evaluate(key => sessionStorage.getItem(key), storageKey)).toBeNull()
})

for (const confirm of [true, false]) {
  test(`pending action survives refresh, ${confirm ? 'confirm' : 'cancel'} appends result and cannot repeat`, async ({ page }) => {
    const state = await setup(page); await open(page); await ask(page, '调课预览'); await page.reload()
    const card = page.locator('.assistant-confirm'); await expect(card).toContainText('测试课程移至周二第一节')
    await card.getByRole('button', { name: confirm ? '确认执行' : '取消', exact: true }).click()
    await expect(card).toContainText(confirm ? '已执行' : '已取消')
    await expect(card.getByRole('button')).toHaveCount(0); await expect(page.locator('.assistant-msg')).toHaveCount(3)
    expect(state.confirms).toBe(confirm ? 1 : 0); expect(state.cancels).toBe(confirm ? 0 : 1)
    expect(state.actionRequests).toEqual([{ actionId: 'server-preview-id', sessionId: state.requests[0]?.sessionId, semesterCode: '2025-2026-2' }])
    await expect(page.locator('body[data-schedule-updates="1"]')).toHaveCount(confirm ? 1 : 0)
    await page.reload(); await expect(card).toContainText(confirm ? '已执行' : '已取消')
    await expect(card.getByRole('button')).toHaveCount(0)
  })
}

test('action rejection retains preview for retry, new question supersedes old preview', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '调课预览'); state.actionMode = 'error'
  await page.locator('.assistant-confirm').getByRole('button', { name: '确认执行' }).click()
  await expect(page.locator('.action-error')).toContainText('课表已变更，请重新预览')
  await expect(page.locator('.assistant-confirm').getByRole('button', { name: '确认执行' })).toBeEnabled()
  await ask(page, '继续查询')
  await expect(page.locator('.assistant-confirm')).toContainText('此预览已被替换或已失效，请以最新预览为准。')
  await expect(page.locator('.assistant-confirm button')).toHaveCount(0)
})

test('failed cancellation is not shown as successful', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '调课预览'); state.actionMode = 'error'
  await page.locator('.assistant-confirm').getByRole('button', { name: '取消', exact: true }).click()
  await expect(page.locator('.action-error')).toBeVisible(); await expect(page.locator('.action-state')).toHaveCount(0)
  await expect(page.locator('.assistant-msg')).toHaveCount(2)
})

test('transport failure during confirmation marks uncertain result without enabling duplicate execution', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '调课预览'); state.actionMode = 'network'
  await page.locator('.assistant-confirm').getByRole('button', { name: '确认执行' }).click()
  await expect(page.locator('.action-error')).toContainText('操作结果尚未确认')
  await expect(page.locator('.assistant-confirm button')).toHaveCount(0)
  expect(state.confirms).toBe(1)
})

test('refresh during action marks uncertain result and blocks new conversation while applying', async ({ page }) => {
  const state = await setup(page); await open(page); await ask(page, '调课预览')
  const gate = deferred(); state.actionGate = gate.promise
  await page.locator('.assistant-confirm').getByRole('button', { name: '确认执行' }).click()
  await expect(reset(page)).toBeDisabled(); await expect(send(page)).toBeDisabled()
  await page.reload(); await expect(page.locator('.action-error')).toContainText('操作结果尚未确认')
  gate.resolve(); await expect(page.locator('.assistant-confirm button')).toHaveCount(0)
  expect(state.confirms).toBe(1)
})

test('malformed cache shows recovery notice and sending still works', async ({ page }) => {
  await setup(page); await page.addInitScript(key => sessionStorage.setItem(key, '{invalid'), storageKey)
  await open(page); await expect(page.locator('.assistant-storage-warning')).toContainText('无法恢复聊天记录')
  await ask(page, '重新开始'); await expect(page.locator('.assistant-msg')).toHaveCount(2)
})

test('unavailable storage shows a visible warning without losing the current in-memory exchange', async ({ page }) => {
  await setup(page)
  await page.addInitScript(key => {
    const original = Storage.prototype.setItem
    Storage.prototype.setItem = function (name, value) {
      if (name === key) throw new DOMException('Storage full', 'QuotaExceededError')
      return original.call(this, name, value)
    }
  }, storageKey)
  await open(page); await ask(page, '存储异常时仍然可聊')
  await expect(page.locator('.assistant-msg')).toHaveCount(2)
  await expect(page.locator('.assistant-storage-warning')).toContainText('刷新可能丢失')
})

test('browsers without randomUUID can send and restore a stable session', async ({ page }) => {
  const state = await setup(page)
  await page.addInitScript(() => Object.defineProperty(crypto, 'randomUUID', { value: undefined, configurable: true }))
  await open(page); await ask(page, '兼容局域网访问'); await page.reload(); await ask(page, '继续使用原会话')
  expect(state.requests[0]?.sessionId).toMatch(/^icss-[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}$/)
  expect(state.requests[1]?.sessionId).toBe(state.requests[0]?.sessionId)
  expect(state.errors).toEqual([])
})

test('separate tabs keep their own current conversation', async ({ page }) => {
  const first = await setup(page); await open(page); await ask(page, '标签页甲')
  const other = await page.context().newPage()
  try {
    const second = await setup(other); await open(other); await expect(other.locator('.assistant-msg')).toHaveCount(0)
    await ask(other, '标签页乙')
    expect(second.requests[0]?.sessionId).not.toBe(first.requests[0]?.sessionId)
    await expect(page.locator('.assistant-msg')).toHaveCount(2)
    await expect(page.getByRole('log')).not.toContainText('标签页乙')
  } finally { await other.close() }
})
