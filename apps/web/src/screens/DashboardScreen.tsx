import { PageHeader } from '../components/layout'
import { useMemo } from 'react'
import { Link, useSearchParams } from 'react-router-dom'
import type { PortfolioOverview } from '../api/read-model'
import { PortfolioValueChart } from '../components/charts'
import { SegmentedControl } from '../components/ui'
import { useTransactions } from '../hooks/use-write-model'
import { formatCurrencyPln, formatDate, formatPercent, formatSignedCurrencyPln } from '../lib/format'
import { formatBalance, labelPortfolioValuationBasis } from '../lib/portfolio-presentation'
import { useI18n } from '../lib/i18n'
import { btnPrimary, btnSecondary } from '../lib/styles'
import { usePortfolioDay } from '../lib/portfolio-day'
import { filterByPeriod } from './performance/periods'
import { PortfolioAlertsPanel } from '../components/PortfolioAlertsPanel'
import { StaleMarketDataAlert } from '../components/StaleMarketDataAlert'
import { EmptyState, ErrorState, LoadingState } from '../components/ui'
import { useStaleMarketDataAlert } from '../hooks/use-stale-market-data-alert'
import { usePortfolioAlerts, usePortfolioAllocation, usePortfolioOverview, usePortfolioDailyHistory, usePortfolioReturns } from '../hooks/use-read-model'
import { t } from '../lib/messages'
import { appRoutes } from '../lib/routes'
import { cashComplete, hasReliableGain, hasReliableReturns, periodAvailable } from '../lib/valuation'
import { DashboardTargetDriftCard, TargetStatus } from './dashboard/DashboardSections'
import { ActivityList, splitActivity } from './dashboard/ActivityList'

export function DashboardScreen() {
  const overviewQuery = usePortfolioOverview()
  const overview = overviewQuery.data

  function handleRetry() {
    void overviewQuery.refetch()
  }

  if (overviewQuery.isLoading) {
    return (
      <>
        <PageHeader title={t('dashboard.title')} />
        <LoadingState
          title={t('dashboard.loadingTitle')}
          description={t('dashboard.loadingDescription')}
          blocks={4}
        />
      </>
    )
  }

  if (overviewQuery.isError && !overview) {
    return (
      <>
        <PageHeader title={t('dashboard.title')} />
        <ErrorState
          title={t('dashboard.errorTitle')}
          description={t('dashboard.errorDescription')}
          onRetry={handleRetry}
        />
      </>
    )
  }

  if (!overview) {
    return (
      <>
        <PageHeader title={t('dashboard.title')} />
        <EmptyState
          title={t('dashboard.welcomeTitle')}
          description={t('dashboard.welcomeDescription')}
          action={{ label: t('dashboard.welcomeAction'), to: appRoutes.portfolio.accounts }}
        />
      </>
    )
  }

  // Mount analytics only once the headline valuation can be displayed. This also
  // works with a saved preview while its live refresh is still running.
  return <DashboardContent overview={overview} />
}

