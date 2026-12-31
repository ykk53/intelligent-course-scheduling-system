import { defineConfig, devices } from '@playwright/test'

export default defineConfig({
  testDir: './e2e', timeout: 40000, workers: 1,
  reporter: [['list']],
  outputDir: '../local-acceptance/solve-time-20261124/browser-tests',
  use: { ...devices['Desktop Edge'], channel: 'msedge', headless: true,
    baseURL: 'http://127.0.0.1:5196', trace: 'retain-on-failure' },
  webServer: { command: 'node node_modules/vite/bin/vite.js preview --outDir dist-solve-time --host 127.0.0.1 --port 5196 --strictPort',
    url: 'http://127.0.0.1:5196', reuseExistingServer: false },
})
