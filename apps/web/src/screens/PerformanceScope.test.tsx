import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, expect, it, vi } from 'vitest'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { queryClient as productionQueryClient } from '../lib/query-client'
import { I18nProvider } from '../lib/i18n'
import { PerformanceScreen } from './PerformanceScreen'
import { filterByPeriod } from './performance/PerformanceScreenSections'

const historyPoint = {
  date: '2026-03-01', totalBookValuePln: '100', totalCurrentValuePln: '120', netContributionsPln: '100', cashBalancePln: '0',
  totalCurrentValueUsd: '30', netContributionsUsd: '25', cashBalanceUsd: '0', totalCurrentValueAu: '0.012',
  netContributionsAu: '0.01', cashBalanceAu: '0', equityCurrentValuePln: '120', bondCurrentValuePln: '0', cashCurrentValuePln: '0',
  equityAllocationPct: '100', bondAllocationPct: '0', cashAllocationPct: '0', portfolioPerformanceIndex: '120',
  portfolioPerformanceIndexUsd: '120', benchmarkIndices: {}, benchmarkIndicesUsd: {}, activeHoldingCount: 1, valuedHoldingCount: 1,
}
const period = {
  key: 'ONE_YEAR', label: '1Y', requestedFrom: '2025-03-01', from: '2025-03-01', until: '2026-03-01',
  clippedToInception: false, dayCount: 365, benchmarks: [],
  nominalPln: { moneyWeightedReturn: '0.2', timeWeightedReturn: '0.18' },
  nominalUsd: { moneyWeightedReturn: '0.15', timeWeightedReturn: '0.14' },
}

afterEach(() => { cleanup(); vi.restoreAllMocks() })

it('keeps the previous December close as the YTD chart baseline on January first', () => {
  const points = ['2026-12-30', '2026-12-31', '2027-01-01'].map(date => ({ ...historyPoint, date }))
  expect(filterByPeriod(points, 'YTD')).toEqual(points.slice(1))
  expect(filterByPeriod(points.slice(2), 'YTD')).toEqual(points.slice(2))
})

it('uses one scope for charts and returns, keeps controls on empty scopes and restores the whole portfolio', async () => {
  Object.defineProperty(window.navigator, 'language', { configurable: true, value: 'pl-PL' })
  Object.defineProperty(window.navigator, 'languages', { configurable: true, value: ['pl-PL'] })
  const requests: string[] = []
  globalThis.fetch = vi.fn(async (input) => {
    const path = String(input)
    requests.push(path)
    const url = new URL(path, 'http://localhost')
    const scope = url.searchParams.get('scope') ?? 'ALL'
    let body: unknown = []
    if (url.pathname.endsWith('/history/daily')) {
      body = {
        scope, from: '2025-03-01', until: '2026-03-01', valuationState: 'MARK_TO_MARKET',
        instrumentHistoryIssueCount: 0, referenceSeriesIssueCount: 0, benchmarkSeriesIssueCount: 0,
        missingFxTransactions: 0, unsupportedCorrectionTransactions: 0,
        points: scope === 'BONDS' ? [] : [{ ...historyPoint, totalCurrentValuePln: scope === 'ALL' ? '1000' : '120' }],
      }
    } else if (url.pathname.endsWith('/returns')) {
      body = {
        scope, asOf: '2026-03-01', periods: scope === 'BONDS' ? [] : [{ ...period, nominalPln: scope === 'ALL' ? { moneyWeightedReturn: '0.05', timeWeightedReturn: '0.04' } : period.nominalPln }],
        rollingReturns: [], drawdowns: { current: null, max: null, observations: [], episodes: [] },
      }
    } else if (url.pathname.endsWith('/overview')) {
      body = { totalCurrentValuePln: '1000' }
    } else if (url.pathname.endsWith('/benchmark-settings')) {
      body = { enabledKeys: [], pinnedKeys: [], customBenchmarks: [], options: [] }
    }
    return new Response(JSON.stringify(body), { status: 200 })
  })
  const client = new QueryClient({ defaultOptions: { queries: { ...productionQueryClient.getDefaultOptions().queries, retry: false } } })
  render(<MemoryRouter><QueryClientProvider client={client}><I18nProvider><PerformanceScreen /></I18nProvider></QueryClientProvider></MemoryRouter>)

  const scopeControl = await screen.findByRole('group', { name: 'Zakres wyników' })
  fireEvent.click(screen.getByRole('tab', { name: 'Zwroty' }))
  fireEvent.click(within(screen.getByRole('group', { name: 'Waluta wyniku i benchmarków' })).getByRole('button', { name: 'USD' }))
  fireEvent.click(within(scopeControl).getByRole('button', { name: 'Akcje' }))
  await screen.findByRole('heading', { name: 'Akcje · USD' })
  expect(screen.getByText('Ostatnia wartość').parentElement).toHaveTextContent('120')
  expect(screen.getByText('Ostatnia wartość').parentElement).not.toHaveTextContent('1000')
  expect(requests.some((url) => url.includes('/history/daily?') && url.includes('scope=EQUITIES'))).toBe(true)
  expect(requests.some((url) => url.includes('/returns?') && url.includes('scope=EQUITIES'))).toBe(true)
  fireEvent.click(screen.getByRole('tab', { name: 'Zwroty' }))
  const table = await screen.findByRole('table', { name: '' })
  expect(within(table).getByText('+20,00%')).toBeInTheDocument()
  expect(within(table).getByText('+18,00%')).toBeInTheDocument()
  expect(within(scopeControl).getByRole('button', { name: 'Akcje' })).toHaveAttribute('aria-pressed', 'true')

  fireEvent.click(within(scopeControl).getByRole('button', { name: 'Obligacje' }))
  await screen.findByText('Brak transakcji dla tej części portfela. Wybierz inny zakres, aby zobaczyć wyniki.')
  expect(screen.queryAllByText('+20,00%')[0] ?? null).not.toBeInTheDocument()
  fireEvent.click(within(scopeControl).getByRole('button', { name: 'Cały portfel' }))
  await waitFor(() => expect(within(screen.getByRole('table', { name: '' })).getByText('+5,00%')).toBeInTheDocument())
  expect(screen.queryAllByText('+20,00%')[0] ?? null).not.toBeInTheDocument()
  client.clear()
})


