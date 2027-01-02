import { useMutation, useQuery, useQueryClient, type QueryClient, type QueryKey, type UseQueryOptions } from '@tanstack/react-query'
import {
  fetchMarketDataSnapshots,
  fetchPortfolioAccounts,
  fetchPortfolioAllocation,
  fetchPortfolioAlerts,
  fetchPortfolioAuditEvents,
  fetchPortfolioContributionPlan,
  fetchPortfolioDailyHistory,
  fetchPortfolioHoldings,
  fetchPortfolioOverview,
  previewPortfolioManualContribution,
  fetchReadModelCacheSnapshots,
  fetchPortfolioReturns,
  type ManualContributionPreviewPayload,
  type PortfolioPerformanceScope,
  type ReadModelResponse,
  type ReadModelReadOptions,
} from '../api/read-model'
import { useI18n } from '../lib/i18n'
import { DEFAULT_QUERY_STALE_TIME_MS, LIVE_QUERY_STALE_TIME_MS } from '../lib/query-client'

export const PORTFOLIO_OVERVIEW_QUERY_KEY = ['portfolio-overview'] as const
export const MARKET_DATA_SNAPSHOTS_QUERY_KEY = ['portfolio-market-data-snapshots'] as const

const marketDataReads = new WeakMap<QueryClient, { active: number; generation: number; diagnostics?: Promise<void> }>()

// Valuations and analytics already trigger a final diagnostics read. Join it
// instead of fetching the previous status at the start of the gesture as well.
export async function refetchActiveView(client: QueryClient) {
  const previous = marketDataReads.get(client)?.diagnostics
  const excluded = ['auth-session', 'app-meta', 'web-build']
  await client.refetchQueries({
    type: 'active',
    predicate: ({ queryKey }) => queryKey[0] !== MARKET_DATA_SNAPSHOTS_QUERY_KEY[0] && !excluded.includes(String(queryKey[0])),
  }, { cancelRefetch: false })

  const diagnostics = marketDataReads.get(client)?.diagnostics
  if (diagnostics !== previous) {
    await diagnostics
  } else {
    // Screens without market-backed reads still show the status bar.
    await client.refetchQueries({ type: 'active', queryKey: MARKET_DATA_SNAPSHOTS_QUERY_KEY }, { cancelRefetch: false })
  }
  return client.getQueryCache().findAll({ type: 'active' })
    .every(query => excluded.includes(String(query.queryKey[0])) || query.state.status !== 'error')
}

export function usePortfolioOverview({ enabled = true }: { enabled?: boolean } = {}) {
  const queryClient = useQueryClient()
  return useMarketDataReadQuery({
    queryKey: PORTFOLIO_OVERVIEW_QUERY_KEY,
    queryFn: async (signal) => {
      const preview = await fetchPortfolioOverview({ preferCached: true, signal })
      if (!preview.valuationSnapshot?.refreshRequired) return preview
      // Publishing the preview keeps the page visible while this same query
      // continues fetching. Cancellation also prevents stale writes after edits/logout.
      if (!signal?.aborted) queryClient.setQueryData(PORTFOLIO_OVERVIEW_QUERY_KEY, preview)
      return fetchPortfolioOverview({ signal })
    },
    enabled,
  })
}

export function usePortfolioHoldings() {
  return useMarketDataReadQuery({
    queryKey: ['portfolio-holdings'],
    queryFn: fetchPortfolioHoldings,
  })
}

export function usePortfolioAccounts() {
  return useMarketDataReadQuery({
    queryKey: ['portfolio-accounts'],
    queryFn: fetchPortfolioAccounts,
  })
}

export function usePortfolioDailyHistory(scope: PortfolioPerformanceScope = 'ALL') {
  return useReadModelSnapshotQuery({
    queryKey: ['portfolio-daily-history', ...(scope === 'ALL' ? [] : [scope])],
    fetch: (options) => fetchPortfolioDailyHistory({ ...options, scope }),
    staleTime: DEFAULT_QUERY_STALE_TIME_MS,
  })
}

export function usePortfolioReturns(scope: PortfolioPerformanceScope = 'ALL') {
  return useReadModelSnapshotQuery({
    queryKey: ['portfolio-returns', ...(scope === 'ALL' ? [] : [scope])],
    fetch: (options) => fetchPortfolioReturns({ ...options, scope }),
    staleTime: DEFAULT_QUERY_STALE_TIME_MS,
  })
}

