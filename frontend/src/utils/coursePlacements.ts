import type { Course, Placement } from '@/types/domain'

export function disjointPublicWeeks(left?: Course, right?: Course): boolean {
  if (!(left?.publicCourse || left?.taskScheduled) || !(right?.publicCourse || right?.taskScheduled) || !left.weeks || !right.weeks) return false
  function weeks(value: string) {
    const result = new Set<number>()
    for (const token of value.replace(/周/g, '').split(',')) {
      const match = /^(\d{1,2})(?:-(\d{1,2}))?$/.exec(token)
      if (!match) return null
      const first = Number(match[1]), last = Number(match[2] ?? match[1])
      if (first < 1 || last < first || last > 60) return null
      for (let i = first; i <= last; i++) result.add(i)
    }
    return result
  }
  const a = weeks(left.weeks), b = weeks(right.weeks)
  return !!a && !!b && [...a].every(week => !b.has(week))
}

export function courseClasses(course: Course): string[] {
  return [...new Set((course.classGroups?.length ? course.classGroups : course.classGroup.split(';'))
    .map(name => name.trim()).filter(Boolean))]
}

export function completeCoursePlacements(placements: Placement[], courses: Course[]): Placement[] {
  const excludedIds = new Set(courses.filter(course => course.weeklyScheduled === false).map(course => course.id))
  const result = placements.filter(item => !excludedIds.has(item.courseId)).map(item => ({ ...item }))
  let nextId = Math.max(0, ...result.map(item => item.id || 0)) + 1
  for (const course of courses) {
    if ((course.publicCourse || course.importedCourse) && (course.importPositionLocked ?? !!course.publicCourse)) {
      const day = ['周一', '周二', '周三', '周四', '周五'][(course.publicDay ?? 0) - 1]
      if (!day || !course.publicStartUnit || !course.lessonCount) throw new Error('锁定位置数据不完整，请重新加载')
      const group = result.filter(item => item.courseId === course.id)
      if (group.some(item => item.day !== day || item.startUnit !== course.publicStartUnit || item.span !== course.lessonCount)) {
        throw new Error('课程位置已锁定，请先解锁')
      }
      for (const className of courseClasses(course)) if (!group.some(item => item.className === className)) {
        result.push({ id: nextId++, courseId: course.id, className, day,
          startUnit: course.publicStartUnit, span: course.lessonCount, roomName: course.location })
      }
    }
    const group = result.filter(item => item.courseId === course.id)
    if ((course.importedCourse || course.publicCourse) && group.some(item => item.span !== course.lessonCount)) throw new Error('导入课程的节数须保持来源安排')
    const first = group[0]
    if (!first) continue
    if (group.some(item => item.day !== first.day || item.startUnit !== first.startUnit || item.span !== first.span)) {
      throw new Error(`课程“${course.name}”在不同班级的安排不一致，请移动课程统一时间后再保存`)
    }
    for (const className of courseClasses(course)) {
      if (!group.some(item => item.className === className)) {
        result.push({ id: nextId++, courseId: course.id, className,
          day: first.day, startUnit: first.startUnit, span: first.span })
      }
    }
  }
  return result
}