it.each(['history/daily', 'returns'])('withholds previous-scope data when %s finishes before the other request', async (firstEndpoint) => {
  Object.defineProperty(window.navigator, 'language', { configurable: true, value: 'pl-PL' })
  Object.defineProperty(window.navigator, 'languages', { configurable: true, value: ['pl-PL'] })
  const pending = new Map<string, () => void>()
  globalThis.fetch = vi.fn(async (input) => {
    const url = new URL(String(input), 'http://localhost')
    const scope = url.searchParams.get('scope') ?? 'ALL'
    const endpoint = url.pathname.endsWith('/history/daily') ? 'history/daily' : url.pathname.split('/').at(-1)!
    if (scope === 'EQUITIES' && (endpoint === 'history/daily' || endpoint === 'returns')) {
      await new Promise<void>((resolve) => pending.set(endpoint, resolve))
    }
    let body: unknown = []
    if (endpoint === 'history/daily') {
      body = {
        scope, from: '2025-03-01', until: '2026-03-01', valuationState: 'MARK_TO_MARKET',
        instrumentHistoryIssueCount: 0, referenceSeriesIssueCount: 0, benchmarkSeriesIssueCount: 0,
        missingFxTransactions: 0, unsupportedCorrectionTransactions: 0,
        points: [{ ...historyPoint, totalCurrentValuePln: scope === 'ALL' ? '1000' : '120' }],
      }
    } else if (endpoint === 'returns') {
      body = {
        scope, asOf: '2026-03-01',
        periods: [{ ...period, nominalPln: scope === 'ALL' ? { moneyWeightedReturn: '0.05', timeWeightedReturn: '0.04' } : period.nominalPln }],
        rollingReturns: [], drawdowns: { current: null, max: null, observations: [], episodes: [] },
      }
    } else if (endpoint === 'overview') {
      body = { totalCurrentValuePln: '1000' }
    } else if (endpoint === 'benchmark-settings') {
      body = { enabledKeys: [], pinnedKeys: [], customBenchmarks: [], options: [] }
    }
    return new Response(JSON.stringify(body), { status: 200 })
  })
  const client = new QueryClient({ defaultOptions: { queries: { ...productionQueryClient.getDefaultOptions().queries, retry: false } } })
  render(<MemoryRouter><QueryClientProvider client={client}><I18nProvider><PerformanceScreen /></I18nProvider></QueryClientProvider></MemoryRouter>)
  await screen.findByText('+5,00%')
  const latestValue = () => screen.getByText('Ostatnia wartość').nextElementSibling?.textContent
  const allValue = latestValue()
  fireEvent.click(within(screen.getByRole('group', { name: 'Zakres wyników' })).getByRole('button', { name: 'Akcje' }))
  await waitFor(() => expect(pending.size).toBe(2))
  expect(latestValue()).not.toBe(allValue)
  expect(screen.queryByText('+5,00%')).not.toBeInTheDocument()
  expect(screen.queryByRole('heading', { name: 'Akcje · PLN' })).not.toBeInTheDocument()

  await act(async () => pending.get(firstEndpoint)!())
  await waitFor(() => expect(client.isFetching({ queryKey: [firstEndpoint === 'returns' ? 'portfolio-returns' : 'portfolio-daily-history', 'EQUITIES'] })).toBe(0))
  expect(latestValue()).not.toBe(allValue)
  expect(screen.queryByText('+5,00%')).not.toBeInTheDocument()
  fireEvent.click(screen.getByRole('tab', { name: 'Zwroty' }))
  expect(screen.queryByText('+5,00%')).not.toBeInTheDocument()
  expect(screen.queryByText('+4,00%')).not.toBeInTheDocument()

  const secondEndpoint = firstEndpoint === 'returns' ? 'history/daily' : 'returns'
  await act(async () => pending.get(secondEndpoint)!())
  await waitFor(() => expect(within(screen.getByRole('table', { name: '' })).getByText('+20,00%')).toBeInTheDocument())
  expect(latestValue()).toContain('120')
  client.clear()
})

it('uses API boundaries even when the history preview has a newer last point', () => {
  const points = ['2023-02-27', '2023-02-28', '2023-03-01', '2024-02-29', '2024-03-01'].map(date => ({ ...historyPoint, date }))
  const window = { from: '2023-02-28', until: '2024-02-29' }
  expect(filterByPeriod(points, '1Y', window)).toEqual(points.slice(1, 4))
  expect(filterByPeriod(points.slice(0, 4), '1Y')).toEqual(points.slice(1, 4))
})