function DashboardContent({ overview }: { overview: PortfolioOverview }) {
  const { language } = useI18n()
  const day = usePortfolioDay()
  const [params, setParams] = useSearchParams()
  const selected = params.get('period')
  const range = selected === 'YTD' || selected === 'MAX' ? selected : '1Y'
  const history = usePortfolioDailyHistory()
  const returns = usePortfolioReturns()
  const allocation = usePortfolioAllocation()
  const alerts = usePortfolioAlerts()
  const stale = useStaleMarketDataAlert()
  const transactions = useTransactions()
  const { recent, upcoming } = useMemo(() => splitActivity(transactions.data ?? [], day), [transactions.data, day])
  const period = returns.data?.periods.find(item => item.key === (range === '1Y' ? 'ONE_YEAR' : range))
  const points = useMemo(() => {
    const all = history.data?.points ?? []
    return filterByPeriod(all, range, period)
  }, [history.data, period, range])
  const hasMarket = periodAvailable(hasReliableReturns(history.data, returns.data), period)
  const breakdown = hasMarket ? period?.breakdown : undefined
  const twr = hasMarket ? period?.nominalPln?.timeWeightedReturn : null
  const result = history.data?.calendarDayResult
  const daily = result?.status === 'AVAILABLE' ? result.amountPln : null
  const savedDay = result?.until !== day || history.isError || history.snapshot?.refreshFailed || history.snapshot?.refreshRequired
  const closeChange = overview.previousCloseComplete && overview.valuationState === 'MARK_TO_MARKET' ? overview.dailyChangePln : null
  const isBook = overview.valuationState === 'BOOK_ONLY'
  const missingCash = !cashComplete(overview)
  const value = missingCash ? (overview.activeHoldingCount ? overview.investedCurrentValuePln : null)
    : isBook ? overview.totalBookValuePln : overview.totalCurrentValuePln
  const last = points.at(-1)
  const differentBasis = last && (last.date !== overview.asOf || formatCurrencyPln(last.totalCurrentValuePln) !== formatCurrencyPln(value))
  const actualFrom = period?.from ?? points[0]?.date
  const actualUntil = period?.until ?? points.at(-1)?.date
  const attention = (alerts.data ?? []).filter(a => a.type !== 'MARKET_DATA_STALE' || !stale.alert)

  if (overview.accountCount === 0 && transactions.data?.length === 0) {
    return <section className="mx-auto max-w-xl py-12">
      <h2 className="mb-6 text-3xl font-semibold">{t('dashboard.welcomeTitle')}</h2>
      <div className="flex flex-wrap gap-3">
        <Link className={btnPrimary} to={appRoutes.portfolio.accounts}>{t('ui.create')}</Link>
        <Link className={btnSecondary} to={appRoutes.data.transfer}>{t('ui.load')}</Link>
      </div>
    </section>
  }

  return (
    <div className="dashboard">
      <section className="balance">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2>{t(missingCash ? 'ui.investedOnly' : isBook ? 'ui.book' : overview.valuationState === 'PARTIALLY_VALUED' ? 'ui.partial' : overview.valuationState === 'STALE' ? 'ui.stale' : 'ui.value')}</h2>
          <div className="mobile-target"><TargetStatus allocation={allocation.isError ? undefined : allocation.data} /></div>
        </div>
        <strong>{formatCurrencyPln(value)}</strong>
        {missingCash && <p className="text-sm text-ui-highlight">{t('accountsScreen.cash')} {formatBalance(overview, 'cash')}</p>}
        <details className="rounded-lg">
          <summary className={tone(daily)}>
            {daily == null ? t(history.isLoading ? 'ui.dayLoading' : 'ui.dayUnavailable') : <>
              <span>{formatSignedCurrencyPln(daily)}</span>
              {result?.percent != null && ' (' + formatPercent(result.percent, { signed: true }) + ')'}
              <span className="ml-2 text-sm text-ui-text-secondary">
                {savedDay ? t('ui.savedDay') + ' ' + formatDate(result?.until) : t('ui.day')}
              </span>
            </>}
            <span className="ml-2 text-ui-text-secondary" aria-hidden="true">ⓘ</span>
          </summary>
          <div className="max-w-xl space-y-2 py-2 text-sm text-ui-text-secondary">
            {daily == null && !history.isLoading && <p className="text-ui-highlight">{dayIssue(result?.status)}</p>}
            {result && <p>{formatDate(result.from)} – {formatDate(result.until)}</p>}
            <p>{t('ui.dayMethod')}</p>
            <p className="border-t border-ui-border pt-2 font-medium text-ui-text">
              {closeChange == null ? t('ui.closeMissing') : <>
                {t('ui.close')} · {formatDate(overview.asOf)} · <span>{formatSignedCurrencyPln(closeChange)}</span>
                {overview.dailyChangePct != null && ' (' + formatPercent(overview.dailyChangePct, { signed: true }) + ')'}
              </>}
            </p>
            <p>{t('ui.method')}</p>
          </div>
        </details>
      </section>
      <div className="overview-grid">
        <section className="trend">
          <div className="period-row">
            <div className="text-xs text-ui-text-secondary">
              {range === '1Y' && <p className="period-title">{t('ui.yearTitle')}</p>}
              {actualFrom && actualUntil && <span>{formatDate(actualFrom)} – {formatDate(actualUntil)}</span>}
            </div>
            <SegmentedControl options={[{ value: 'YTD', label: 'YTD' }, { value: '1Y', label: t('ui.year') }, { value: 'MAX', label: 'MAX' }]}
              ariaLabel={t('performanceSections.chartPeriodLabel')} value={range}
              onChange={period => setParams({ period }, { replace: true })} />
          </div>
          <dl className="results">
            <div><dt>{t('ui.result')}</dt><dd className={tone(breakdown?.netInvestmentResultPln)}>{formatSignedCurrencyPln(breakdown?.netInvestmentResultPln)}</dd></div>
            <div><dt>{t('ui.flows')}</dt><dd>{formatSignedCurrencyPln(breakdown?.netExternalFlowsPln)}</dd></div>
            <div className="wide-twr"><dt>{t('ui.twr')}</dt><dd className={tone(twr)}>{formatPercent(twr, { signed: true, scale: 100 })}</dd></div>
          </dl>
          {history.isLoading && !points.length ? <div className="h-56 animate-pulse rounded-xl bg-ui-surface" /> :
            history.isError && !points.length ? <ErrorState title={t('dashboardSections.historyUnavailable')} description={t('dashboardSections.historyErrorDescription')} onRetry={() => void history.refetch()} /> :
            history.data?.missingFxTransactions ? <p className="py-6 text-ui-highlight">{t('ui.missingRate')}</p> :
            points.length ? <>
              {!hasMarket && <p className="text-sm text-ui-highlight">{history.data!.valuationState === 'MARK_TO_MARKET' ? t('performanceSections.returnsUnavailableTitle') : labelPortfolioValuationBasis(history.data!.valuationState, language)}</p>}
              <PortfolioValueChart compact points={points} valueKey="totalCurrentValuePln" contributionsKey="netContributionsPln" unit="PLN" height={252} />
            </> : <p className="py-6 text-ui-text-secondary">{t('dashboardSections.noHistoryTitle')}</p>}
          {differentBasis && <p className="mt-2 text-xs text-ui-text-secondary">{t('ui.historyBasis')}</p>}
          <div className="flex flex-wrap items-center justify-between gap-2 text-sm">
            <span className="small-twr">{t('ui.twr')} <strong className={tone(twr)}>{formatPercent(twr, { signed: true, scale: 100 })}</strong></span>
            <Link className="ml-auto inline-flex min-h-11 items-center text-ui-action" to={appRoutes.performance + '?period=' + range}>{t('performance.title')} →</Link>
          </div>
        </section>
        <div className="overview-side">
          <DashboardTargetDriftCard allocation={allocation.data} isLoading={allocation.isLoading} isError={allocation.isError} onRetry={() => void allocation.refetch()} />
          {recent.length > 0 && <ActivityList kind="recent" rows={recent} />}
          {transactions.isError && <button className={btnSecondary} onClick={() => void transactions.refetch()}>{t('common.retry')}</button>}
          {transactions.data?.length === 0 && <Link to={appRoutes.transactions}>{t('layout.quickAddTransaction')}</Link>}
        </div>
        {upcoming.length > 0 && <ActivityList kind="upcoming" rows={upcoming} />}
      </div>
      <StaleMarketDataAlert alert={stale.alert} />
      <PortfolioAlertsPanel alerts={attention} isLoading={alerts.isLoading} isError={alerts.isError} onRetry={() => void alerts.refetch()} />
      <details className="my-4 text-sm text-ui-text-secondary">
        <summary>{t('ui.details')}</summary>
        <dl className="results">
          <div><dt>{t('accountsScreen.cash')}</dt><dd>{formatBalance(overview, 'cash')}</dd></div>
          <div><dt>{t('holdings.unrealizedPL')}</dt><dd>{formatSignedCurrencyPln(hasReliableGain(overview) ? overview.totalUnrealizedGainPln : null)}</dd></div>
          <div><dt>{t('dashboardSections.valuationBasis')}</dt><dd>{labelPortfolioValuationBasis(overview.valuationState, language)}</dd></div>
        </dl>
      </details>
    </div>
  )
}

function tone(value?: string | null) {
  return Number(value) > 0 ? 'text-ui-positive' : Number(value) < 0 ? 'text-ui-negative' : 'text-ui-text'
}

function dayIssue(status?: string) {
  switch (status) {
    case 'INSUFFICIENT_HISTORY': return t('ui.dayHistory')
    case 'MISSING_FX': return t('ui.dayFx')
    case 'UNSUPPORTED_CORRECTION': return t('ui.dayCorrection')
    case 'INCOMPLETE_VALUATION': return t('ui.dayCoverage')
    case 'STALE': return t('ui.dayStale')
    default: return t('ui.dayMissing')
  }
}
