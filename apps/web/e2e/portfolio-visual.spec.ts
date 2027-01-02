import { expect, test, type Page } from '@playwright/test'

// Deterministic UI fixtures. No API requests reach the server, including on the documentation run.
const asOf = '2026-12-18'
const accounts = ['Global brokerage', 'Bond register', 'Savings'].map((name, i) => ({
  id: 'a' + i, name, institution: name, baseCurrency: 'PLN', type: ['BROKERAGE', 'BOND_REGISTER', 'CASH'][i],
}))
const holdings = [
  ['VWRA', 'EQUITIES', 0, '324.1250625', '184000.00', '203450.14', '19450.14'],
  ['EDO1235', 'BONDS', 1, '1480', '148000.00', '158200.00', '10200.00'],
  ['EDO1134', 'BONDS', 1, '1275', '127500.00', '145800.00', '18300.00'],
  ['EIMI', 'EQUITIES', 0, '80', '8300.00', '7500.00', '-800.00'],
] as const
const positions = holdings.map(([name, assetClass, index, quantity, book, current, gain], i) => ({
  accountId: accounts[index].id, accountName: accounts[index].name, instrumentId: 'i' + i, instrumentName: name,
  quantity, bookValuePln: book, currentValuePln: current, unrealizedGainPln: gain, assetClass, valuedAt: asOf,
  kind: index ? 'BOND_EDO' : 'ETF', currency: index ? 'PLN' : 'USD', valuationStatus: 'VALUED', transactionCount: 6,
}))
const entries = [
  ['BUY', 0, 0, '2400'], ['DEPOSIT', 0, null, '5000'], ['BUY', 1, 1, '10000'], ['INTEREST', 2, null, '320'],
  ['DEPOSIT', 1, null, '10000'], ['BUY', 0, 3, '1500'], ['BUY', 0, 0, '11900'], ['DEPOSIT', 2, null, '6000'],
  ['BUY', 1, 1, '16000'], ['DEPOSIT', 1, null, '16000'], ['FEE', 0, null, '24'], ['BUY', 0, 0, '5100'],
] as const
const transactions = entries.map(([type, account, instrument, amount], i) => ({
  id: 'tx-' + i, accountId: 'a' + account, type, tradeDate: '2026-12-' + String(18 - i).padStart(2, '0'),
  instrumentId: instrument == null ? null : 'i' + instrument, grossAmount: amount, currency: 'PLN',
  feeAmount: '0', taxAmount: '0', notes: '', createdAt: asOf + 'T09:00:00Z',
}))
const buckets = [
  ['EQUITIES', '31.95', '32', '-0.05'], ['BONDS', '46.04', '46', '0.04'], ['CASH', '22.01', '22', '0.01'],
].map(([assetClass, currentWeightPct, targetWeightPct, driftPctPoints]) => ({
  assetClass, currentWeightPct, targetWeightPct, driftPctPoints, withinTolerance: true, gapValuePln: '0',
}))
// Fixed seed keeps the chart identical across browsers and reruns.
function history() {
  let seed = 127
  let noise = 0
  return Array.from({ length: 731 }, (_, i) => {
    seed = (seed * 16807) % 2147483647
    noise = noise * 0.96 + (seed / 2147483647 - 0.5) * 4600
    const x = (i - 365) / 365
    const variation = (noise + 7400 * Math.sin(x * 13) - 3700 * Math.sin(x * 37)) * Math.sin(x * Math.PI)
    // Final day combines a 6,000 PLN deposit with 927 PLN of investment income.
    const value = i === 729 ? 660350.14 - 6000 - 927 : 540030 + 120320.14 * x + variation
    return {
      date: new Date(Date.UTC(2024, 11, 18 + i)).toISOString().slice(0, 10),
      activeHoldingCount: 4, valuedHoldingCount: 4,
      totalCurrentValuePln: value.toFixed(2), netContributionsPln: String(492000 + Math.floor(x * 12) * 6000),
      portfolioPerformanceIndex: (100 + 8.63 * x + variation / 5000).toFixed(4),
    }
  })
}
const points = history()
const periods = [
  ['YTD', '2025-12-31', '0.0831'], ['ONE_YEAR', '2025-12-18', '0.0863'], ['MAX', '2024-12-18', '0.1769'],
].map(([key, from, twr]) => ({
  key, from, until: asOf, label: key === 'ONE_YEAR' ? '1Y' : key, benchmarks: [],
  nominalPln: { timeWeightedReturn: twr, moneyWeightedReturn: '0.0841' },
  nominalUsd: { timeWeightedReturn: '0.0731', moneyWeightedReturn: '0.0752' },
  breakdown: { netExternalFlowsPln: '72000', netInvestmentResultPln: '48320.14', netChangePln: '120320.14',
    openingValuePln: '540030', closingValuePln: '660350.14', interestAndCouponsPln: '3000',
    feesPln: '-546', taxesPln: '-570', marketAndFxPln: '46436.14', skippedFxTransactionCount: 0 },
}))
async function fixture(page: Page) {
  const values = { asOf, valuationState: 'MARK_TO_MARKET', totalCurrentValuePln: '660350.14' }
  const responses: Record<string, unknown> = {
    'auth/session': { authEnabled: false, authenticated: true, mode: 'DISABLED' },
    meta: { name: 'Portfolio', stage: 'test', version: 'demo', capabilities: [], auth: { enabled: false } },
    accounts, transactions,
    instruments: positions.map(row => ({ id: row.instrumentId, name: row.instrumentName, symbol: row.instrumentName, kind: row.kind })),
    'portfolio/holdings': positions,
    'portfolio/overview': { ...values, previousCloseComplete: false,
      totalBookValuePln: '613200.00', cashBalancePln: '145400.00', accountCount: 3, activeHoldingCount: 4, valuedHoldingCount: 4,
      totalUnrealizedGainPln: '47150.14', valuationSnapshot: { generatedAt: asOf + 'T15:42:00Z', refreshRequired: false } },
    'portfolio/history/daily': { ...values, from: points[0].date, until: asOf, points,
      calendarDayResult: { from: '2026-12-17', until: asOf, status: 'AVAILABLE', amountPln: '927.00', percent: '0.141868' } },
    'portfolio/returns': { ...values, periods, returnInputsComplete: true },
    'portfolio/allocation': { ...values, configured: true, toleranceBandPctPoints: '5.00', breachedBucketCount: 0, recommendedAction: 'WITHIN_TOLERANCE', buckets },
    'portfolio/benchmark-settings': { options: [], enabledKeys: [], pinnedKeys: [], customBenchmarks: [] },
  }
  await page.route('**/api/**', route => {
    const key = new URL(route.request().url()).pathname.slice('/api/v1/'.length)
    return route.fulfill({ json: responses[key] ?? [] })
  })
}

