import { useQueryClient } from '@tanstack/react-query'
import { useI18n } from '../lib/i18n'
import { labelPortfolioValuationBasis } from '../lib/portfolio-presentation'
import { Modal } from './ui/Modal'
import { btnSecondary } from '../lib/styles'
import { refetchActiveView, usePortfolioAlerts, usePortfolioDailyHistory, usePortfolioReturns } from '../hooks/use-read-model'
import type { ReadModelResponse } from '../api/read-model'
import { useSyncExternalStore, useMemo, useState, type ReactNode } from 'react'
import { useLocalRefreshIndicator } from '../hooks/use-background-refreshing'
import { useMarketDataSnapshots, usePortfolioOverview } from '../hooks/use-read-model'
import { formatDate, formatDateTime, formatNumber } from '../lib/format'
import { formatMessage, t } from '../lib/messages'
import {
  summarizeMarketDataProvenance,
  type MarketDataProvenanceSummary,
  type MarketProvenanceStatus,
} from '../lib/market-data-provenance'

export function MarketDataStatusBar() {
  const snapshotsQuery = useMarketDataSnapshots()
  const isRefreshing = useLocalRefreshIndicator(snapshotsQuery.isFetching)
  // Follow the valuation already loaded by the page without starting valuation
  // requests on routes that only need market-data diagnostics.
  const overviewQuery = usePortfolioOverview({ enabled: false })
  const summary = useMemo(
    () => summarizeMarketDataProvenance(
      Array.isArray(snapshotsQuery.data) ? snapshotsQuery.data : [],
      overviewQuery.data?.valuationState,
    ),
    [snapshotsQuery.data, overviewQuery.data?.valuationState],
  )
  const [open, setOpen] = useState(false)
  const { localeTag } = useI18n()
  const overview = overviewQuery.data
  const snapshot = overview?.valuationSnapshot
  const state = overview?.valuationState
  // Read only active analytical views, including cached responses with a failed refresh.
  // Subscribing to the cache avoids triggering these requests before the page needs them.
  const cache = useQueryClient().getQueryCache()
  const analyticsFailed = useSyncExternalStore(listener => cache.subscribe(listener), () =>
    cache.findAll({ type: 'active' }).some(({ queryKey, state }) =>
      ['portfolio-daily-history', 'portfolio-returns', 'portfolio-alerts'].includes(String(queryKey[0])) &&
      (state.status === 'error' || (state.data as ReadModelResponse<unknown> | undefined)?.snapshot?.refreshFailed === true)))
  const failed = analyticsFailed || overviewQuery.isError || snapshot?.refreshFailed || snapshotsQuery.isError
  const status = failed ? t('dashboard.dataRefreshFailed')
    : state === 'BOOK_ONLY' ? t('ui.book')
    : state === 'PARTIALLY_VALUED' ? t('ui.partial')
    : state === 'STALE' || snapshot?.refreshRequired ? t('ui.stale')
    : summary && summary.status !== 'FRESH' ? statusLabel(summary.status)
    : state === 'MARK_TO_MARKET' ? t('ui.market')
    : summary ? statusLabel(summary.status) : t('dashboard.dataStatus')
  const good = !failed && state === 'MARK_TO_MARKET' && !snapshot?.refreshRequired && (!summary || summary.status === 'FRESH')
  const time = snapshot?.generatedAt
    ? new Date(snapshot.generatedAt).toLocaleTimeString(localeTag, { hour: '2-digit', minute: '2-digit', hour12: false })
    : overview?.asOf

  return <>
    <button className="freshness" type="button" aria-expanded={open} aria-haspopup="dialog"
      onClick={() => setOpen(true)}>
      {status !== t('dashboard.dataStatus') && <span className="sr-only">{t('dashboard.dataStatus')}</span>}
      <span aria-hidden="true" className={good ? 'text-ui-positive' : state || failed ? 'text-ui-highlight' : 'text-ui-text-muted'}>●</span>
      {status}{time && <time dateTime={snapshot?.generatedAt ?? overview?.asOf}>{time}</time>}
    </button>
    {open && <Modal open onClose={() => setOpen(false)} title={t('dashboard.dataStatus')} size="xl">
      <FreshnessDetails />
      {summary && <MarketDataStatusBarContent summary={summary} isRefreshing={isRefreshing} />}
    </Modal>}
  </>
}

