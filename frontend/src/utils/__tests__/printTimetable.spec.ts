import { afterEach, describe, expect, it, vi } from 'vitest'
import { printTimetable } from '../printTimetable'

function fakePrintWindow() {
  const doc = document.implementation.createHTMLDocument('print')
  Object.defineProperty(doc, 'fonts', { value: { ready: Promise.resolve() }, configurable: true })
  Object.defineProperty(doc, 'close', { value: vi.fn(), configurable: true })
  return { document: doc, focus: vi.fn(), print: vi.fn(), closed: false } as unknown as Window
}

function paper(name: string) {
  const element = document.createElement('div')
  element.className = 'paper'
  element.textContent = name
  return element
}

async function settlePrint() {
  await new Promise(resolve => window.setTimeout(resolve, 0))
}

afterEach(() => {
  vi.restoreAllMocks()
  document.body.innerHTML = ''
})

describe('timetable printing', () => {
  it('prints every supplied class paper in one job with page breaks between classes', async () => {
    const target = fakePrintWindow()
    vi.spyOn(window, 'open').mockReturnValue(target)
    const first = paper('甲班')
    const second = paper('乙班')
    document.body.append(first, second)

    printTimetable('全部班级', [first, second])
    await settlePrint()

    expect(target.print).toHaveBeenCalledTimes(1)
    const printed = target.document.querySelectorAll('.paper')
    expect(printed).toHaveLength(2)
    expect((printed[0] as HTMLElement).parentElement!.style.breakAfter).toBe('page')
    expect((printed[1] as HTMLElement).parentElement!.style.breakAfter).toBe('auto')
    expect(target.document.body.textContent).toContain('甲班')
    expect(target.document.body.textContent).toContain('乙班')
  })

  it('falls back to the visible scoped timetable instead of another paper on the page', async () => {
    const target = fakePrintWindow()
    vi.spyOn(window, 'open').mockReturnValue(target)
    const hidden = paper('批量隐藏')
    const host = document.createElement('div')
    host.className = 'scroll-container'
    const visible = paper('当前班级')
    host.append(visible)
    document.body.append(hidden, host)

    printTimetable('当前班级')
    await settlePrint()

    const printed = target.document.querySelectorAll('.paper')
    expect(printed).toHaveLength(1)
    expect(printed[0]?.textContent).toBe('当前班级')
  })

  it('rejects when no timetable has been rendered', () => {
    const open = vi.spyOn(window, 'open')
    expect(() => printTimetable('空课表')).toThrow('请先选择有课表的班级')
    expect(open).not.toHaveBeenCalled()
  })
})
