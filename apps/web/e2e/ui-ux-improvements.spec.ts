import { expect, test } from '@playwright/test'

test.describe('UI/UX improvements', () => {
  test('dashboard renders with hover-enabled chart card', async ({ page }) => {
    await page.goto('/')
    await expect(page.getByRole('heading', { level: 1, name: 'Pulpit', exact: true })).toBeVisible()

    await expect(page.locator('.trend canvas').first()).toBeVisible()
    await page.getByRole('button', { name: 'MAX', exact: true }).click()
    await page.locator('.trend a[href*="performance"]').click()
    await expect(page).toHaveURL(/period=MAX/)
    await expect(page.getByRole('button', { name: 'MAX' })).toHaveAttribute('aria-pressed', 'true')
  })

  test('strategy screen shows tab navigation', async ({ page }) => {
    await page.goto('/strategy')
    await expect(page.getByRole('heading', { level: 1, name: 'Strategia portfela', exact: true })).toBeVisible()

    await expect(page.getByRole('tab', { name: 'Alokacja' })).toHaveAttribute('aria-selected', 'true')
    const instrumentsTab = page.getByRole('tab', { name: 'Instrumenty' })
    const targetsTab = page.getByRole('tab', { name: 'Cele alokacji' })
    const benchmarksTab = page.getByRole('tab', { name: 'Benchmarki' })
    await expect(instrumentsTab).toBeVisible()
    await expect(targetsTab).toBeVisible()
    await expect(benchmarksTab).toBeVisible()

    // Switch to targets tab
    await targetsTab.click()
    await expect(page).toHaveURL(/\/strategy\/targets$/)
  })

  test('portfolio screen with tab navigation works', async ({ page }) => {
    await page.goto('/portfolio')
    await expect(page.getByRole('heading', { level: 1, name: 'Portfel', exact: true })).toBeVisible()

    // Tab bar should be present with Holdings and Accounts tabs
    const holdingsTab = page.getByRole('tab', { name: 'Pozycje' })
    const accountsTab = page.getByRole('tab', { name: 'Konta' })
    await expect(holdingsTab).toBeVisible()
    await expect(accountsTab).toBeVisible()

    // Switch to accounts tab
    await accountsTab.click()
    await expect(page).toHaveURL(/\/portfolio\/accounts$/)
  })

  test('performance screen renders stat cards and tabs', async ({ page }) => {
    await page.goto('/performance')
    await expect(page.getByRole('heading', { level: 1, name: 'Wyniki', exact: true })).toBeVisible()

    // Tab bar with Charts and Returns tabs
    const chartsTab = page.getByRole('tab', { name: 'Wartość' })
    const returnsTab = page.getByRole('tab', { name: 'Zwroty' })
    await expect(chartsTab).toBeVisible()
    await expect(returnsTab).toBeVisible()

    // Switch tabs
    await returnsTab.click()
    await page.waitForTimeout(300)
    await chartsTab.click()
  })

  test('transactions screen renders', async ({ page }) => {
    await page.goto('/transactions')
    await expect(page.getByRole('heading', { level: 1, name: 'Transakcje', exact: true })).toBeVisible()
  })

  test('a single tap opens the mobile composer and Escape protects edits', async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 667 })
    await page.goto('/')
    await page.locator('.phone-tools button').first().click()
    const editor = page.getByRole('dialog')
    await expect(editor).toBeVisible()
    const amount = editor.getByLabel('Kwota brutto', { exact: true })
    await amount.fill('751,51')
    await page.setViewportSize({ width: 834, height: 1194 })
    await page.setViewportSize({ width: 390, height: 844 })
    page.once('dialog', prompt => prompt.dismiss())
    await page.keyboard.press('Escape')
    await expect(amount).toHaveValue('751,51')
    page.once('dialog', prompt => prompt.accept())
    await page.keyboard.press('Escape')
    await expect(editor).toBeHidden()
  })

  test('mobile navigation and app shortcuts remain available', async ({ page }) => {
    await page.setViewportSize({ width: 375, height: 812 })
    await page.goto('/')
    await page.getByRole('button', { name: 'Więcej' }).click()
    const drawer = page.getByRole('dialog')
    await expect(drawer.getByRole('link', { name: 'Strategia' })).toBeVisible()
    await drawer.getByRole('button', { name: 'Zamknij', exact: true }).click()
    await expect(drawer).toBeHidden()
    await expect(page.locator('.bottom-nav a')).toHaveCount(4)
  })
})
