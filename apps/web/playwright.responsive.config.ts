import { defineConfig } from '@playwright/test'
import shared from './playwright.config'

// Keep this suite independent of the stack URL and developer API proxy.
const baseURL = 'http://127.0.0.1:24674'

export default defineConfig({
  ...shared,
  testMatch: [
    'portfolio-visual.spec.ts',
    'dashboard-visual-regressions.spec.ts',
    'performance-visual-regressions.spec.ts',
    'offline-navigation.spec.ts',
  ],
  workers: 2,
  use: { ...shared.use, baseURL, channel: undefined, timezoneId: 'Europe/Warsaw' },
  projects: [
    { name: 'chromium', use: { browserName: 'chromium', channel: shared.use?.channel } },
    { name: 'webkit', use: { browserName: 'webkit' } },
  ],
  webServer: {
    command: 'npm run preview -- --config e2e/preview.config.ts --host 127.0.0.1 --port 24674 --strictPort',
    url: baseURL,
    reuseExistingServer: false,
  },
})
