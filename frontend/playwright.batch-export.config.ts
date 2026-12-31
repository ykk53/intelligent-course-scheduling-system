import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  testMatch: ['batch-export.spec.ts'],
  timeout: 45000,
  workers: 1,
  retries: 0,
  reporter: 'list',
  outputDir: 'test-results/batch-export',
  use: { baseURL: 'http://127.0.0.1:5191', trace: 'retain-on-failure', screenshot: 'only-on-failure' },
  projects: [{ name: 'edge', use: { ...devices['Desktop Chrome'], channel: 'msedge', headless: true, viewport: { width: 1600, height: 1000 } } }],
  webServer: { command: 'node node_modules/vite/bin/vite.js --host 127.0.0.1 --port 5191 --strictPort', port: 5191, reuseExistingServer: false },
})
