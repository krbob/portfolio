import { expect, test } from '@playwright/test'

test.use({ serviceWorkers: 'block' })

test('consumes a transient locale and exposes a keyboard-reachable Stock Analyst handoff', async ({ page, browserName }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route('**/api/v1/auth/session', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({ authEnabled: false, authenticated: true, mode: 'DISABLED' }),
    })
  })
  await page.route('**/api/v1/meta', async (route) => {
    await route.fulfill({
      status: 200,
      contentType: 'application/json',
      body: JSON.stringify({
        name: 'Portfolio',
        stage: 'dev',
        version: '3.5.0',
        persistenceMode: 'SQLITE',
        auth: { enabled: false, mode: 'DISABLED' },
        stack: {
          web: 'React 19 + TypeScript + Vite',
          api: 'Kotlin 2.3 + Ktor 3',
          database: 'SQLite',
        },
        capabilities: [],
        stockAnalystUiUrl: 'https://stocks.example/app?tenant=personal',
      }),
    })
  })

  await page.goto('/?view=overview&uiTheme=dark&uiLocale=en-gb')

  await expect.poll(() => page.evaluate(() => window.location.search)).toBe('?view=overview')
  await expect.poll(() => page.evaluate(() => window.localStorage.getItem('portfolio:ui-theme'))).toBe('dark')
  await expect.poll(() => page.evaluate(() => window.localStorage.getItem('portfolio:ui-locale'))).toBeNull()
  await expect.poll(() => page.evaluate(() => document.documentElement.lang)).toBe('en')

  await page.getByRole('button', { name: 'More' }).press('Enter')
  const switcher = page.getByRole('dialog').getByRole('link', { name: /stock analyst/i })
  await expect(switcher).toBeVisible()
  await expect(switcher).toHaveAttribute(
    'href',
    'https://stocks.example/app?tenant=personal&uiTheme=dark&uiLocale=en-GB',
  )
  await expect(switcher).not.toHaveAttribute('target', /.+/)

  await expect(page.getByRole('dialog').getByRole('button', { name: 'Close', exact: true })).toBeFocused()
  // WebKit on macOS uses Option+Tab to include links in keyboard navigation.
  await page.keyboard.press(browserName === 'webkit' && process.platform === 'darwin' ? 'Alt+Tab' : 'Tab')
  await expect(switcher).toBeFocused()
  await expect.poll(() => switcher.evaluate((element) => getComputedStyle(element).boxShadow)).not.toBe('none')
  await expect.poll(() => page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)

  await page.reload()
  await page.getByRole('button', { name: 'Więcej' }).click()
  await expect.poll(() => page.evaluate(() => document.documentElement.lang)).toBe('pl')
  await expect(switcher).toHaveAttribute(
    'href',
    'https://stocks.example/app?tenant=personal&uiTheme=dark&uiLocale=pl-PL',
  )
})

test('migrates a legacy saved English locale back to the Polish browser locale', async ({ page }) => {
  await page.addInitScript(() => {
    window.localStorage.setItem('portfolio:ui-locale', 'en-GB')
  })

  await page.goto('/')

  await expect.poll(() => page.evaluate(() => window.localStorage.getItem('portfolio:ui-locale'))).toBeNull()
  await expect.poll(() => page.evaluate(() => document.documentElement.lang)).toBe('pl')
})
