export interface LoginPayload {
  username: string
  password: string
}

export interface LoginResult {
  accessToken: string
  refreshToken?: string
  username: string
}

export interface Course {
  publicCourse?: boolean
  importedCourse?: boolean
  taskScheduled?: boolean
  importPositionLocked?: boolean
  taskTimeText?: string
  taskHourType?: string
  publicDay?: number
  publicStartUnit?: number
  id: number
  semesterCode?: string
  semesterName?: string
  courseCode?: string
  name: string
  teacher: string
  classGroup: string
  classGroups?: string[]
  duration: number
  weeks?: string
  lessonCount?: number
  campus?: '下沙' | '仓前' | null
  location?: string
  weeklyScheduled?: boolean
  teachingClass?: string
  experimental?: boolean
}

export interface Placement {
  id: number
  courseId: number
  className: string
  day: string
  startUnit: number
  span: number
  roomName?: string
}
