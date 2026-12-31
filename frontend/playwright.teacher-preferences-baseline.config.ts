import { defineConfig } from '@playwright/test'
import regression from './playwright.teacher-preferences-regression.config'

export default defineConfig({
  ...regression,
  use: { ...regression.use, baseURL: 'http://127.0.0.1:5181' },
  webServer: { command: 'npx vite --config vite.teacher-preferences-baseline.config.ts', port: 5181, reuseExistingServer: false },
})
