import { chromium, expect } from '@playwright/test'
import assert from 'node:assert/strict'
import fs from 'node:fs/promises'
import path from 'node:path'

const base=process.env.ICSS_EVAL_BASE_URL, token=process.env.ICSS_EVAL_TOKEN, report=process.env.ICSS_AGENT_REPORT
assert(base && token && report && new URL(base).port !== '8080', 'write acceptance must target the isolated backend')
const browser=await chromium.launch({channel:'msedge',headless:true})
const page=await browser.newPage({viewport:{width:1440,height:1000}})
const errors=[], scenarios=[]
page.on('pageerror',error=>errors.push(error.message))
await page.addInitScript(accessToken=>{localStorage.setItem('icss_access_token',accessToken);localStorage.setItem('schedule-semester-selection','2038-2039-1')},token)
await page.route('**/api/**',async route=>{
  const request=route.request(),url=new URL(request.url())
  if(!url.pathname.startsWith('/api/')){await route.continue();return}
  const response=await route.fetch({url:base+url.pathname+url.search,headers:{...request.headers(),authorization:`Bearer ${token}`}})
  await route.fulfill({response})
})
const ask=async prompt=>{
  const send=page.locator('.assistant-footer').getByRole('button',{name:'发送',exact:true})
  await expect(send).toBeEnabled({timeout:15000})
  await page.locator('.assistant-footer textarea').fill(prompt)
  const waiting=page.waitForResponse(response=>new URL(response.url()).pathname==='/api/agent/chat',{timeout:80000})
  await send.click();const body=await(await waiting).json();assert.equal(body.code,0,JSON.stringify(body))
  await expect(send).toBeEnabled({timeout:15000});return body.data
}
try {
  await page.goto('http://127.0.0.1:5173/import')
  await expect(page.getByRole('button',{name:'新建会话',exact:true})).toBeEnabled({timeout:20000})
  await page.locator('.sidebar-toggle-edge').click()
  const blocked=await ask(process.env.ICSS_EVAL_CONFLICT_PROMPT)
  assert.equal(blocked.stateUpdate.task.workflow.stage,'awaiting_alternative')
  assert(blocked.stateUpdate.task.workflow.alternatives.length>0)
  scenarios.push('actual conflict and backend alternatives')
  const selected=await ask('用第1个方案');assert(selected.pendingAction?.actionId)
  scenarios.push('selection creates server-owned preview without executing')
  await page.reload()
  await expect(page.getByRole('button',{name:'新建会话',exact:true})).toBeEnabled({timeout:20000})
  const confirm=page.locator('.assistant-confirm').getByRole('button',{name:'确认执行',exact:true})
  await expect(confirm).toBeEnabled({timeout:15000});scenarios.push('refresh restores pending preview')
  const confirmation=page.waitForResponse(response=>new URL(response.url()).pathname==='/api/agent/actions/confirm',{timeout:45000})
  await confirm.click();const confirmedResponse=await confirmation;const command=confirmedResponse.request().postDataJSON()
  assert.deepEqual(Object.keys(command).sort(),['actionId','semesterCode','sessionId'])
  const confirmed=await confirmedResponse.json();assert.equal(confirmed.code,0,JSON.stringify(confirmed))
  assert.equal(confirmed.data.verification.status,'verified');assert(confirmed.data.answer.includes('已复核'))
  await expect(page.locator('.action-state').filter({hasText:'已执行'})).toHaveCount(1)
  scenarios.push('human confirmation writes once and returns verified backend facts')
  const queried=await ask('验收教师老师这学期有哪些课');assert(queried.answer.includes('验收算法'))
  const proof=confirmed.data.verification
  const published=await(await fetch(base+'/api/schedules/plan?semester=2038-2039-1',{headers:{Authorization:`Bearer ${token}`}})).json()
  assert.equal(published.code,0)
  assert(published.data.placements.some(item=>item.courseName==='验收算法' && item.dayOfWeek===proof.day && item.startUnit===proof.period))
  scenarios.push('subsequent real query and published view reflect the confirmed target')
  assert.deepEqual(errors,[])
  await page.screenshot({path:path.join(report,'workflow-browser.png'),fullPage:true})
  await fs.writeFile(path.join(report,'workflow-browser-results.json'),JSON.stringify({passed:true,scenarios,pageErrors:errors,isolatedBackend:true,verification:proof},null,2))
  console.log(`${scenarios.length} real workflow browser scenarios passed against the disposable backend`)
}catch(error){
  await page.screenshot({path:path.join(report,'workflow-browser-failure.png'),fullPage:true})
  await fs.writeFile(path.join(report,'workflow-browser-failure.json'),JSON.stringify({error:String(error),scenarios,pageErrors:errors},null,2));throw error
}finally{await browser.close()}
