import assert from 'node:assert/strict'
import { chromium } from '@playwright/test'
const browser = await chromium.launch({channel:'msedge',headless:true})
const page = await browser.newPage()
page.on('pageerror', e => console.log('error', e.message))
await page.goto('http://127.0.0.1:5173/login')
const popupReady = page.waitForEvent('popup')
await page.evaluate(async () => {
  const paper = document.createElement('div');paper.className='paper';paper.textContent='Print diagnostic';document.body.append(paper)
  const open = window.open.bind(window)
  window.open = (...args) => {
    const popup = open(...args)
    popup.print = () => {popup.document.documentElement.dataset.printed='true'}
    return popup
  }
  const {printTimetable}=await import('/src/utils/printTimetable.ts')
  printTimetable('diagnostic')
})
const popup=await popupReady
await page.waitForTimeout(1500)
const result = await popup.evaluate(()=>({state:document.readyState,fonts:document.fonts.status,printed:document.documentElement.dataset.printed,print:String(window.print),links:[...document.querySelectorAll('link')].map(n=>({href:n.href,sheet:!!n.sheet})),text:document.body.textContent}))
assert.equal(result.printed, 'true')
assert.equal(result.text, 'Print diagnostic')
console.log(JSON.stringify({ passed: true, printInvoked: true }))
await browser.close()
