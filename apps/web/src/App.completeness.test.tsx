import { QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render, screen, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { App } from './App'
import { I18nProvider } from './lib/i18n'
import { formatCurrency, formatCurrencyPln, formatSignedCurrencyPln } from './lib/format'
import { createAppFetchMock, createStorageMock, createTestQueryClient } from './test/app-smoke-fixtures'

const incomplete = {
  valuationState: 'PARTIALLY_VALUED',
  costBasisComplete: false,
  cashBalanceComplete: false,
  cashBalancePln: '0',
  cashBalances: [{ currency: 'USD', amount: '100', bookValuePln: '0', conversionComplete: false }],
  netContributionsComplete: false,
  netContributionsPln: '0',
  netContributionBalances: [{ currency: 'USD', amount: '900', bookValuePln: '0', conversionComplete: false }],
}

function renderPage(path: string, historyState?: string, missingPrice = false) {
  const coverage = missingPrice
    ? { ...incomplete, activeHoldingCount: 1, valuedHoldingCount: 0, investedCurrentValuePln: '0' }
    : incomplete
  const fallback = createAppFetchMock()
  globalThis.fetch = vi.fn(async input => {
    const response = await fallback(input)
    const url = new URL(String(input), 'http://localhost')
    switch (url.pathname) {
      case '/api/v1/portfolio/overview':
        return Response.json({ ...await response.json(), ...coverage, missingFxTransactions: 2 })
      case '/api/v1/portfolio/accounts':
        return Response.json([{ ...(await response.json())[0], ...coverage }])
      case '/api/v1/portfolio/holdings':
        return Response.json([{ ...(await response.json())[0], costBasisComplete: false, currentPriceNative: '100' }])
      case '/api/v1/portfolio/history/daily':
        return historyState ? Response.json({ ...await response.json(), valuationState: historyState }) : response
      case '/api/v1/portfolio/returns': {
        const returns = await response.json()
        return Response.json({ ...returns, returnInputsComplete: !!historyState,
          periods: [{ ...returns.periods[0], key: 'ONE_YEAR', label: '1Y', from: '2026-03-20', until: '2026-03-27',
            nominalPln: { timeWeightedReturn: '0.125' },
            breakdown: { netInvestmentResultPln: '731.25', netExternalFlowsPln: '555.50', skippedFxTransactionCount: historyState ? 0 : 1 },
          }],
        })
      }
      default:
        return response
    }
  })
  render(<MemoryRouter initialEntries={[path]}><I18nProvider><QueryClientProvider client={createTestQueryClient()}>
    <App />
  </QueryClientProvider></I18nProvider></MemoryRouter>)
}

describe('incomplete conversions', () => {
  beforeEach(() => {
    Object.defineProperty(navigator, 'language', { value: 'pl-PL', configurable: true })
    Object.defineProperty(navigator, 'languages', { value: ['pl-PL'], configurable: true })
    const storage = createStorageMock()
    storage.setItem('portfolio.language', 'pl')
    Object.defineProperty(window, 'localStorage', { value: storage, configurable: true })
    Object.defineProperty(globalThis, 'localStorage', { value: storage, configurable: true })
  })
  afterEach(() => { cleanup(); vi.restoreAllMocks() })

  it('keeps the market value of holdings, separates native cash and withholds unreliable performance', async () => {
    renderPage('/')
    expect(await screen.findByText('Wartość pozycji bez gotówki')).toBeVisible()
    expect(screen.getByText(formatCurrencyPln('8150'), { normalizer: value => value })).toBeVisible()
    expect((await screen.findAllByText(/Brak kursu do PLN/))[0].textContent).toContain(formatCurrency('100', 'USD'))
    await screen.findByText(/20.*27.*2026/)
    expect(document.body.textContent).not.toContain(formatSignedCurrencyPln('731.25'))
    expect(document.body.textContent).not.toContain('+12,50%')
  })

  it.each([['/', 'Niedostępne'], ['/performance', 'b/d']])(
    'withholds a false zero when the purchase rate and the current quote are both missing on %s',
    async (path, unavailable) => {
      renderPage(path, undefined, true)
      const label = await screen.findByText('Wartość pozycji bez gotówki')
      const value = path === '/' ? label.closest('section')?.querySelector(':scope > strong') : label.nextElementSibling
      expect(value).toHaveTextContent(unavailable)
    },
  )

  it('does not use an unconverted book cost as the account investment value', async () => {
    renderPage('/portfolio/accounts', undefined, true)
    const row = await screen.findByRole('row', { name: /Interactive Brokers/ })
    expect(within(row).getByText('Zainwestowane Niedostępne')).toBeVisible()
    await userEvent.click(row)
    expect(screen.getByText('Zainwestowane').nextElementSibling).toHaveTextContent('Niedostępne')
  })

  it('preserves both native balances on an account without presenting a phantom gain', async () => {
    renderPage('/portfolio/accounts')
    const row = await screen.findByRole('row', { name: /Interactive Brokers/ })
    expect(row.textContent).toContain(formatCurrency('100', 'USD'))
    expect(row.textContent).toContain(formatCurrency('900', 'USD'))
    expect(row.textContent).not.toContain(formatSignedCurrencyPln('300'))
    expect(row.textContent).toContain(formatCurrencyPln('4300'))
  })

  it('withholds cost, gain and percentage from holdings and the contributors ranking', async () => {
    renderPage('/portfolio/holdings')
    const row = await screen.findByRole('row', { name: /VWRA/ })
    expect(row.textContent).toContain(formatCurrencyPln('4300'))
    expect(within(row).getByText('b/d')).toBeInTheDocument()
    expect(row.textContent).not.toContain('%')
    await userEvent.click(row)
    expect(await screen.findByText(/Brak kursu z dnia zakupu/)).toBeInTheDocument()
    expect(document.body.textContent).not.toContain(formatCurrencyPln('4000'))
    expect(document.body.textContent).not.toContain(formatCurrencyPln('400'))
    expect(screen.queryByText(formatCurrencyPln('300'), { normalizer: value => value })).not.toBeInTheDocument()
  })

  it('withholds gains in the instrument catalog without hiding the quote', async () => {
    renderPage('/strategy/instruments')
    const row = await screen.findByRole('row', { name: /VWRA/ })
    expect(row.textContent).toContain(formatCurrencyPln('4300'))
    expect(row.textContent).not.toContain(formatCurrencyPln('4000'))
    expect(row.textContent).not.toContain(formatSignedCurrencyPln('300'))
    expect(row.textContent).not.toContain('%')
  })

  it.each([undefined, 'BOOK_ONLY', 'PARTIALLY_VALUED'])('gates charts, breakdown and stats with incomplete returns or %s history', async historyState => {
    renderPage('/performance?tab=returns', historyState)
    expect(await screen.findByText('Zwroty są chwilowo niewiarygodne')).toBeVisible()
    expect(screen.queryByRole('heading', { name: /Wynik portfela · PLN/ })).not.toBeInTheDocument()
    expect(document.body.textContent).not.toContain(formatSignedCurrencyPln('731.25'))
    expect(document.body.textContent).not.toContain('+12,50%')
    await userEvent.click(screen.getByRole('tab', { name: 'Benchmarki' }))
    expect(screen.queryByRole('heading', { name: /Porównanie z benchmarkiem/ })).not.toBeInTheDocument()
    expect(screen.queryByText(/VWRA benchmark/)).not.toBeInTheDocument()
    expect(screen.getByText('Zwroty są chwilowo niewiarygodne')).toBeVisible()
  })
})