function FreshnessDetails() {
  const { language } = useI18n()
  const client = useQueryClient()
  const overview = usePortfolioOverview()
  const history = usePortfolioDailyHistory()
  const returns = usePortfolioReturns()
  const alerts = usePortfolioAlerts()
  const snapshot = overview.data?.valuationSnapshot
  const failed = overview.isError || snapshot?.refreshFailed
  const items = [
    { label: t('dashboard.dataValuation'), query: overview, snapshot },
    { label: t('dashboard.dataHistory'), query: history, snapshot: history.snapshot },
    { label: t('dashboard.dataReturns'), query: returns, snapshot: returns.snapshot },
    { label: t('dashboard.dataAlerts'), query: alerts, snapshot: alerts.snapshot },
  ]
  return (
    <div className="mb-4 space-y-3 text-sm">
      {overview.data && <p>{t('dashboard.valuationUpdatedAt')} {snapshot ? formatDateTime(snapshot.generatedAt) : overview.data.asOf} · {labelPortfolioValuationBasis(overview.data.valuationState, language)}</p>}
      {failed ? <p role="status" className="text-ui-highlight">{t(snapshot?.fromCache || overview.isError ? 'dashboard.savedValuationRefreshFailed' : 'dashboard.valuationRefreshFailed')}</p>
        : snapshot?.fromCache && overview.isFetching && <p>{t('dashboard.refreshingSavedValuation')}</p>}
      <dl>
        {items.map(item => <div key={item.label} className="flex flex-wrap justify-between gap-2 py-2">
          <dt>{item.label}</dt>
          <dd className="text-ui-text-secondary">
            {item.snapshot?.generatedAt && <time dateTime={item.snapshot.generatedAt}>{formatDateTime(item.snapshot.generatedAt)}</time>}
            {item.query.isError || item.snapshot?.refreshFailed
              ? <button className="ml-2 text-ui-highlight" onClick={() => void item.query.refetch()}>{t('common.retry')} · {item.label}</button>
              : item.query.isFetching ? t('common.refreshing') : !item.snapshot?.generatedAt && t('dashboard.dataTimestampUnavailable')}
          </dd>
        </div>)}
      </dl>
      <button className={btnSecondary} onClick={() => void refetchActiveView(client)}>{t('ui.refresh')}</button>
    </div>
  )
}

export function MarketDataStatusBarContent({
  summary,
  isRefreshing = false,
}: {
  summary: MarketDataProvenanceSummary
  isRefreshing?: boolean
}) {
  return (
    <section
      aria-label={t('marketStatus.ariaLabel')}
      className="border-b border-ui-border bg-ui-surface"
      data-testid="market-data-status-bar"
    >
      <div className="mx-auto flex max-w-[100rem] flex-wrap items-center gap-x-4 gap-y-1.5 px-4 py-2 text-xs text-ui-text-muted sm:px-5 lg:px-8">
        <strong className="font-semibold text-ui-text">{t('marketStatus.title')}</strong>
        <span>{formatMessage(t('marketStatus.datasets'), { count: summary.datasetCount })}</span>
        <dl className="contents">
          <DataPoint label={t('marketStatus.source')} value={formatSources(summary.sources)} />
          <DataPoint label={t('marketStatus.observed')}>
            <time dateTime={summary.observedAt ?? undefined}>{formatTemporal(summary.observedAt)}</time>
          </DataPoint>
          <DataPoint label={t('marketStatus.retrieved')}>
            <time dateTime={summary.retrievedAt ?? undefined}>{formatDateTime(summary.retrievedAt)}</time>
          </DataPoint>
          <DataPoint label={t('marketStatus.coverage')}>
            <Coverage from={summary.coverageFrom} to={summary.coverageTo} />
          </DataPoint>
          <DataPoint label={t('marketStatus.currency')} value={compact(summary.currencies)} />
          <DataPoint label={t('marketStatus.unit')} value={formatUnitScales(summary.unitScales)} />
          <DataPoint label={t('marketStatus.adjustment')} value={formatAdjustments(summary.adjustments)} />
          <DataPoint label={t('marketStatus.status')}>
            <span
              aria-live="polite"
              className={`rounded-ui-pill px-2 py-0.5 font-semibold ${statusClass(summary.status)}`}
            >
              {statusLabel(summary.status)}
            </span>
          </DataPoint>
        </dl>
        {summary.refreshFailureCount > 0 ? (
          <span className="font-medium text-ui-danger">
            {formatMessage(t('marketStatus.refreshFailures'), { count: summary.refreshFailureCount })}
          </span>
        ) : null}
        {isRefreshing ? (
          <span role="status" className="font-medium text-ui-action">{t('marketStatus.refreshing')}</span>
        ) : null}
      </div>
    </section>
  )
}

