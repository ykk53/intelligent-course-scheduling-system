export function openPrintWindow(title: string): Window {
  const target = window.open('', '_blank')
  if (!target) throw new Error('请允许浏览器打开课表打印窗口')
  target.document.title = title
  // Copy already loaded rules so a print window never waits on a dev-server stylesheet request.
  for (const sheet of document.styleSheets) {
    try {
      const style = target.document.createElement('style')
      style.textContent = [...sheet.cssRules].map(rule => rule.cssText).join('\n')
      target.document.head.appendChild(style)
    } catch {
      // Cross-origin styles cannot be read; preserve their link when present.
      if (sheet.ownerNode instanceof HTMLLinkElement) target.document.head.appendChild(sheet.ownerNode.cloneNode(true))
    }
  }
  const printStyle = target.document.createElement('style')
  printStyle.textContent = '@page { size: A4 landscape; margin: 10mm; } html,body { background:white!important; margin:0!important; padding:0!important; overflow:visible!important; } .paper { min-width:0!important; width:100%!important; padding:0!important; box-sizing:border-box; } .pdf-grid tr { break-inside:avoid; } * { print-color-adjust:exact; -webkit-print-color-adjust:exact; }'
  target.document.head.appendChild(printStyle)
  return target
}

export function printPapers(target: Window, papers: Element[]) {
  if (!papers.length) throw new Error('没有可导出的班级课表')
  // A4 landscape minus 10 mm margins. Leave a little rounding room for Chromium.
  const pages = papers.map((paper, index) => {
    const sheet = target.document.createElement('div')
    sheet.style.cssText = 'width:276mm;height:188mm;margin:auto;break-inside:avoid;display:flow-root'
    sheet.style.breakAfter = index < papers.length - 1 ? 'page' : 'auto'
    const clone = paper.cloneNode(true) as HTMLElement
    clone.style.margin = '0'
    sheet.appendChild(clone)
    target.document.body.appendChild(sheet)
    return { sheet, clone }
  })
  target.document.close()
  function fit() {
    // Zoom affects the print layout itself, so tables don't fragment before scaling.
    for (const { clone } of pages) clone.style.zoom = '1'
    for (let pass = 0; pass < 4; pass++) {
      const scales = pages.map(({ sheet, clone }) => {
        const box = clone.getBoundingClientRect()
        const ratio = Math.min((sheet.clientHeight - 4) / Math.max(1, box.height),
          (sheet.clientWidth - 2) / Math.max(1, box.width))
        return ratio < 1 ? Math.max(0.1, Number(clone.style.zoom) * ratio * 0.99) : null
      })
      if (scales.every(scale => scale === null)) break
      pages.forEach(({ clone }, i) => {
        if (scales[i] != null) clone.style.zoom = String(scales[i])
      })
    }
  }
  fit()
  target.onbeforeprint = fit
  void target.document.fonts.ready.then(() => {
    if (target.closed) return
    fit()
    if (!target.closed) { target.focus(); target.print() }
  })
}

// Use the rendered, selected timetable so printing cannot query a different semester.
// Pass explicit papers to print several class timetables in one PDF job.
export function printTimetable(title: string, papers?: Element[]) {
  const sources = (papers && papers.length
    ? papers
    : [document.querySelector('.scroll-container .paper') || document.querySelector('.paper')])
    .filter((element): element is Element => Boolean(element))
  if (!sources.length) throw new Error('请先选择有课表的班级')
  printPapers(openPrintWindow(title), sources)
}
