import { defineConfig } from '@playwright/test'
import base from './playwright.config'

export default defineConfig({
  ...base,
  projects: [{ name: 'edge', use: { channel: 'msedge', headless: true } }],
  workers: 1,
})
