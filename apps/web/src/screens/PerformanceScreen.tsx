import { useSearchParams } from 'react-router-dom'
import type { PortfolioPerformanceScope } from '../api/read-model'
import { ReadModelSnapshotStatus } from '../components/ReadModelSnapshotStatus'
import { useLayoutEffect, useMemo, useRef } from 'react'
import { PageHeader } from '../components/layout'
import { EmptyState, ErrorState, FadeIn, LoadingState, RefreshIndicator, SegmentedControl, StatCard, TabBar } from '../components/ui'
import { useBackgroundRefreshing } from '../hooks/use-background-refreshing'
import { usePortfolioDailyHistory, usePortfolioOverview, usePortfolioReturns } from '../hooks/use-read-model'
import { usePortfolioBenchmarkSettings } from '../hooks/use-write-model'
import { missingDataLabel } from '../lib/availability'
import { resolveBenchmarkOrder } from '../lib/benchmarks'
import { formatCurrencyPln } from '../lib/format'
import { useI18n } from '../lib/i18n'
import { t } from '../lib/messages'
import { cashComplete, hasReliableReturns, periodAvailable } from '../lib/valuation'
import {
  BenchmarkGaps,
  ChartsTab,
  filterByPeriod,
  findReturnPeriod,
  formatReturn,
  returnChange,
  ReturnsTab,
  seriesForUnit,
  PERIODS,
  periodToReturnKey,
} from './performance/PerformanceScreenSections'
import type { Period, Tab, Unit } from './performance/PerformanceScreenSections'

