import { inject, type InjectionKey, type Ref } from 'vue'

export interface AssistantFocus {
  semester: string
  className: string
  courseId?: number
  courseName?: string
  kind?: string
  day?: string
  startUnit?: number
  span?: number
}

export const assistantFocusKey: InjectionKey<{
  supported: Ref<boolean>
  focus: Ref<AssistantFocus | undefined>
  ask: (focus: AssistantFocus) => void
}> = Symbol('assistantFocus')

export function useWorkbenchAssistant() {
  return inject(assistantFocusKey, undefined)
}

export function focusLabel(focus: AssistantFocus) {
  const start = focus.startUnit
  const end = start && focus.span ? start + focus.span - 1 : start
  const time = focus.day && start ? focus.day + ' 第' + start + (end !== start ? '–' + end : '') + '节' : ''
  return [focus.className, focus.courseName, focus.kind, time].filter(Boolean).join(' · ')
}

export function focusForQuestion(focus: AssistantFocus, prompt: string, classes: string[], courseNames: string[] = []): AssistantFocus | undefined {
  const full = classes.filter(name => prompt.includes(name))
  const number = prompt.match(/(\d{2,})\s*班/u)?.[1]
  const names = full.length ? full : number ? classes.filter(name => name.endsWith(number) || name.endsWith(number + '班')) : []
  if (names.length === 1 && names[0] !== focus.className) return { semester: focus.semester, className: names[0]! }
  if (names.length > 1 || (number && !names.length)) return undefined
  if (focus.courseName && courseNames.some(name => name && prompt.includes(name) && !focus.courseName!.includes(name)))
    return { semester: focus.semester, className: focus.className }
  return focus
}
