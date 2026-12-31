import { describe, expect, it } from 'vitest'
import { isTaskFlow, needsTrial } from '../taskFlow'
describe('组合任务分派', () => {
  it.each([
    '先查询待排任务，再查询已排任务',
    '查制度：实验室',
    '分别按教师、班级汇总待排的教学任务',
  ])('只读 %s', (text) => {
    expect(isTaskFlow(text)).toBe(true)
    expect(needsTrial(text)).toBe(false)
  })
  it.each([
    '先新增教师甲，再查询已排任务',
    '先查制度：实验室，再检查缺教师的任务，最后若无异常则试排',
    '先导入教学任务，再导入公共课',
  ])('需确认 %s', (text) => expect(needsTrial(text)).toBe(true))
  it.each(['试排，周三下午禁排；周五禁排', '查询待排任务', '新增教师甲', '暂停'])(
    '保留原入口 %s',
    (text) => expect(isTaskFlow(text)).toBe(false),
  )
})
