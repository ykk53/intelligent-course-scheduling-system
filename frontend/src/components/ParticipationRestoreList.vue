<script setup lang="ts">
import type { ScheduleExclusionCourse } from '@/api/services/schedule.service'
defineProps<{ courses: ScheduleExclusionCourse[] }>()
</script>

<template>
  <div class="participation-restore-list">
    <p>当前方案包含以下“不参与排课”的课程。是否将这些课程移出不参与排课名单，并继续保存？</p>
    <el-table :data="courses" max-height="320" size="small" row-key="courseId">
      <el-table-column prop="courseName" label="课程名称" min-width="150" />
      <el-table-column prop="courseCode" label="课程代码" min-width="100" />
      <el-table-column label="教学班／班级" min-width="130">
        <template #default="{ row }">{{ row.teachingClass || row.classGroup || '未提供' }}</template>
      </el-table-column>
      <el-table-column prop="teacher" label="教师" min-width="80" />
    </el-table>
    <p>共 {{ courses.length }} 门课程；确认后将同时保存参与设置。</p>
  </div>
</template>

<style scoped>
.participation-restore-list { color: var(--app-text-main); }
.participation-restore-list p { margin: 0 0 12px; line-height: 1.7; }
.participation-restore-list p:last-child { margin: 12px 0 0; color: var(--app-text-secondary); }
</style>
