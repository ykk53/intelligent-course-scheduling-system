import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  testMatch: ['public-display.spec.ts', 'settings.spec.ts', 'theory-lab.spec.ts'],
  timeout: 45000,
  workers: 1,
  retries: 0,
  reporter: 'list',
  outputDir: process.env.PUBLIC_DISPLAY_OUTPUT || 'test-results/public-display',
  use: { baseURL: 'http://127.0.0.1:5189', trace: 'retain-on-failure', screenshot: 'only-on-failure' },
  projects: [{ name: 'edge', use: { ...devices['Desktop Chrome'], channel: 'msedge', headless: true, viewport: { width: 1600, height: 1000 } } }],
  webServer: { command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 5189 --strictPort', port: 5189, reuseExistingServer: false },
})
