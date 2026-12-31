import { describe, expect, it } from 'vitest'
import { parseClassGroup, sortClassGroups } from '../classGroupOrder'

describe('class group ordering', () => {
  it('groups by major and ascends grade then class number inside a major', () => {
    expect(sortClassGroups(['电子261', '电子252', '电子241', '电子251', '金融261', '地信242', '地信241']))
      .toEqual(['地信241', '地信242', '电子241', '电子251', '电子252', '电子261', '金融261'])
  })
  it('treats a parenthesised program as its own major after the base major', () => {
    expect(sortClassGroups(['地信（中外合作）241', '地信251', '地信241']))
      .toEqual(['地信241', '地信251', '地信（中外合作）241'])
  })
  it('reads a four-digit enrollment year from a five-digit suffix', () => {
    expect(parseClassGroup('计算机留学生20231')).toEqual({ major: '计算机留学生', grade: 2023, sequence: 1 })
    expect(sortClassGroups(['计算机留学生20241', '计算机留学生20231']))
      .toEqual(['计算机留学生20231', '计算机留学生20241'])
  })
  it('places names without a numeric suffix last and leaves the input untouched', () => {
    const names = ['无', '电子241']
    expect(sortClassGroups(names)).toEqual(['电子241', '无'])
    expect(names).toEqual(['无', '电子241'])
  })
})
