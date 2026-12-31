import process from 'node:process'
import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  testMatch: 'settings.live.spec.ts',
  timeout: 45000,
  workers: 1,
  retries: 0,
  reporter: 'list',
  outputDir: 'test-results/live-settings',
  use: {
    baseURL: 'http://127.0.0.1:5173',
    trace: 'off',
    screenshot: 'off',
    video: 'off',
  },
  projects: [{ name: 'chromium', use: { ...devices['Desktop Chrome'], headless: true,
    channel: process.env.PLAYWRIGHT_CHROMIUM_CHANNEL || 'msedge', viewport: { width: 1440, height: 1000 } } }],
})
