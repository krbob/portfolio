import { expect, test, type Page } from '@playwright/test'

/**
 * Layout audit – captures full-page screenshots of every major screen
 * at desktop (1440×900) and mobile (390×844) viewports.
 *
 * Prerequisites: the stack must be running with demo data already seeded
 * on a disposable instance.
 */

const OUTPUT = 'test-results/layout-audit'

const DESKTOP = { width: 1440, height: 900 }
const MOBILE = { width: 390, height: 844 }

// ── helpers ───────────────────────────────────────────────────────────

async function waitForContent(page: Page) {
  await expect(page.locator('main h1')).toBeVisible()
  // Polish UI uses "Ładowanie", English uses "Loading"
  await expect(page.getByText(/Loading|Ładowanie/)).toHaveCount(0, { timeout: 20_000 })
  await page.waitForTimeout(800)
}

async function snap(page: Page, name: string) {
  await expect(page.getByText(/Widok uległ awarii|This view has crashed/)).toHaveCount(0)
  await page.screenshot({ path: `${OUTPUT}/${name}.png`, fullPage: true, animations: 'disabled' })
}

// ── desktop screenshots ───────────────────────────────────────────────

test.describe('Desktop layout audit', () => {
  test.use({ viewport: DESKTOP, colorScheme: 'dark', deviceScaleFactor: 2 })

  test('Dashboard', async ({ page }) => {
    await page.goto('/')
    await waitForContent(page)
    await snap(page, 'desktop-01-dashboard')
  })

  test('Portfolio > Holdings', async ({ page }) => {
    await page.goto('/portfolio')
    await waitForContent(page)
    await snap(page, 'desktop-02-holdings')
  })

  test('Portfolio > Accounts', async ({ page }) => {
    await page.goto('/portfolio/accounts')
    await waitForContent(page)
    await snap(page, 'desktop-03-accounts')
  })

  test('Performance > Charts', async ({ page }) => {
    await page.goto('/performance')
    await waitForContent(page)
    await snap(page, 'desktop-04-performance-charts')
  })

  test('Performance > Returns', async ({ page }) => {
    await page.goto('/performance')
    await waitForContent(page)
    await page.getByRole('tab', { name: /zwrot|return/i }).click()
    await page.waitForTimeout(600)
    await snap(page, 'desktop-05-performance-returns')
  })

  test('Transactions', async ({ page }) => {
    await page.goto('/transactions')
    await waitForContent(page)
    await snap(page, 'desktop-06-transactions')
  })

  test('Strategy > Instruments', async ({ page }) => {
    await page.goto('/strategy/instruments')
    await waitForContent(page)
    await snap(page, 'desktop-07-strategy-instruments')
  })

  test('Strategy > Targets', async ({ page }) => {
    await page.goto('/strategy/targets')
    await waitForContent(page)
    await snap(page, 'desktop-08-strategy-targets')
  })

  test('Strategy > Benchmarks', async ({ page }) => {
    await page.goto('/strategy/benchmarks')
    await waitForContent(page)
    await snap(page, 'desktop-09-strategy-benchmarks')
  })

  test('Data > Import', async ({ page }) => {
    await page.goto('/data')
    await waitForContent(page)
    await snap(page, 'desktop-10-data-import')
  })

  test('Data > Transfer', async ({ page }) => {
    await page.goto('/data/transfer')
    await waitForContent(page)
    await snap(page, 'desktop-11-data-transfer')
  })

  test('Data > Backups', async ({ page }) => {
    await page.goto('/data/backups')
    await waitForContent(page)
    await snap(page, 'desktop-12-data-backups')
  })

  test('System > Diagnostics', async ({ page }) => {
    await page.goto('/system')
    await waitForContent(page)
    await snap(page, 'desktop-13-system-diagnostics')
  })

  test('System > Market Data', async ({ page }) => {
    await page.goto('/system/market-data')
    await waitForContent(page)
    await snap(page, 'desktop-14-system-market-data')
  })

  test('System > Audit', async ({ page }) => {
    await page.goto('/system/audit')
    await waitForContent(page)
    await snap(page, 'desktop-15-system-audit')
  })

  test('System > App', async ({ page }) => {
    await page.goto('/system/app')
    await waitForContent(page)
    await snap(page, 'desktop-16-system-app')
  })
})

// ── mobile screenshots ────────────────────────────────────────────────

test.describe('Mobile layout audit', () => {
  test.use({ viewport: MOBILE, colorScheme: 'dark', deviceScaleFactor: 2 })

  test('Dashboard', async ({ page }) => {
    await page.goto('/')
    await waitForContent(page)
    await snap(page, 'mobile-01-dashboard')
  })

  test('Portfolio > Holdings', async ({ page }) => {
    await page.goto('/portfolio')
    await waitForContent(page)
    await snap(page, 'mobile-02-holdings')
  })

  test('Portfolio > Accounts', async ({ page }) => {
    await page.goto('/portfolio/accounts')
    await waitForContent(page)
    await snap(page, 'mobile-03-accounts')
  })

  test('Performance > Charts', async ({ page }) => {
    await page.goto('/performance')
    await waitForContent(page)
    await snap(page, 'mobile-04-performance-charts')
  })

  test('Performance > Returns', async ({ page }) => {
    await page.goto('/performance')
    await waitForContent(page)
    await page.getByRole('tab', { name: /zwrot|return/i }).click()
    await page.waitForTimeout(600)
    await snap(page, 'mobile-05-performance-returns')
  })

  test('Transactions', async ({ page }) => {
    await page.goto('/transactions')
    await waitForContent(page)
    await snap(page, 'mobile-06-transactions')
  })

  test('Transactions > Composer (modal)', async ({ page }) => {
    await page.goto('/transactions')
    await waitForContent(page)
    await page.getByRole('button', { name: /^(dodaj transakcję|add transaction)$/i }).click()
    await expect(page.getByRole('dialog', { name: /^(nowa transakcja|new transaction)$/i })).toHaveCSS('opacity', '1')
    await snap(page, 'mobile-07-transactions-composer')
  })

  test('Strategy > Instruments', async ({ page }) => {
    await page.goto('/strategy/instruments')
    await waitForContent(page)
    await snap(page, 'mobile-08-strategy-instruments')
  })

  test('Strategy > Targets', async ({ page }) => {
    await page.goto('/strategy/targets')
    await waitForContent(page)
    await snap(page, 'mobile-09-strategy-targets')
  })

  test('Data > Import', async ({ page }) => {
    await page.goto('/data')
    await waitForContent(page)
    await snap(page, 'mobile-10-data-import')
  })

  test('Data > Backups', async ({ page }) => {
    await page.goto('/data/backups')
    await waitForContent(page)
    await snap(page, 'mobile-11-data-backups')
  })

  test('System > Diagnostics', async ({ page }) => {
    await page.goto('/system')
    await waitForContent(page)
    await snap(page, 'mobile-12-system-diagnostics')
  })

  test('System > App', async ({ page }) => {
    await page.goto('/system/app')
    await waitForContent(page)
    await snap(page, 'mobile-13-system-app')
  })

  test('Navigation drawer', async ({ page }) => {
    await page.goto('/')
    await waitForContent(page)
    await page.getByRole('button', { name: /^(otwórz nawigację|open navigation)$/i }).click()
    await expect(page.getByRole('dialog', { name: /^(nawigacja|navigation)$/i })).toHaveCSS('opacity', '1')
    await snap(page, 'mobile-11-navigation')
  })
})
