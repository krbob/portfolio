import { cleanup, fireEvent, render, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import type { PortfolioReturnPeriod } from '../../api/read-model'
import type { usePortfolioReturns } from '../../hooks/use-read-model'
import { I18nProvider } from '../../lib/i18n'
import { ReturnsTab } from './PerformanceScreenSections'

const period: PortfolioReturnPeriod = {
  key: 'MAX', label: 'MAX', requestedFrom: '2025-01-01', from: '2025-01-01', until: '2026-03-15',
  clippedToInception: false, dayCount: 438, benchmarks: [],
  nominalPln: { moneyWeightedReturn: '0.12', timeWeightedReturn: '0.10' },
  nominalUsd: { moneyWeightedReturn: '0.15', timeWeightedReturn: '0.14' },
  realPln: { moneyWeightedReturn: '0.06', timeWeightedReturn: '0.05' },
  realUsd: { moneyWeightedReturn: '0.09', timeWeightedReturn: '0.08' },
  inflationFrom: '2025-01', inflationUntil: '2026-03',
  usdInflationFrom: '2025-01', usdInflationUntil: '2026-02', usdInflationFromCache: true,
}

function renderReturns(override: Partial<PortfolioReturnPeriod> = {}, extraPeriods: PortfolioReturnPeriod[] = []) {
  Object.defineProperty(window.navigator, 'language', { configurable: true, value: 'en-GB' })
  Object.defineProperty(window.navigator, 'languages', { configurable: true, value: ['en-GB'] })
  const query = {
    data: {
      asOf: '2026-03-15', periods: [{ ...period, ...override }, ...extraPeriods], rollingReturns: [],
      drawdowns: { current: null, max: null, observations: [], episodes: [] },
    },
    isLoading: false, isError: false, isFetching: false,
  } as unknown as ReturnType<typeof usePortfolioReturns>
  render(<I18nProvider><ReturnsTab returnsQuery={query} returnsDisplayAvailable period="MAX" onPeriodChange={vi.fn()} /></I18nProvider>)
}

describe('real USD returns', () => {
  afterEach(cleanup)

  it('marks a shorter real year separately for each currency only in real mode', () => {
    renderReturns({
      key: 'ONE_YEAR', label: '1Y', from: '2026-01-01', until: '2027-01-01',
      inflationFrom: '2026-01', inflationUntil: '2026-12',
      usdInflationFrom: '2026-01', usdInflationUntil: '2027-01',
    })
    expect(screen.queryByText(/Partial year/)).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Real (inflation-adjusted)' }))
    const table = within(screen.getByRole('table'))
    expect(table.getByText('Partial year · 11 mo.')).toBeInTheDocument()
    expect(table.getByText('January 2026 – November 2026')).toBeInTheDocument()
    expect(table.getByText('January 2026 – December 2026')).toBeInTheDocument()
    expect(table.queryByText('Partial year · 12 mo.')).not.toBeInTheDocument()
  })

  it('switches both currencies to real returns and shows independent inclusive coverage', () => {
    renderReturns()
    expect(screen.getByText('+15.00%')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Real (inflation-adjusted)' }))
    const table = screen.getByRole('table')
    expect(within(table).getByText('+9.00%')).toBeInTheDocument()
    expect(within(table).getByText('+8.00%')).toBeInTheDocument()
    expect(within(table).getByText('+6.00%')).toBeInTheDocument()
    expect(within(table).getByText(/January 2025 – January 2026/)).toBeInTheDocument()
    expect(within(table).getByText(/January 2025 – February 2026/)).toBeInTheDocument()
    expect(screen.getByText('Cached US CPI — refresh market data.')).toBeInTheDocument()
    expect(screen.queryByText('+15.00%')).not.toBeInTheDocument()
    expect(within(table).queryByRole('columnheader', { name: 'Days' })).not.toBeInTheDocument()
    expect(screen.queryByText(/current CPI coverage|Real USD uses US CPI/)).not.toBeInTheDocument()
  })

  it('shows missing real USD without substituting nominal USD or Polish inflation', () => {
    renderReturns({ realUsd: null, usdInflationFrom: null, usdInflationUntil: null, usdInflationFromCache: false })
    fireEvent.click(screen.getByRole('button', { name: 'Real (inflation-adjusted)' }))
    expect(screen.queryByText('+15.00%')).not.toBeInTheDocument()
    expect(screen.getByText('+6.00%')).toBeInTheDocument()
    expect(within(screen.getByRole('table')).getByText('Insufficient data to calculate real USD returns for this period.')).toBeInTheDocument()
  })

  it('explains a missing starting CPI next to the affected USD result while other periods remain available', () => {
    renderReturns({
      realUsd: null, usdInflationFrom: null, usdInflationUntil: null, usdInflationFromCache: false,
      usdInflationMissingMonth: '2025-10',
    }, [{ ...period, key: 'YTD', label: 'YTD', usdInflationFromCache: false }])
    fireEvent.click(screen.getByRole('button', { name: 'Real (inflation-adjusted)' }))
    const table = screen.getByRole('table')
    const missingRow = within(table).getByRole('row', { name: /^MAX / })
    expect(within(missingRow).getByText('US CPI is missing for October 2025.')).toBeInTheDocument()
    expect(within(missingRow).queryByText('+15.00%')).not.toBeInTheDocument()
    const availableRow = within(table).getByRole('row', { name: /^YTD / })
    expect(within(availableRow).getByText('+9.00%')).toBeInTheDocument()
    expect(within(availableRow).queryByText(/US CPI is missing/)).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Nominal' }))
    expect(screen.queryByText('US CPI is missing for October 2025.')).not.toBeInTheDocument()
  })
})
