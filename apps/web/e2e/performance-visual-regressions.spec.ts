import { expect, test, type Locator, type Page } from '@playwright/test'
import type { PortfolioReturnPeriod } from '../src/api/read-model'

test.use({ serviceWorkers: 'block', reducedMotion: 'reduce' })

for (const width of [1440, 390]) {
  test(`performance scope stays consistent and usable with empty assets at ${width}px @smoke`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width, height: 1000 })
    await mockPerformanceApi(page, [realReturnPeriod])
    await page.goto('/performance')
    const scope = page.getByRole('group', { name: 'Zakres wyników' })
    await scope.getByRole('button', { name: 'Akcje', exact: true }).click()
    await expect(page.getByRole('heading', { name: 'Akcje (PLN)' })).toBeVisible()
    const bounds = await scope.boundingBox()
    expect(bounds!.x).toBeGreaterThanOrEqual(0)
    expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(width)
    await page.screenshot({ path: testInfo.outputPath('equities.png') })
    await page.getByRole('tab', { name: 'Zwroty', exact: true }).click()
    await expect(page.getByRole('table').getByText('+19,97%', { exact: true })).toBeVisible()
    await expect(scope.getByRole('button', { name: 'Akcje', exact: true })).toHaveAttribute('aria-pressed', 'true')
    await scope.getByRole('button', { name: 'Obligacje', exact: true }).click()
    await expect(page.getByText('Brak transakcji dla tej części portfela. Wybierz inny zakres, aby zobaczyć wyniki.')).toBeVisible()
    await scope.getByRole('button', { name: 'Cały portfel', exact: true }).click()
    await expect(page.getByRole('table').getByText('+19,97%', { exact: true })).toBeVisible()
    expect(await page.locator('main').evaluate((main) => main.scrollWidth - main.clientWidth)).toBeLessThanOrEqual(1)
  })

  test(`TWR currency control shares a compact chart header at ${width}px @smoke`, async ({ page }) => {
    await page.setViewportSize({ width, height: 1000 })
    await mockPerformanceApi(page)
    await page.goto('/performance')

    await page.getByRole('tab', { name: 'Zwroty' }).click()
    const control = page.getByRole('group', { name: 'Waluta wyniku i benchmarków' })
    const initialHeading = page.getByRole('heading', { name: 'Wynik portfela · PLN' })
    await expect(initialHeading).toBeVisible()
    const chartCard = page.locator('.analysis-panel .rounded-ui-card').first()
    await expect(chartCard).toBeVisible()
    await page.locator('main').evaluate(async (main) => {
      await Promise.all(main.getAnimations({ subtree: true }).map((animation) => animation.finished.catch(() => undefined)))
    })
    const baseline = await geometry(page, chartCard, initialHeading, control)
    expect(baseline.titleInset).toBeGreaterThanOrEqual(16)
    expect(baseline.titleInset).toBeLessThanOrEqual(28)
    expect(baseline.titleTop - baseline.controlTop).toBeLessThan(90)

    for (const currency of ['USD', 'PLN']) {
      const button = control.getByRole('button', { name: currency, exact: true })
      await button.focus()
      await button.press('Enter')
      await expect(button).toBeFocused()
      const heading = page.getByRole('heading', { name: `Wynik portfela · ${currency}` })
      await expect(heading).toBeVisible()
      const current = await geometry(page, chartCard, heading, control)
      expect(current.cardHeight).toBeCloseTo(baseline.cardHeight, 1)
      expect(current.mainScrollTop).toBeCloseTo(baseline.mainScrollTop, 1)
      expect(current.cardTop).toBeCloseTo(baseline.cardTop, 1)
      await page.getByRole('tab', { name: 'Benchmarki' }).click()
      await expect(page.getByRole('heading', { name: `Porównanie z benchmarkiem · ${currency}` })).toBeVisible()
      await page.getByRole('tab', { name: 'Zwroty' }).click()
      // The currency buttons are shared by both tabs. Wait for the new panel
      // before activating a control from the next rendered route.
      await expect(heading).toBeVisible()
    }
    const bounds = await control.boundingBox()
    expect(bounds).not.toBeNull()
    expect(bounds!.x).toBeGreaterThanOrEqual(0)
    expect(bounds!.x + bounds!.width).toBeLessThanOrEqual(width)
  })

  test(`real returns keep CPI coverage and missing data explanations in the table at ${width}px @smoke`, async ({ page }) => {
    await page.setViewportSize({ width, height: 1000 })
    await mockPerformanceApi(page, [
      realReturnPeriod,
      {
        ...realReturnPeriod, key: 'MAX', label: 'MAX', requestedFrom: '2025-11-07', from: '2025-11-07',
        realUsd: null, usdInflationFrom: null, usdInflationUntil: null, usdInflationMissingMonth: '2025-10',
      },
    ])
    await page.goto('/performance')
    await page.getByRole('tab', { name: 'Zwroty', exact: true }).click()
    await page.getByRole('button', { name: 'Realne (po inflacji)' }).click()
    const table = page.getByRole('table')
    await expect(table.getByText('Brak CPI USA za październik 2025.')).toBeVisible()
    await expect(table.getByText('styczeń 2026 – październik 2026', { exact: true })).toHaveCount(3)
    await expect(table.getByRole('row', { name: /^YTD / }).getByText('+2,64%', { exact: true })).toBeVisible()
    await expect(page.getByText(/^Realny (PLN|USD)/)).toHaveCount(0)
    const overflow = await page.locator('main').evaluate((main) => main.scrollWidth - main.clientWidth)
    expect(overflow).toBeLessThanOrEqual(1)
  })
}

