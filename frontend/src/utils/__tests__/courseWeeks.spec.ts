import { describe, expect, it } from 'vitest'
import { getCourseWeekInfo } from '../courseWeeks'

describe('course card teaching weeks', () => {
  it.each([
    ['1-16周', 16, false],
    ['2-17周', 16, false],
    ['1-17周', 17, false],
    ['9-12周', 4, true],
    ['13-16周', 4, true],
    ['1-15周(单)', 8, true],
    ['2-16周（双）', 8, true],
    ['2-17周(单周)', 8, true],
    ['1,3,5周', 3, true],
    ['1-8周,10-17周', 16, false],
    ['1-8周,5-12周', 12, true],
    ['1-16周(单),1-16周(双)', 16, false],
    ['1-15周(单),3-9周(单)', 8, true],
    ['16周', 1, true],
    ['１－１６周（单）', 8, true],
    ['5至12周', 8, true],
    ['1～8周；9—16周', 16, false],
    ['1-2147483647周', 2147483647, false],
  ])('counts %s by actual unique weeks', (weeks, weekCount, isPartial) => {
    expect(getCourseWeekInfo(weeks)).toMatchObject({ weekCount, isPartial })
  })

  it.each([undefined, '', '  '])('uses the import default for missing weeks %j', weeks => {
    expect(getCourseWeekInfo(weeks)).toEqual({ label: '1-16周', weekCount: 16, isPartial: false })
  })

  it.each([
    ['1-16', '1-16周'],
    ['9-12周', '9-12周'],
    ['1-15周(单)', '1-15周（单）'],
    ['２－１６（双周）', '2-16周（双）'],
    ['1-8,10-17', '1-8周，10-17周'],
  ])('displays explicit weeks and parity for %s', (weeks, label) => {
    expect(getCourseWeekInfo(weeks).label).toBe(label)
  })

  it.each(['0-16周', '16-1周', '1-16周单周', '1,', '2周(单)', '1-99999999999999999999', '未知周次'])('does not invent a count for invalid legacy text %s', weeks => {
    expect(getCourseWeekInfo(weeks)).toMatchObject({ weekCount: null, isPartial: false })
  })
})