export function usePortfolioAllocation() {
  return useMarketDataReadQuery({
    queryKey: ['portfolio-allocation'],
    queryFn: fetchPortfolioAllocation,
  })
}

export function usePortfolioAlerts() {
  const { language } = useI18n()
  return useReadModelSnapshotQuery({
    queryKey: ['portfolio-alerts', language],
    fetch: (options) => fetchPortfolioAlerts(language, options),
  })
}

export function usePortfolioContributionPlan(
  amountPln: string | null,
  revision = 0,
  { equitiesTargetWeightPct }: { equitiesTargetWeightPct?: string | null } = {},
) {
  return useMarketDataReadQuery({
    queryKey: ['portfolio-allocation-contribution-plan', amountPln ?? '', revision, equitiesTargetWeightPct ?? 'BASE'],
    queryFn: () => fetchPortfolioContributionPlan(amountPln ?? '', { equitiesTargetWeightPct }),
    enabled: amountPln != null,
    staleTime: 0,
    placeholderData: undefined,
  })
}

export function usePortfolioManualContributionPreview() {
  return useMutation({
    mutationFn: (payload: ManualContributionPreviewPayload) => previewPortfolioManualContribution(payload),
  })
}

export function usePortfolioAuditEvents({ limit = 12, category }: { limit?: number; category?: string } = {}) {
  return useQuery({
    queryKey: ['portfolio-audit-events', limit, category ?? 'ALL'],
    queryFn: () => fetchPortfolioAuditEvents({ limit, category }),
  })
}

export function useReadModelCacheSnapshots() {
  return useQuery({
    queryKey: ['portfolio-read-model-cache'],
    queryFn: fetchReadModelCacheSnapshots,
  })
}

export function useMarketDataSnapshots() {
  return useQuery({
    queryKey: MARKET_DATA_SNAPSHOTS_QUERY_KEY,
    queryFn: ({ signal }) => fetchMarketDataSnapshots(signal),
    staleTime: LIVE_QUERY_STALE_TIME_MS,
  })
}

function useReadModelSnapshotQuery<T>(options: {
  queryKey: QueryKey
  fetch: (options: ReadModelReadOptions) => Promise<ReadModelResponse<T>>
  staleTime?: number
}) {
  const queryClient = useQueryClient()
  const query = useMarketDataReadQuery({
    queryKey: options.queryKey,
    staleTime: options.staleTime ?? LIVE_QUERY_STALE_TIME_MS,
    // Snapshots belong to this exact scope/locale. Same-key refreshes retain
    // their cache, but a new key must not inherit another selection's values.
    placeholderData: undefined,
    queryFn: async (signal) => {
      const preview = await options.fetch({ preferCached: true, signal })
      if (!preview.snapshot?.refreshRequired) return preview
      if (!signal?.aborted) queryClient.setQueryData(options.queryKey, preview)
      return options.fetch({ signal })
    },
  })
  return { ...query, data: query.data?.value, snapshot: query.data?.snapshot }
}

function useMarketDataReadQuery<T>(options: {
  queryKey: QueryKey
  queryFn: (signal?: AbortSignal) => Promise<T>
  enabled?: boolean
  staleTime?: number
  placeholderData?: UseQueryOptions<T>['placeholderData']
}) {
  const queryClient = useQueryClient()
  return useQuery({
    staleTime: LIVE_QUERY_STALE_TIME_MS,
    ...options,
    queryFn: async ({ signal }) => {
      const finishRead = beginMarketDataRead(queryClient)
      try {
        return await options.queryFn(signal)
      } finally {
        await finishRead()
      }
    },
  })
}

function beginMarketDataRead(queryClient: QueryClient) {
  let reads = marketDataReads.get(queryClient)
  if (!reads) {
    reads = { active: 0, generation: 0 }
    marketDataReads.set(queryClient, reads)
  }
  const batch = reads
  batch.active++
  batch.generation++

  return async () => {
    batch.active--
    if (batch.active > 0) return

    // Read the final diagnostics once all concurrent valuation/analytics reads
    // settle, including failures. Cancel an older diagnostics response first.
    const generation = batch.generation
    await queryClient.cancelQueries({ queryKey: MARKET_DATA_SNAPSHOTS_QUERY_KEY })
    if (batch.active > 0 || batch.generation !== generation) return
    batch.diagnostics = queryClient.invalidateQueries({
      queryKey: MARKET_DATA_SNAPSHOTS_QUERY_KEY,
      refetchType: 'active',
    })
  }
}