function DataPoint({ label, value, children }: { label: string; value?: string; children?: ReactNode }) {
  return (
    <div className="flex flex-wrap items-baseline gap-1">
      <dt>{label}:</dt>
      <dd className="font-medium text-ui-text-secondary">{children ?? (value || t('marketStatus.notReported'))}</dd>
    </div>
  )
}

function Coverage({ from, to }: { from: string | null; to: string | null }) {
  if (!from && !to) return <>{t('marketStatus.notReported')}</>
  if (from === to || !from || !to) {
    const value = from ?? to!
    return <time dateTime={value}>{formatDate(value)}</time>
  }
  return (
    <>
      <time dateTime={from}>{formatDate(from)}</time>
      {'–'}
      <time dateTime={to}>{formatDate(to)}</time>
    </>
  )
}

function formatTemporal(value: string | null) {
  return value?.includes('T') ? formatDateTime(value) : formatDate(value)
}

function formatSources(values: string[]) {
  return compact(values.map((value) => value === 'YAHOO_FINANCE' ? 'Yahoo Finance' : humanize(value)))
}

function formatAdjustments(values: string[]) {
  return compact(values.map((value) => {
    switch (value) {
      case 'RAW': return t('marketStatus.adjustmentRaw')
      case 'SPLIT_ADJUSTED': return t('marketStatus.adjustmentSplit')
      case 'TOTAL_RETURN': return t('marketStatus.adjustmentTotalReturn')
      default: return humanize(value)
    }
  }))
}

function formatUnitScales(values: number[]) {
  return values.length > 0 ? values.map((value) => `×${formatNumber(value, { maximumFractionDigits: 4 })}`).join(', ') : ''
}

function compact(values: string[]) {
  if (values.length <= 3) return values.join(', ')
  return `${values.slice(0, 3).join(', ')} +${values.length - 3}`
}

function humanize(value: string) {
  return value.trim().toLowerCase().replaceAll('_', ' ').replace(/^./, (letter) => letter.toUpperCase())
}

function statusLabel(status: MarketProvenanceStatus) {
  const labels = {
    FRESH: t('marketStatus.fresh'),
    PARTIAL: t('marketStatus.partial'),
    STALE: t('marketStatus.stale'),
    ERROR: t('marketStatus.error'),
    UNKNOWN: t('marketStatus.unknown'),
  } satisfies Record<MarketProvenanceStatus, string>
  return labels[status]
}

function statusClass(status: MarketProvenanceStatus) {
  switch (status) {
    case 'FRESH': return 'bg-ui-positive/15 text-ui-positive'
    case 'PARTIAL':
    case 'STALE': return 'bg-ui-highlight/15 text-ui-highlight'
    case 'ERROR': return 'bg-ui-danger/15 text-ui-danger'
    case 'UNKNOWN': return 'bg-ui-surface-raised text-ui-text-muted'
  }
}
