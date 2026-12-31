import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium, expect } from '@playwright/test'

const api=process.env.ICSS_PAGINATION_API, token=process.env.ICSS_PAGINATION_TOKEN, session=process.env.ICSS_PAGINATION_SESSION, report=process.env.ICSS_PAGINATION_REPORT
const round=Number(process.env.ICSS_CONTINUATION_ROUND || '1')
assert(api && token && session && report && !/:(8080|5173)$/u.test(api))
const vite=await createServer({configFile:false,plugins:[vue()],resolve:{alias:{'@':fileURLToPath(new URL('../src',import.meta.url))}},server:{host:'127.0.0.1',port:0,proxy:{'/api':{target:api}}}})
await vite.listen()
const browser=await chromium.launch({channel:'msedge',headless:true})
const errors=[], requests=[], turns=[]
async function native(endpoint,body) {
  const response=await fetch(`${api}/api${endpoint}`,{method:body?'POST':'GET',headers:{Authorization:`Bearer ${token}`,'Content-Type':'application/json'},body:body?JSON.stringify(body):undefined})
  const value=await response.json();assert.equal(value.code,0,value.message);return value.data
}
let page
try {
  const before=await native('/schedules?semester=2027-2028-1')
  page=await browser.newPage({viewport:{width:1480,height:1040}})
  page.on('pageerror',e=>errors.push(e.message))
  page.on('request',r=>{if(new URL(r.url()).pathname.startsWith('/api/'))requests.push({path:new URL(r.url()).pathname,method:r.method()})})
  await page.addInitScript(({token})=>{localStorage.setItem('icss_access_token',token);localStorage.setItem('schedule-semester-selection','2027-2028-1')},{token})
  const origin=`http://127.0.0.1:${vite.httpServer.address().port}`
  await page.goto(`${origin}/import`)
  await page.getByRole('button',{name:'下一步：智能排课',exact:true}).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy','false',{timeout:30000})
  await page.evaluate(({session})=>{const value=JSON.parse(sessionStorage.getItem('icss-agent-conversation'));value.sessionId=session;value.messages=[];value.open=true;sessionStorage.setItem('icss-agent-conversation',JSON.stringify(value))},{session})
  await page.goto(`${origin}/import`)
  await page.getByRole('button',{name:'下一步：智能排课',exact:true}).click()
  await expect(page.locator('.workbench')).toHaveAttribute('aria-busy','false',{timeout:30000})
  if(!await page.locator('.assistant-footer textarea').isVisible())await page.locator('.sidebar-toggle-edge').click()
  const first=['白天，别的课可以移一下','可以','你倒是给我备选'][round-1]
  for(const prompt of [first,'第一个']) {
    await page.locator('.assistant-footer textarea').fill(prompt)
    await page.locator('.assistant-actions').getByRole('button',{name:'发送',exact:true}).click()
    await expect(page.locator('.reply-thinking')).toHaveCount(0,{timeout:180000})
    const answer=await page.locator('.assistant-msg.bot').last().innerText()
    const stored=await page.evaluate(()=>JSON.parse(sessionStorage.getItem('icss-agent-conversation')))
    assert.equal(stored.sessionId,session)
    turns.push({prompt,answer,result:stored.messages.at(-1)})
    await fs.writeFile(path.join(report,'turns.json'),JSON.stringify(turns,null,2))
    await page.screenshot({path:path.join(report,`turn-${turns.length}.png`),fullPage:true})
    assert(!/取证已关闭|重新开启查询|还没(?:有)?查|暂时给不出|下一步.*查可用|尚未形成完整回复|模型响应超时/u.test(answer),answer)
    assert.notEqual(stored.messages.at(-1).runtimeStatus,'failed',answer)
    if(turns.length===1) {
      assert.match(answer,/备选1/u);assert.match(answer,/理论/u);assert.match(answer,/实验/u)
      assert.equal(stored.messages.at(-1).action,undefined,'Search must not create preview authority')
      const targets=[...answer.matchAll(/(?:理论|实验\/实践)：周([一二三四五]) 第(\d+)–(\d+)节/gu)]
      assert(targets.length>=2,'Must display precise targets for both selected types')
      const group=before.placements.filter(p=>p.className==='计算机（师范）241')
      const daytimeEnd=before.rules.periodCounts.morning+before.rules.periodCounts.afternoon
      for(const match of targets) {
        const day=`周${match[1]}`,start=Number(match[2]),end=Number(match[3])
        assert(end<=daytimeEnd,'Every proposed period must be daytime according to the saved rule snapshot')
        assert(!group.some(p=>p.day===day && p.startUnit<=end && start<p.startUnit+p.span),`Candidate ${day}/${start}-${end} collides with the current class timetable`)
      }
    } else {
      const action=stored.messages.at(-1).action
      assert(action?.actionId,answer)
      const pending=await native(`/agent/actions/${action.actionId}?sessionId=${encodeURIComponent(session)}&semesterCode=2027-2028-1`)
      await fs.writeFile(path.join(report,'pending.json'),JSON.stringify(pending,null,2))
      assert.equal(action.type,'lesson_batch')
      assert.equal(action.payload.moves.length,2)
      assert.equal(new Set(action.payload.moves.map(m=>m.lessonId)).size,2)
      await native('/agent/actions/cancel',{actionId:action.actionId,sessionId:session,semesterCode:'2027-2028-1'})
    }
    const after=await native('/schedules?semester=2027-2028-1')
    assert.deepEqual(after,before,'Read/search/unconfirmed preview must not change the schedule')
  }
  await page.goto(`${origin}/import`)
  await page.getByRole('button',{name:'下一步：智能排课',exact:true}).click()
  if(!await page.locator('.assistant-footer textarea').isVisible())await page.locator('.sidebar-toggle-edge').click()
  await expect(page.locator('.assistant-msg.bot')).toHaveCount(2)
  assert.equal(errors.length,0)
  assert(!requests.some(r=>r.path==='/api/agent/actions/confirm'))
  const freshPrompt='计算机（师范）241的现代教育技术，理论课和实验课一起移到白天。请实际查出两个部分联合通过校验的备选，列两三个让我选。先不要生成预览，不要执行，不修改课表。'
  const fresh=await native('/agent/chat',{prompt:freshPrompt,sessionId:crypto.randomUUID(),requestId:crypto.randomUUID(),inputs:{semesterCode:'2027-2028-1'}})
  await fs.writeFile(path.join(report,'fresh-session.json'),JSON.stringify(fresh,null,2))
  assert.equal(fresh.runtimeStatus,'answer',fresh.answer)
  assert.match(fresh.answer,/备选1/u);assert.match(fresh.answer,/理论/u);assert.match(fresh.answer,/实验/u)
  assert(!fresh.pendingAction,'Fresh search must not create preview authority')
  assert.deepEqual(await native('/schedules?semester=2027-2028-1'),before)
  await fs.writeFile(path.join(report,'evidence.json'),JSON.stringify({passed:true,round,turns,errors,requests,restoredAfterReload:true,scheduleUnchanged:true,previewCancelled:true,freshSessionCandidates:true},null,2))
} catch(error) {
  if(page){await page.screenshot({path:path.join(report,'failure.png'),fullPage:true});await fs.writeFile(path.join(report,'failure.txt'),await page.locator('body').innerText())}
  throw error
} finally {await browser.close();await vite.close()}
