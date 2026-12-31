import process from 'node:process'
import { defineConfig, devices } from '@playwright/test'
import base from './playwright.config'

export default defineConfig({
  ...base,
  testMatch: ['agent-conversation.spec.ts', 'semesters.spec.ts', 'settings.spec.ts', 'incremental.spec.ts', 'theory-lab.spec.ts', 'schedule-drafts.spec.ts', 'draft-participation.spec.ts', 'schedule-exclusions.spec.ts', 'course-pool.spec.ts', 'course-scope-integrity.spec.ts', 'course-task-detail.spec.ts', 'course-delete.spec.ts', 'optimization-card.spec.ts'],
  reporter: 'list',
  workers: 1,
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], headless: true,
    channel: process.env.PLAYWRIGHT_CHROMIUM_CHANNEL, viewport: { width: 1440, height: 1000 } } }],
})