test.use({ locale: process.env.PORTFOLIO_DOC_SCREENSHOTS === '1' ? 'en-GB' : 'pl-PL',
  reducedMotion: 'reduce', serviceWorkers: 'block', timezoneId: 'Europe/Warsaw' })
const screens = [
  ['dashboard', '/', '.trend canvas', 380],
  ['portfolio-holdings', '/portfolio/holdings', '.investor-table tbody tr', 350],
  ['transactions', '/transactions', '.journal-list tbody tr', 350],
  ['performance', '/performance', '.analysis-panel canvas', 450],
  ['performance-returns', '/performance?tab=returns', '.analysis-panel canvas', 0],
] as const
const sizes = [[1440, 900], [1280, 800], [1920, 1080], [834, 1194], [1194, 834], [600, 834],
  [375, 667], [390, 844], [430, 932], [640, 400]]
for (const [name, path, selector, limit] of screens) {
  test('responsive portfolio · ' + name, async ({ page }, info) => {
    await page.clock.setFixedTime(new Date(asOf + 'T15:43:00Z'))
    await fixture(page)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(path)
    const element = page.locator(selector).first()
    await expect(element).toBeVisible()
    for (const [width, height] of sizes) {
      await page.setViewportSize({ width, height })
      await page.evaluate(() => new Promise<void>(resolve => requestAnimationFrame(() => requestAnimationFrame(() => resolve()))))
      await expect.poll(() => page.locator('main').evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
      const top = (await element.boundingBox())!.y
      if (limit && width <= 430) expect(top, name + ' at ' + width).toBeLessThanOrEqual(limit)
      if (name === 'transactions' && width >= 1200) expect(top).toBeLessThanOrEqual(300)
      if (name === 'dashboard') {
        const daily = page.locator('.balance summary')
        await expect(daily).toBeInViewport({ ratio: 1 })
        await expect(daily).toContainText('927')
        await expect(page.locator('.recent a:visible')).toHaveCount(width < 768 ? 3 : 5)
      }
      if ([375, 390, 834, 1440].includes(width)) {
        await page.evaluate(() => document.fonts.ready.then(() => undefined))
        const docs = process.env.PORTFOLIO_DOC_SCREENSHOTS === '1' && width === 1440
        const compare = process.platform === 'linux' && info.project.name === 'chromium' &&
          process.env.PORTFOLIO_DOC_SCREENSHOTS !== '1' && [390, 834, 1440].includes(width)
        if (compare) {
          await expect(page).toHaveScreenshot(name + '-' + width + '.png', { maxDiffPixelRatio: 0.0005 })
        } else {
          const path = docs ? '../../docs/screenshots/' + name + '.png' : info.outputPath(name + width + '.png')
          await page.screenshot({ path, animations: 'disabled' })
        }
      }
    }
  })
}

test.describe('Chart interaction', () => {
  test.use({ hasTouch: true, viewport: { width: 390, height: 844 } })

  test('YTD keeps the calendar result when the previous close is unavailable', async ({ page }) => {
    await page.clock.setFixedTime(new Date(asOf + 'T15:43:00Z'))
    await fixture(page)
    await page.goto('/')
    const daily = page.locator('.balance summary')
    await expect(daily).toContainText(/927.*(Wynik od wczoraj|Return since yesterday)/i)
    await page.locator('.period-row').getByText('YTD', { exact: true }).tap()
    await expect(page.locator('.trend input[type=range]')).toHaveAttribute('max', '352')
    await expect(daily).toContainText('927')
    await daily.tap()
    const detail = page.locator('.balance details')
    await expect(detail).toContainText(/EDO/)
    await expect(detail).toContainText(/poprzednim zamknięciem|previous close comparison/)
    await expect(detail).not.toContainText('6 927')
  })

  test('inspect dates, open the table and continue with the same period', async ({ page }) => {
    await fixture(page)
    await page.goto('/')
    const chart = page.locator('.trend canvas').first()
    await expect(chart).toBeVisible()
    const slider = page.locator('.trend input[type=range]')
    await expect(slider).toHaveAttribute('max', '365')
    const plot = (await chart.boundingBox())!
    await page.touchscreen.tap(plot.x + 82, plot.y + 100)
    const output = page.locator('.trend output')
    await expect(output).toContainText('PLN')
    const touchDate = await slider.inputValue()
    expect(Number(touchDate)).toBeLessThan(365)
    await page.mouse.move(plot.x + 160, plot.y + 100)
    await expect(slider).not.toHaveValue(touchDate)
    await slider.focus()
    await slider.press('Home')
    await expect(slider).toHaveValue('0')
    await slider.press('ArrowRight')
    await expect(slider).toHaveValue('1')
    await page.locator('.trend summary').click()
    const table = page.locator('.trend .metric-list')
    await expect(table).toBeVisible()
    await expect(table.locator('tbody tr')).toHaveCount(48)
    expect(await table.evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
    await page.locator('.trend details button').last().click()
    await expect(page.locator('.trend details [role=status]')).toHaveText('2 / 8')
    await page.locator('.trend summary').click()
    await page.locator('.period-row').getByText('MAX', { exact: true }).click()
    await expect(slider).toHaveAttribute('max', '730')
    await expect(page.locator('.balance summary')).toContainText('927')
    await page.locator('.trend a[href^="/performance"]').click()
    await expect(page).toHaveURL(/performance[?]period=MAX/)
    await expect(page.locator('.analysis-panel input[type=range]')).toHaveAttribute('max', '730')
  })
})

// Exercise future entries separately so the documentation fixture remains stable.
async function scheduledActivityFixture(page: Page) {
  await page.clock.setFixedTime(new Date(asOf + 'T15:43:00Z'))
  await fixture(page)
  const future = [
    { ...transactions[1], id: 'later', tradeDate: '2027-01-03', grossAmount: '1234567.89' },
    { ...transactions[1], id: 'soon', type: 'TAX', tradeDate: '2026-12-19', grossAmount: '9.45' },
    { ...transactions[0], id: 'next', tradeDate: '2026-12-20' },
  ]
  await page.route('**/api/v1/transactions', route => route.fulfill({ json: [...future, ...transactions] }))
  await page.route('**/api/v1/accounts', route => route.fulfill({ json: [
    { ...accounts[0], name: 'Rachunek inwestycyjny z bardzo długą nazwą' }, ...accounts.slice(1),
  ] }))
}

for (const locale of ['pl-PL', 'en-GB']) {
  test.describe('Activity layout · ' + locale, () => {
    test.use({ locale })

    test('recent trades and upcoming entries have independent, aligned columns', async ({ page }, info) => {
      await scheduledActivityFixture(page)
      await page.goto('/')
      await expect(page.locator('.recent a').first()).toHaveAttribute('href', '/transactions?entry=tx-0')
      await expect(page.locator('.upcoming time')).toHaveCount(3)
      expect(await page.locator('.upcoming time').evaluateAll(times => times.map(time => time.getAttribute('datetime'))))
        .toEqual(['2026-12-19', '2026-12-20', '2027-01-03'])
      await expect(page.locator('.upcoming a').first()).toHaveAttribute('href', '/transactions?entry=soon')
      await expect(page.locator('.upcoming a').first()).toContainText('Rachunek inwestycyjny')
      await expect(page.locator('.trend canvas').first()).toBeVisible()
      for (const width of [1920, 1440, 1280, 834, 768, 750, 390, 375]) {
        await page.setViewportSize({ width, height: 1080 })
        await expect(page.locator('.recent a:visible')).toHaveCount(width < 768 ? 3 : 5)
        await expect(page.locator('.mobile-target')).toBeVisible({ visible: width < 768 })
        for (const group of ['recent', 'upcoming']) {
          const edges = await page.locator('.' + group + ' a:visible').evaluateAll(rows => rows.map(row =>
            Array.from(row.children, cell => {
              const box = cell.getBoundingClientRect()
              return cell.tagName === 'STRONG' ? box.right : box.left
            })))
          for (const [index, first] of edges[0].entries()) {
            for (const row of edges.slice(1)) {
              expect(Math.abs(first - row[index]), group + ' column ' + index + ' at ' + width).toBeLessThanOrEqual(1)
            }
          }
        }
        const recent = await page.locator('.recent').boundingBox()
        const allocation = await page.locator('.overview-side > .rounded-ui-card').boundingBox()
        const statusGap = await page.locator('.overview-side .status-heading').evaluate(heading => {
          const [title, badge] = Array.from(heading.children, item => item.getBoundingClientRect())
          return Math.max(badge.left - title.right, badge.top - title.bottom)
        })
        expect(statusGap).toBeGreaterThanOrEqual(8)
        if (width >= 1440) {
          expect(Math.abs(recent!.x - allocation!.x)).toBeLessThanOrEqual(1)
          expect(recent!.y).toBeGreaterThan(allocation!.y + allocation!.height)
        } else if (width === 1280) {
          expect(recent!.x + recent!.width).toBeLessThan(allocation!.x)
        }
        await expect.poll(() => page.locator('main').evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
        if (width === 375) await page.locator('.upcoming').scrollIntoViewIfNeeded()
        if ([1920, 1440, 375].includes(width)) await page.screenshot({ path: info.outputPath('activity-' + width + '.png') })
      }
    })

    test('type and scheduled status keep space on one or two lines', async ({ page }, info) => {
      await scheduledActivityFixture(page)
      await page.goto('/transactions')
      const groups = page.locator('.journal-list .badge-group:has(span + span)')
      await expect(groups).toHaveCount(3)
      for (const width of [1920, 1440, 1280, 834, 390, 375]) {
        await page.setViewportSize({ width, height: 900 })
        const gaps = await groups.evaluateAll(nodes => nodes.map(node => {
          const [a, b] = Array.from(node.children, item => item.getBoundingClientRect())
          return Math.max(b.left - a.right, b.top - a.bottom)
        }))
        for (const gap of gaps) expect(gap).toBeGreaterThanOrEqual(6)
        await expect.poll(() => page.locator('main').evaluate(el => el.scrollWidth - el.clientWidth)).toBeLessThanOrEqual(1)
        if ([1440, 375].includes(width)) await page.screenshot({ path: info.outputPath('journal-' + width + '.png') })
      }
    })
  })
}

test('position details preserve the table, keyboard focus and the selected lot on return', async ({ page }) => {
  await fixture(page)
  const bond = { ...positions[1], currentValuePln: '999999',
    edoLots: [{ purchaseDate: '2025-12-10', quantity: '1480', currentValuePln: '158200' }] }
  await page.route('**/api/v1/portfolio/holdings*', route => route.fulfill({ json: [
    bond, ...Array.from({ length: 20 }, (_, i) => ({ ...positions[0], instrumentId: 'extra' + i, instrumentName: 'ETF ' + i })),
  ] }))
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto('/portfolio/holdings')
  const row = page.locator('.investor-table tbody tr').filter({ hasText: 'EDO1235' })
  const panel = page.getByRole('dialog')
  await row.press('Enter')
  await expect(panel).toBeVisible()
  await expect(row).toHaveCSS('display', 'table-row')
  for (const [width, height] of [[834, 1194], [1194, 834], [1920, 1080]]) {
    await page.setViewportSize({ width, height })
    await expect(width === 1920 ? page.locator('aside.selection-details') : panel).toContainText('EDO1235')
    await expect(page.locator('.investor-table')).toHaveCount(1)
    if (width === 1920) await expect(row).toHaveCSS('display', 'table-row')
  }
  await page.keyboard.press('Escape')
  await expect(row).toBeFocused()
  await page.setViewportSize({ width: 390, height: 844 })
  await page.locator('.investor-table tbody tr').last().scrollIntoViewIfNeeded()
  await expect(page.locator('.masthead .quick-add:visible').first()).toBeInViewport({ ratio: 1 })
  await row.click()
  await panel.getByRole('button', { name: /Otwórz wykup|Start redeem/ }).click()
  await expect(page).toHaveURL(/\/transactions/)
  await expect(page.getByRole('dialog')).toContainText(/Wykup|Redeem/i)
  await page.goBack()
  await expect(page).toHaveURL(/\/portfolio\/holdings/)
  await expect(panel).toContainText('EDO1235')
  await page.keyboard.press('Escape')
  await expect(row).toBeFocused()
  await expect(row).toBeInViewport()
})

test('an unfinished account survives a cancelled dismissal', async ({ page }) => {
  await fixture(page)
  await page.goto('/portfolio/accounts')
  await page.getByRole('button', { name: /Dodaj konto|Add account/ }).first().click()
  const form = page.getByRole('dialog')
  const name = form.getByRole('textbox').first()
  await name.fill('Weekend account')
  page.once('dialog', dialog => dialog.dismiss())
  await page.keyboard.press('Escape')
  await expect(name).toHaveValue('Weekend account')
  page.once('dialog', dialog => dialog.accept())
  await page.keyboard.press('Escape')
  await expect(form).toBeHidden()
})

test('the active strategy tab stays in view after rotation and Split View', async ({ page }) => {
  await fixture(page)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.goto('/strategy/instruments')
  const instruments = page.getByRole('tab', { name: /Instrumenty|Instruments/, exact: true })
  await expect(instruments).toHaveAttribute('aria-selected', 'true')
  await expect(instruments).toBeInViewport({ ratio: 0.99 })
  for (const [width, height] of [[844, 390], [390, 844], [834, 1194], [508, 1194]]) {
    await page.setViewportSize({ width, height })
    await expect.poll(() => instruments.evaluate(tab => {
      const strip = tab.closest('[role=tablist]')!.getBoundingClientRect()
      const box = tab.getBoundingClientRect()
      return Math.max(strip.left - box.left, box.right - strip.right)
    }), { message: 'Clipped tab at ' + width, timeout: 2500 }).toBeLessThanOrEqual(1)
    await expect(instruments).toHaveAttribute('aria-selected', 'true')
  }
})
