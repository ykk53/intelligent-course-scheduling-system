import { defineConfig } from '@playwright/test'
import process from 'node:process'
import preferences from './playwright.teacher-preferences.config'

// Existing specs read this variable in test.use; keep the intended actual Edge channel explicit.
process.env.ICSS_E2E_BROWSER_CHANNEL = 'msedge'
export default defineConfig({
  ...preferences,
  use: { ...preferences.use, viewport: { width: 1440, height: 1100 } },
  testMatch: ['settings.spec.ts', 'theory-lab.spec.ts', 'course-task-detail.spec.ts', 'course-delete.spec.ts', 'course-pool.spec.ts', 'incremental.spec.ts'],
})
