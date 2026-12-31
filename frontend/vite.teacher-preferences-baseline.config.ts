import { execFileSync } from 'node:child_process'
import { fileURLToPath } from 'node:url'
import { defineConfig } from 'vite'
import base from './vite.config'

// Serve the task's clean HEAD baseline without overwriting any workspace or running files.
const originals = new Map(['src/views/ScheduleWorkbench.vue', 'src/stores/scheduleStore.js',
  'src/stores/scheduleStore.d.ts', 'src/types/domain.ts', 'src/api/services/teacher.service.ts'].map(relative => [
  fileURLToPath(new URL(`./${relative}`, import.meta.url)).replaceAll('\\', '/'),
  execFileSync('git', ['show', `HEAD:${relative}`], { encoding: 'utf8', windowsHide: true }),
]))
export default defineConfig({
  ...base,
  plugins: [{ name: 'accepted-head-baseline', enforce: 'pre', load(id) { return originals.get(id.replaceAll('\\', '/')) } }, ...(base.plugins || [])],
  server: { ...base.server, host: '127.0.0.1', port: 5181, strictPort: true },
})