test('performance unit changes keep a compact header, viewport and focus @smoke', async ({ page }) => {
  // Keep the content taller than the viewport, including with a short fixture.
  await page.setViewportSize({ width: 1280, height: 540 })
  await mockPerformanceApi(page)
  await page.goto('/performance')

  const unitControl = page.getByRole('group', { name: 'Jednostka wykresu wyników' })
  const initialHeading = page.getByRole('heading', { name: 'Wartość portfela (PLN)' })
  await expect(unitControl).toBeVisible()
  await expect(initialHeading).toBeVisible()

  const chartCard = page.locator('.analysis-panel .rounded-ui-card').first()
  await chartCard.evaluate((card) => {
    const main = card.closest('main')
    if (!main) throw new Error('Performance chart is not inside the main scroll container.')
    const mainTop = main.getBoundingClientRect().top
    main.scrollTop += card.getBoundingClientRect().top - mainTop - 80
  })
  await page.evaluate(() => new Promise<void>((resolve) => requestAnimationFrame(() => resolve())))
  await page.locator('main').evaluate(async (main) => {
    await Promise.all(main.getAnimations({ subtree: true }).map((animation) => animation.finished.catch(() => undefined)))
  })

  const baseline = await geometry(page, chartCard, initialHeading, unitControl)
  expect(baseline.mainScrollTop).toBeGreaterThan(0)
  expect(baseline.titleInset).toBeGreaterThanOrEqual(16)
  expect(baseline.titleInset).toBeLessThanOrEqual(28)
  expect(baseline.titleTop - baseline.controlTop).toBeLessThan(90)

  for (const choice of [
    { button: 'USD', title: 'Wartość portfela (USD)' },
    { button: 'Złoto', title: 'Wartość portfela (AU)' },
    { button: 'PLN', title: 'Wartość portfela (PLN)' },
  ]) {
    const button = unitControl.getByRole('button', { name: choice.button, exact: true })
    await button.focus()
    await button.press('Enter')
    const heading = page.getByRole('heading', { name: choice.title })
    await expect(heading).toBeVisible()
    await expect(button).toBeFocused()
    await page.evaluate(() => new Promise<void>((resolve) => {
      requestAnimationFrame(() => requestAnimationFrame(() => resolve()))
    }))

    const current = await geometry(page, chartCard, heading, unitControl)
    expect(current.mainScrollTop).toBeCloseTo(baseline.mainScrollTop, 1)
    expect(current.windowScrollY).toBeCloseTo(baseline.windowScrollY, 1)
    expect(current.cardTop).toBeCloseTo(baseline.cardTop, 1)
    expect(current.cardHeight).toBeCloseTo(baseline.cardHeight, 1)
    expect(current.titleInset).toBeGreaterThanOrEqual(16)
    expect(current.titleInset).toBeLessThanOrEqual(28)
    expect(current.titleTop - current.controlTop).toBeCloseTo(baseline.titleTop - baseline.controlTop, 1)
  }
})

async function geometry(
  page: Page,
  chartCard: Locator,
  heading: Locator,
  unitControl: Locator,
) {
  const [cardBox, headingBox, controlBox] = await Promise.all([
    chartCard.boundingBox(),
    heading.boundingBox(),
    unitControl.boundingBox(),
  ])
  if (!cardBox || !headingBox || !controlBox) throw new Error('Performance chart geometry is unavailable.')

  return {
    mainScrollTop: await page.locator('main').evaluate((main) => main.scrollTop),
    windowScrollY: await page.evaluate(() => window.scrollY),
    cardTop: cardBox.y,
    cardHeight: cardBox.height,
    titleTop: headingBox.y,
    controlTop: controlBox.y,
    titleInset: headingBox.y - cardBox.y,
  }
}

const realReturnPeriod: PortfolioReturnPeriod = {
  key: 'YTD', label: 'YTD', requestedFrom: '2025-12-31', from: '2025-12-31', until: '2026-12-05',
  clippedToInception: false, dayCount: 339, benchmarks: [],
  nominalPln: { moneyWeightedReturn: '0.1997', timeWeightedReturn: '0.1865' },
  nominalUsd: { moneyWeightedReturn: '0.0254', timeWeightedReturn: '0.0376' },
  realPln: { moneyWeightedReturn: '0.1484', timeWeightedReturn: '0.1338' },
  realUsd: { moneyWeightedReturn: '0.0264', timeWeightedReturn: '0.0284' },
  inflationFrom: '2026-01', inflationUntil: '2026-11',
  usdInflationFrom: '2026-01', usdInflationUntil: '2026-11',
}

