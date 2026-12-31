import { defineConfig, devices } from '@playwright/test'
import base from './playwright.config'
export default defineConfig({ ...base,
  testMatch: ['incremental.spec.ts', 'settings.spec.ts', 'theory-lab.spec.ts', 'schedule-drafts.spec.ts', 'draft-participation.spec.ts', 'course-delete.spec.ts', 'teacher-preferences.spec.ts'],
  reporter: 'list', workers: 1,
  projects: [{ name: 'edge', use: { ...devices['Desktop Chrome'], channel: 'msedge', headless: true, viewport: { width: 1440, height: 1000 } } }] })
