import AxeBuilder from '@axe-core/playwright'
import { expect, test } from '@playwright/test'

const wcagTags = ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa', 'wcag22aa']

const keyViews = [
  { name: 'dashboard', path: '/' },
  { name: 'portfolio accounts', path: '/portfolio/accounts' },
  { name: 'performance', path: '/performance' },
  { name: 'transactions', path: '/transactions' },
  { name: 'portfolio/holdings', path: '/portfolio/holdings' },
  { name: 'setup', path: '/setup' },
  { name: 'strategy', path: '/strategy' },
  { name: 'strategy/targets', path: '/strategy/targets' },
  { name: 'strategy/withdrawals', path: '/strategy/withdrawals' },
  { name: 'strategy/benchmarks', path: '/strategy/benchmarks' },
  { name: 'strategy/instruments', path: '/strategy/instruments' },
  { name: 'data/import', path: '/data/import' },
  { name: 'data/transfer', path: '/data/transfer' },
  { name: 'data/backups', path: '/data/backups' },
  { name: 'system/market-data', path: '/system/market-data' },
  { name: 'system/app', path: '/system/app' },
  { name: 'system/notifications', path: '/system/notifications' },
  { name: 'system/audit', path: '/system/audit' },
  { name: 'performance?tab=returns', path: '/performance?tab=returns' },
  { name: 'performance?tab=benchmarks', path: '/performance?tab=benchmarks' },
  { name: 'performance?tab=allocation', path: '/performance?tab=allocation' },
  { name: 'system diagnostics', path: '/system' },
]

function formatViolations(violations: Awaited<ReturnType<AxeBuilder['analyze']>>['violations']) {
  return violations.map((violation) => ({
    id: violation.id,
    impact: violation.impact,
    help: violation.help,
    nodes: violation.nodes.map((node) => ({
      target: node.target,
      failureSummary: node.failureSummary,
    })),
  }))
}

test.describe('WCAG A/AA accessibility', () => {
  for (const view of keyViews) {
    test(`${view.name} has no automated WCAG A/AA violations`, async ({ page }) => {
      await page.goto(view.path)
      await expect(page.locator('main')).toBeVisible()
      await expect(page.getByText(/Loading|Ładowanie/)).toHaveCount(0, { timeout: 20_000 })

      await expect(page.locator('main h1')).toBeVisible()
      await expect(page.getByText('Widok uległ awarii')).toHaveCount(0)
      const results = await new AxeBuilder({ page }).withTags(wcagTags).analyze()

      expect(formatViolations(results.violations)).toEqual([])
    })
  }
})

const openPanels = [
  ['navigation', '/', '.bottom-nav button'],
  ['data freshness', '/', '.freshness'],
  ['account editor', '/portfolio/accounts', 'button:has-text("Dodaj konto")'],
  ['instrument editor', '/strategy/instruments', 'button:has-text("Dodaj instrument")'],
  ['holding details', '/portfolio/holdings', '.investor-table tbody tr'],
  ['holding filters', '/portfolio/holdings', '.filter-toggle button'],
  ['new transaction', '/transactions', '.phone-tools .quick-add'],
  ['expanded transaction editor', '/transactions', '.journal-list tbody tr'],
  ['transaction removal', '/transactions', '.journal-list tbody tr'],
  ['transaction details', '/transactions', '.journal-list tbody tr'],
  ['transaction filters', '/transactions', '.filter-toggle button'],
  ['restore options', '/data/backups', 'button:has-text("Przywróć kopię")'],
  ['CSV editor', '/data/import', 'button:has-text("Profile importu")'],
]

for (const [name, path, selector] of openPanels) {
  test('WCAG A/AA mobile ' + name, async ({ page }) => {
    await page.setViewportSize({ width: 390, height: 844 })
    await page.goto(path)
    await page.locator(selector).first().click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toBeVisible()
    if (name === 'expanded transaction editor') {
      await dialog.getByRole('button', { name: 'Edytuj transakcję', exact: true }).click()
      const details = dialog.locator('details')
      if (!(await details.evaluate(element => element.hasAttribute('open')))) await details.locator('summary').click()
      await expect(dialog.getByLabel('Notatki', { exact: true })).toBeVisible()
    }
    if (name === 'transaction removal') {
      await dialog.getByRole('button', { name: 'Usuń', exact: true }).click()
      await expect(dialog.getByRole('button', { name: 'Usuń transakcję', exact: true })).toBeVisible()
    }
    await expect(dialog).toHaveCSS('opacity', '1')
    await expect.poll(() => dialog.evaluate(element => element.scrollWidth - element.clientWidth)).toBeLessThanOrEqual(1)
    const result = await new AxeBuilder({ page }).withTags(wcagTags).analyze()
    expect(formatViolations(result.violations)).toEqual([])
  })
}