async function mockPerformanceApi(page: Page, periods: PortfolioReturnPeriod[] = []) {
  const points = [
    historyPoint('2026-07-12', '205000.00', '51250.00', '34.166667'),
    historyPoint('2026-07-13', '210000.00', '52500.00', '35.000000'),
  ]

  await page.route('**/api/v1/**', async (route) => {
    const url = new URL(route.request().url())
    const pathname = url.pathname
    const scope = url.searchParams.get('scope') ?? 'ALL'
    let body: unknown

    if (pathname.endsWith('/auth/session')) {
      body = { authEnabled: false, authenticated: true, mode: 'DISABLED' }
    } else if (pathname.endsWith('/meta')) {
      body = {
        name: 'Portfolio',
        stage: 'test',
        version: 'performance-visual-regression',
        auth: { enabled: false, mode: 'DISABLED' },
        stack: { web: 'React', api: 'Kotlin', database: 'SQLite' },
        capabilities: [],
      }
    } else if (pathname.includes('/readiness')) {
      body = { status: 'READY', checkedAt: '2026-07-13T08:00:00Z', checks: [] }
    } else if (pathname.endsWith('/portfolio/overview')) {
      body = {
        asOf: '2026-07-13',
        valuationState: 'MARK_TO_MARKET',
        totalBookValuePln: '200000.00',
        totalCurrentValuePln: '210000.00',
        investedBookValuePln: '180000.00',
        investedCurrentValuePln: '190000.00',
        cashBalancePln: '20000.00',
        netContributionsPln: '200000.00',
        equityBookValuePln: '110000.00',
        equityCurrentValuePln: '120000.00',
        bondBookValuePln: '70000.00',
        bondCurrentValuePln: '70000.00',
        cashBookValuePln: '20000.00',
        cashCurrentValuePln: '20000.00',
        totalUnrealizedGainPln: '10000.00',
        totalPreviousCloseValuePln: '209000.00',
        accountCount: 2,
        instrumentCount: 3,
        activeHoldingCount: 3,
        valuedHoldingCount: 3,
        unvaluedHoldingCount: 0,
        valuationIssueCount: 0,
        missingFxTransactions: 0,
        unsupportedCorrectionTransactions: 0,
      }
    } else if (pathname.endsWith('/portfolio/history/daily')) {
      body = {
        from: '2026-07-12',
        until: '2026-07-13',
        valuationState: 'MARK_TO_MARKET',
        instrumentHistoryIssueCount: 0,
        referenceSeriesIssueCount: 0,
        benchmarkSeriesIssueCount: 0,
        missingFxTransactions: 0,
        unsupportedCorrectionTransactions: 0,
        points: scope === 'BONDS' ? [] : scope === 'EQUITIES' ? points.map((point) => ({ ...point, totalCurrentValuePln: point.equityCurrentValuePln, cashBalancePln: '0' })) : points,
      }
    } else if (pathname.endsWith('/portfolio/returns')) {
      body = {
        asOf: '2026-12-05', periods: scope === 'BONDS' ? [] : periods, rollingReturns: [],
        drawdowns: { current: null, max: null, observations: [], episodes: [] },
      }
    } else if (pathname.endsWith('/portfolio/benchmark-settings')) {
      body = { enabledKeys: [], pinnedKeys: [], customBenchmarks: [], options: [] }
    } else {
      body = []
    }

    await route.fulfill({ contentType: 'application/json', body: JSON.stringify(body) })
  })
}

function historyPoint(date: string, pln: string, usd: string, gold: string) {
  return {
    date,
    totalBookValuePln: '200000.00',
    totalCurrentValuePln: pln,
    netContributionsPln: '200000.00',
    cashBalancePln: '20000.00',
    totalCurrentValueUsd: usd,
    netContributionsUsd: '50000.00',
    cashBalanceUsd: '5000.00',
    totalCurrentValueAu: gold,
    netContributionsAu: '33.333333',
    cashBalanceAu: '3.333333',
    equityCurrentValuePln: '120000.00',
    bondCurrentValuePln: '70000.00',
    cashCurrentValuePln: '20000.00',
    equityAllocationPct: '57.14',
    bondAllocationPct: '33.33',
    cashAllocationPct: '9.52',
    portfolioPerformanceIndex: '105.00',
    portfolioPerformanceIndexUsd: '102.00',
    benchmarkIndicesUsd: {},
    benchmarkIndices: {},
    activeHoldingCount: 3,
    valuedHoldingCount: 3,
  }
}
