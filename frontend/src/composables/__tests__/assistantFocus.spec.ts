import { describe, expect, it } from 'vitest'
import { focusForQuestion, focusLabel } from '../assistantFocus'

const focus = { semester:'2040-2041-1', className:'计算机（师范）241', courseId:12, courseName:'现代教育技术',
  kind:'实验/实践', day:'周五', startUnit:10, span:2 }
const classes=[focus.className,'计算机（师范）242']

describe('课表引用', () => {
  it('keeps the exact selected block for a contextual question', () => {
    expect(focusForQuestion(focus,'这门能挪到白天吗？',classes)).toEqual(focus)
    expect(focusLabel(focus)).toContain('周五 第10–11节')
  })
  it('honors a new class and a new course in the question', () => {
    expect(focusForQuestion(focus,'我想看242班',classes)).toEqual({semester:focus.semester,className:classes[1]})
    expect(focusForQuestion(focus,'再查网络工程',classes,['网络工程'])).toEqual({semester:focus.semester,className:classes[0]})
  })
  it('leaves ambiguous or unknown classes for clarification', () => {
    expect(focusForQuestion(focus,'看242班',[...classes,'数学242'])).toBeUndefined()
    expect(focusForQuestion(focus,'看999班',classes)).toBeUndefined()
  })
})