export function PerformanceScreen() {
  const { language } = useI18n()
  const [params, setParams] = useSearchParams()
  const scope: PortfolioPerformanceScope = option(params.get('scope'), ['ALL', 'EQUITIES', 'BONDS'] as const, 'ALL')
  const period = option<Period>(params.get('period'), PERIODS, '1Y')
  const requested = option<Tab>(params.get('tab'), ['value', 'returns', 'benchmarks', 'allocation'], 'value')
  const tab = requested === 'allocation' && scope !== 'ALL' ? 'value' : requested
  const unit = option<Unit>(params.get('unit'), tab === 'value' ? ['PLN', 'USD', 'AU'] : ['PLN', 'USD'], 'PLN')
  function choose(key: string, value: string) {
    const next = new URLSearchParams(params)
    next.set(key, value)
    if (key === 'scope' && value !== 'ALL' && requested === 'allocation') next.set('tab', 'value')
    if (key === 'tab' && value !== 'value' && unit === 'AU') next.set('unit', 'PLN')
    setParams(next, { replace: true })
  }
  const unitViewportRef = useRef<UnitViewportSnapshot | null>(null)

  const overviewQuery = usePortfolioOverview()
  const historyQuery = usePortfolioDailyHistory(scope)
  const returnsQuery = usePortfolioReturns(scope)
  const benchmarkSettingsQuery = usePortfolioBenchmarkSettings()
  const isRefreshing = useBackgroundRefreshing([overviewQuery, historyQuery, returnsQuery])

  const allPoints = useMemo(() => historyQuery.data?.points ?? [], [historyQuery.data?.points])
  const allPeriods = useMemo(() => returnsQuery.data?.periods ?? [], [returnsQuery.data?.periods])
  const selected = findReturnPeriod(allPeriods, periodToReturnKey(period))
  const filteredPoints = useMemo(() => filterByPeriod(allPoints, period, selected), [allPoints, period, selected])
  const latest = filteredPoints.at(-1) ?? allPoints.at(-1)
  const valueState = scope === 'ALL' && overviewQuery.data
    ? overviewQuery.data.valuationState
    : historyQuery.data?.valuationState
  const inputsComplete = hasReliableReturns(historyQuery.data, returnsQuery.data)
  const returnsDisplayAvailable = periodAvailable(inputsComplete, selected)
  const overview = scope === 'ALL' ? overviewQuery.data : undefined
  const incompleteCash = overview && !cashComplete(overview)
  const lastValue = incompleteCash ? (overview.activeHoldingCount ? overview.investedCurrentValuePln : null)
    : overview?.totalCurrentValuePln ?? (historyQuery.data?.missingFxTransactions ? null : latest?.totalCurrentValuePln)
  const benchmarkOrder = useMemo(() => resolveBenchmarkOrder(benchmarkSettingsQuery.data), [benchmarkSettingsQuery.data])
  const pinnedBenchmarkKeys = useMemo(
    () => benchmarkSettingsQuery.data?.pinnedKeys ?? [],
    [benchmarkSettingsQuery.data?.pinnedKeys],
  )
  const customBenchmarkLabels = useMemo(
    () =>
      Object.fromEntries(
        (benchmarkSettingsQuery.data?.customBenchmarks ?? []).map((benchmark) => [benchmark.key, benchmark.label]),
      ),
    [benchmarkSettingsQuery.data?.customBenchmarks],
  )

  const series = seriesForUnit(unit)

  const hasHistory = allPoints.length > 0
  const hasReturns = allPeriods.length > 0

  function handleRetry() {
    void Promise.all([historyQuery.refetch(), returnsQuery.refetch(), benchmarkSettingsQuery.refetch()])
  }

  function handleUnitChange(nextUnit: Unit) {
    if (nextUnit === unit) return

    const focusedElement = document.activeElement instanceof HTMLElement ? document.activeElement : null
    const scrollContainer = focusedElement?.closest<HTMLElement>('main') ?? document.querySelector<HTMLElement>('main')
    unitViewportRef.current = {
      focusedElement,
      scrollContainer,
      scrollTop: scrollContainer?.scrollTop ?? 0,
      windowScrollX: window.scrollX,
      windowScrollY: window.scrollY,
    }
    choose('unit', nextUnit)
  }

  useLayoutEffect(() => {
    const snapshot = unitViewportRef.current
    if (!snapshot) return
    unitViewportRef.current = null
    const {
      focusedElement,
      scrollContainer,
      scrollTop,
      windowScrollX,
      windowScrollY,
    } = snapshot

    function restoreViewport() {
      if (scrollContainer?.isConnected) {
        scrollContainer.scrollTop = scrollTop
      }
      if (window.scrollX !== windowScrollX || window.scrollY !== windowScrollY) {
        window.scrollTo(windowScrollX, windowScrollY)
      }
      if (focusedElement?.isConnected && document.activeElement !== focusedElement) {
        focusedElement.focus({ preventScroll: true })
      }
    }

    restoreViewport()
    let settledFrame = 0
    const layoutFrame = window.requestAnimationFrame(() => {
      restoreViewport()
      settledFrame = window.requestAnimationFrame(restoreViewport)
    })
    return () => {
      window.cancelAnimationFrame(layoutFrame)
      window.cancelAnimationFrame(settledFrame)
    }
  }, [unit])

  if (scope === 'ALL' && (historyQuery.isLoading || returnsQuery.isLoading) && !hasHistory && !hasReturns) {
    return (
      <>
        <PageHeader title={t('performance.title')} />
        <LoadingState
          title={t('performance.loadingTitle')}
          description={t('performance.loadingDescription')}
          blocks={4}
        />
      </>
    )
  }

  if (scope === 'ALL' && historyQuery.isError && returnsQuery.isError && !hasHistory && !hasReturns) {
    return (
      <>
        <PageHeader title={t('performance.title')} />
        <ErrorState
          title={t('performance.errorTitle')}
          description={t('performance.errorDescription')}
          onRetry={handleRetry}
        />
      </>
    )
  }

  if (scope === 'ALL' && !historyQuery.isLoading && !returnsQuery.isLoading && !hasHistory && !hasReturns) {
    return (
      <>
        <PageHeader title={t('performance.title')} />
        <EmptyState
          title={t('performance.emptyTitle')}
          description={t('performance.emptyDescription')}
          action={{ label: t('performance.emptyAction'), to: '/transactions' }}
        />
      </>
    )
  }

  return (
    <>
      <PageHeader title={t('performance.title')}>
        <RefreshIndicator active={isRefreshing} />
      </PageHeader>
      <ReadModelSnapshotStatus label={language === 'pl' ? 'Historia' : 'History'} snapshot={historyQuery.snapshot} isFetching={historyQuery.isFetching} isError={historyQuery.isError} onRetry={() => void historyQuery.refetch()} />
      <ReadModelSnapshotStatus label={language === 'pl' ? 'Zwroty' : 'Returns'} snapshot={returnsQuery.snapshot} isFetching={returnsQuery.isFetching} isError={returnsQuery.isError} onRetry={() => void returnsQuery.refetch()} />

      <FadeIn>
      <div className="analysis-tools">
        <SegmentedControl options={PERIODS.map(value => ({ value, label: value === '1Y' ? t('ui.year') : value }))}
          value={period} onChange={value => choose('period', value)} ariaLabel={t('performanceSections.chartPeriodLabel')} />
        <SegmentedControl options={[
          { value: 'ALL', label: t('performance.scopeAll') },
          { value: 'EQUITIES', label: t('performance.scopeEquities') },
          { value: 'BONDS', label: t('performance.scopeBonds') },
        ]} value={scope} onChange={value => choose('scope', value)} ariaLabel={t('performance.scopeLabel')} />
      </div>
      <TabBar<Tab> tabs={[
        { value: 'value', label: t('ui.amount') },
        { value: 'returns', label: t('performance.tabReturns') },
        { value: 'benchmarks', label: t('ui.benchmarks') },
        ...(scope === 'ALL' ? [{ value: 'allocation' as const, label: t('ui.allocation') }] : []),
      ]} value={tab} onChange={value => choose('tab', value)} ariaLabel={t('performance.workspaceLabel')} idBase="performance-workspace" />
      {tab !== 'allocation' && <div className="mb-2">
        <SegmentedControl<Unit> options={[
          { value: 'PLN', label: 'PLN' }, { value: 'USD', label: 'USD' },
          ...(tab === 'value' ? [{ value: 'AU' as const, label: t('performanceSections.gold') }] : []),
        ]} value={unit} onChange={handleUnitChange}
          ariaLabel={t(tab === 'value' ? 'performanceSections.chartUnitLabel' : 'performanceSections.performanceCurrency')} />
      </div>}
      <section role="tabpanel" className="analysis-panel" id={'performance-workspace-panel-' + tab} aria-labelledby={'performance-workspace-tab-' + tab}>
        {(tab !== 'returns' || hasHistory) && <ChartsTab historyQuery={historyQuery} scope={scope} points={filteredPoints}
          tab={tab} returnsDisplayAvailable={returnsDisplayAvailable} unit={unit} series={series} benchmarkOrder={benchmarkOrder}
          pinnedBenchmarkKeys={pinnedBenchmarkKeys} customBenchmarkLabels={customBenchmarkLabels} />}
        {tab === 'benchmarks' && <BenchmarkGaps selectedBenchmarkPeriod={selected} returnsDisplayAvailable={returnsDisplayAvailable} />}
        {tab === 'returns' && <ReturnsTab returnsQuery={returnsQuery} scope={scope} returnsDisplayAvailable={inputsComplete} period={period} />}
      </section>
      <div className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-3">
        <StatCard
          label={t(incompleteCash ? 'ui.investedOnly' : valueState === 'BOOK_ONLY' ? 'ui.book' : valueState === 'PARTIALLY_VALUED' ? 'ui.partial' : 'performance.latestValue')}
          value={lastValue != null ? formatCurrencyPln(lastValue) : missingDataLabel(language)}
          subtitle={!overviewQuery.data && !latest ? t('performance.noDataSubtitle') : undefined}
        />
        <StatCard label="PLN MWRR"
          value={formatReturn(selected?.nominalPln?.moneyWeightedReturn, returnsDisplayAvailable, language)}
          change={returnChange(selected?.nominalPln?.moneyWeightedReturn, returnsDisplayAvailable)} />
        <StatCard label="PLN TWR"
          value={formatReturn(selected?.nominalPln?.timeWeightedReturn, returnsDisplayAvailable, language)}
          change={returnChange(selected?.nominalPln?.timeWeightedReturn, returnsDisplayAvailable)} />
      </div>
      <p className="my-4 max-w-4xl text-sm text-ui-text-secondary">{t(scope === 'ALL' ? 'performance.returnMethodHint' : 'performance.scopeMethodHint')}</p>
      </FadeIn>
    </>
  )
}

interface UnitViewportSnapshot {
  focusedElement: HTMLElement | null
  scrollContainer: HTMLElement | null
  scrollTop: number
  windowScrollX: number
  windowScrollY: number
}

function option<T extends string>(raw: string | null, valid: readonly T[], fallback: T): T {
  return valid.find(value => value === raw) ?? fallback
}
