export interface Semester {
  id: number
  code: string
  name: string
  startDate: string
  endDate: string
  needsSchedule: boolean
  hidden: boolean
  hasSavedSchedule: boolean
}
export interface SemesterSettings {
  version: number
  currentSemesterCode: string | null
  semesters: Semester[]
}
export interface CreateSemester {
  startYear: number
  endYear: number
  term: number
}
