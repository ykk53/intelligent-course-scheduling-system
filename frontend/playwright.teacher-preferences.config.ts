import { defineConfig } from '@playwright/test'
import base from './playwright.config'

export default defineConfig({
  ...base,
  testMatch: 'teacher-preferences.spec.ts',
  workers: 1,
  retries: 0,
  use: { ...base.use, headless: true, channel: 'msedge', screenshot: 'only-on-failure' },
  projects: [{ name: 'msedge' }],
})
