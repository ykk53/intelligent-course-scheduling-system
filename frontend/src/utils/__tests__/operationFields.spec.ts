import { describe, expect, it } from 'vitest'
import { csvCell, display, items, suggestedFields, formFields } from '../operationFields'

describe('operation review', () => {
  it('keeps false selections and ignores cleared controls', () => {
    expect(formFields({ id: undefined, role: null, name: '  ', enabled: 'false' })).toEqual({
      enabled: 'false',
    })
  })
  it('matches explicit choices and surfaces unsupported choices for review', () => {
    expect(
      suggestedFields({ id: '72', enabled: '停用', role: '管理员' }, ['id', 'enabled']),
    ).toEqual({
      fields: { id: '72', enabled: 'false' },
      unresolved: [],
    })
    expect(suggestedFields({ locked: '不确定' }, ['locked'])).toEqual({
      fields: {},
      unresolved: ['位置锁定'],
    })
  })
  it('escapes spreadsheet formulas and quotes', () => {
    expect(csvCell('  =1+2')).toBe('"\'  =1+2"')
    expect(csvCell('测试"甲')).toBe('"测试""甲"')
    expect(csvCell('@SUM')).toBe('"\'@SUM"')
  })
  it('preserves false and zero while omitting internal versions', () => {
    expect(items({ version: 4, enabled: false, period: 0 })).toEqual([
      ['enabled', false],
      ['period', 0],
    ])
    expect(display(false)).toBe('否')
    expect(display(0)).toBe('0')
  })
})
