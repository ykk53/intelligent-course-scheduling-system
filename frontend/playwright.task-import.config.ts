import { defineConfig, devices } from '@playwright/test'
import base from './playwright.config'

export default defineConfig({
  ...base,
  testMatch: ['course-import-compatibility.spec.ts', 'theory-lab.spec.ts', 'schedule-exclusions.spec.ts'],
  reporter: 'line',
  workers: 1,
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], channel: 'msedge', headless: true,
    viewport: { width: 1440, height: 1100 } } }],
})
