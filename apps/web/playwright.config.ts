import { defineConfig } from '@playwright/test'

export default defineConfig({
  testDir: './e2e',
  timeout: 30_000,
  expect: {
    timeout: 10_000,
  },
  fullyParallel: true,
  forbidOnly: Boolean(process.env.CI),
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI ? 'dot' : 'list',
  use: {
    baseURL: process.env.PORTFOLIO_E2E_BASE_URL ?? 'http://127.0.0.1:24177',
    browserName: process.env.PORTFOLIO_E2E_WEBKIT === '1' ? 'webkit' : 'chromium',
    channel: process.env.PORTFOLIO_E2E_WEBKIT === '1' || process.env.CI || process.env.PORTFOLIO_E2E_BUNDLED === '1' ? undefined : 'chrome',
    headless: true,
    locale: 'pl-PL',
    trace: 'retain-on-failure',
  },
})
