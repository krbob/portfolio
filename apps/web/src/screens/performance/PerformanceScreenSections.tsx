import { useState } from 'react'
import type {
  BenchmarkComparison,
  DrawdownEpisode,
  PortfolioDailyHistoryPoint,
  PortfolioPerformanceScope,
  PortfolioDrawdowns,
  PortfolioReturnPeriod,
  PortfolioReturns,
  RollingReturnWindow,
} from '../../api/read-model'
import { AllocationTimeChart, BenchmarkChart, PortfolioPerformanceChart, PortfolioValueChart } from '../../components/charts'
import { ErrorState, InlineRefreshIndicator, StatePanel, SegmentedControl } from '../../components/ui'
import { usePortfolioDailyHistory, usePortfolioReturns } from '../../hooks/use-read-model'
import { missingDataLabel } from '../../lib/availability'
import { formatCurrencyPln, formatDate, formatNumber, formatPercent, formatSignedCurrencyPln, formatYearMonth } from '../../lib/format'
import { getActiveUiLanguage, useI18n, type UiLanguage } from '../../lib/i18n'
import { translateBenchmarkLabel } from '../../lib/labels'
import { formatMessage, t } from '../../lib/messages'
import { card, td, tdRight, th, thRight, tr } from '../../lib/styles'

export type Period = 'YTD' | '1Y' | '3Y' | '5Y' | 'MAX'
export type Unit = 'PLN' | 'USD' | 'AU'
export type Tab = 'charts' | 'returns'

export const PERIODS: Period[] = ['YTD', '1Y', '3Y', '5Y', 'MAX']
export const TABS = [
  { value: 'charts' as const, label: 'Charts' },
  { value: 'returns' as const, label: 'Returns' },
]

export function ChartsTab({
  scope = 'ALL',
  historyQuery,
  points,
  period,
  onPeriodChange,
  unit,
  onUnitChange,
  series,
  benchmarkOrder,
  pinnedBenchmarkKeys,
  customBenchmarkLabels,
}: {
  scope?: PortfolioPerformanceScope
  historyQuery: ReturnType<typeof usePortfolioDailyHistory>
  points: PortfolioDailyHistoryPoint[]
  period: Period
  onPeriodChange: (period: Period) => void
  unit: Unit
  onUnitChange: (u: Unit) => void
  series: ReturnType<typeof seriesForUnit>
  benchmarkOrder: string[]
  pinnedBenchmarkKeys: string[]
  customBenchmarkLabels?: Record<string, string>
}) {
  const [performanceCurrency, setPerformanceCurrency] = useState<'PLN' | 'USD'>('PLN')
  if (historyQuery.isLoading && points.length === 0) {
    return (
      <div className="space-y-4">
        <div className="h-[320px] animate-pulse rounded-xl border border-zinc-800 bg-zinc-950/70" />
        <div className="h-[200px] animate-pulse rounded-xl border border-zinc-800 bg-zinc-950/70" />
      </div>
    )
  }

  if (historyQuery.isError && points.length === 0) {
    return (
      <ErrorState
        title={t('performanceSections.chartsErrorTitle')}
        description={t('performanceSections.chartsErrorDescription')}
        onRetry={() => void historyQuery.refetch()}
      />
    )
  }

  if (points.length === 0) {
    return (
      <StatePanel
        eyebrow={t('performanceSections.chartsEmptyEyebrow')}
        title={t('performanceSections.chartsEmptyTitle')}
        description={t(scope === 'ALL' ? 'performanceSections.chartsEmptyDescription' : 'performance.scopeEmpty')}
      />
    )
  }

  const isRefreshing = historyQuery.isFetching && !historyQuery.isLoading

  return (
    <div className="space-y-4">
      <div className="flex flex-col gap-3 xl:flex-row xl:items-center xl:justify-between">
        <div className="flex items-center justify-between gap-3">
          <span className="text-sm font-medium text-zinc-400">{t('performanceSections.range')}</span>
          <SegmentedControl
            options={PERIODS.map((value) => ({ value, label: value }))}
            value={period}
            onChange={(value) => onPeriodChange(value as Period)}
            ariaLabel={t('performanceSections.chartPeriodLabel')}
          />
        </div>
        <InlineRefreshIndicator active={isRefreshing} />
      </div>

      <div className={card}>
        <PortfolioPerformanceChart
          points={points}
          height={340}
          currency={performanceCurrency}
          label={scope === 'ALL' ? undefined : t(scope === 'EQUITIES' ? 'performance.scopeEquities' : 'performance.scopeBonds')}
          headerControl={(
            <SegmentedControl
              options={[{ value: 'PLN', label: 'PLN' }, { value: 'USD', label: 'USD' }]}
              value={performanceCurrency}
              onChange={setPerformanceCurrency}
              ariaLabel={t('performanceSections.performanceCurrency')}
            />
          )}
        />
        {performanceCurrency === 'PLN' && !points.some((point) => point.portfolioPerformanceIndex != null) ? (
          <p className="text-sm text-zinc-400">{t('performance.noDataSubtitle')}</p>
        ) : null}
        {performanceCurrency === 'USD' && !points.some((point) => point.portfolioPerformanceIndexUsd != null) ? (
          <p className="text-sm text-zinc-400">{t('performanceSections.usdUnavailable')}</p>
        ) : null}
      </div>

      <div className={card}>
        <PortfolioValueChart
          points={points}
          valueKey={series.valueKey}
          contributionsKey={series.contributionsKey}
          unit={unit}
          height={360}
          title={scope === 'ALL' ? formatMessage(t('performanceSections.chartTitle'), { unit }) : `${t(scope === 'EQUITIES' ? 'performance.scopeEquities' : 'performance.scopeBonds')} (${unit})`}
          contributionsLabel={scope === 'ALL' ? undefined : t('performance.scopeNetFlows')}
          subtitle={scope === 'ALL' ? undefined : formatMessage(t('performance.scopeValueSubtitle'), { unit })}
          headerControl={(
            <div className="flex shrink-0 items-center justify-between gap-3">
              <span className="text-sm font-medium text-zinc-400">{t('performanceSections.unit')}</span>
              <SegmentedControl
                options={[
                  { value: 'PLN', label: 'PLN' },
                  { value: 'USD', label: 'USD' },
                  { value: 'AU', label: t('performanceSections.gold') },
                ]}
                value={unit}
                onChange={(value) => onUnitChange(value as Unit)}
                ariaLabel={t('performanceSections.chartUnitLabel')}
              />
            </div>
          )}
        />
      </div>

      <div className={card}>
        <BenchmarkChart
          points={points}
          currency={performanceCurrency}
          benchmarkOrder={benchmarkOrder}
          pinnedBenchmarkKeys={pinnedBenchmarkKeys}
          customBenchmarkLabels={customBenchmarkLabels}
        />
      </div>

      {scope === 'ALL' ? <div className={card}>
        <AllocationTimeChart points={points} />
      </div> : null}
    </div>
  )
}

export function ReturnsTab({
  scope = 'ALL',
  returnsQuery,
  returnsDisplayAvailable,
  period,
  onPeriodChange,
}: {
  scope?: PortfolioPerformanceScope
  returnsQuery: ReturnType<typeof usePortfolioReturns>
  returnsDisplayAvailable: boolean
  period: Period
  onPeriodChange: (period: Period) => void
}) {
  const data = returnsQuery.data
  const [returnsMode, setReturnsMode] = useState<'nominal' | 'real'>('nominal')

  if (returnsQuery.isLoading) {
    return (
      <div className="space-y-3">
        <div className="h-32 animate-pulse rounded-xl border border-zinc-800 bg-zinc-950/70" />
        <div className="h-64 animate-pulse rounded-xl border border-zinc-800 bg-zinc-950/70" />
      </div>
    )
  }

  if (returnsQuery.isError && !data) {
    return (
      <ErrorState
        title={t('performanceSections.returnsErrorTitle')}
        description={t('performanceSections.returnsErrorDescription')}
        onRetry={() => void returnsQuery.refetch()}
      />
    )
  }

  if (!data || data.periods.length === 0) {
    return (
      <StatePanel
        eyebrow={t('performanceSections.returnsEmptyEyebrow')}
        title={t('performanceSections.returnsEmptyTitle')}
        description={t(scope === 'ALL' ? 'performanceSections.returnsEmptyDescription' : 'performance.scopeEmpty')}
      />
    )
  }

  const selectedPeriod = findSelectedReturnPeriod(data.periods, period)
  const selectedBenchmarkPeriod = selectedPeriod?.benchmarks.length ? selectedPeriod : null
  const isReal = returnsMode === 'real'

  return (
    <div className="space-y-4">
      {!returnsDisplayAvailable ? (
        <StatePanel
          eyebrow={t('performanceSections.returnsEmptyEyebrow')}
          title={t('performanceSections.returnsUnavailableTitle')}
          description={t('performanceSections.returnsUnavailableDescription')}
        />
      ) : null}

      <div className="flex items-center justify-between gap-3">
        <span className="text-sm font-medium text-zinc-400">{t('performanceSections.period')}</span>
        <SegmentedControl
          options={PERIODS.map((value) => ({ value, label: value }))}
          value={period}
          onChange={(value) => onPeriodChange(value as Period)}
          ariaLabel={t('performanceSections.returnsPeriodLabel')}
        />
      </div>

      {selectedPeriod ? (
        <ReturnsBreakdownCard
          scope={scope}
          period={selectedPeriod}
          returnsDisplayAvailable={returnsDisplayAvailable}
        />
      ) : null}

      <RollingReturnsAndDrawdownsCard
        returns={data}
        returnsDisplayAvailable={returnsDisplayAvailable}
      />

      <div className="flex items-center justify-between gap-3">
        <SegmentedControl
          options={[
            { value: 'nominal', label: t('performanceSections.nominal') },
            { value: 'real', label: t('performanceSections.real') },
          ]}
          value={returnsMode}
          onChange={(v) => setReturnsMode(v as 'nominal' | 'real')}
        />
      </div>

      {isReal && (
        <p className="text-sm text-zinc-400">{t('performanceSections.realThroughCpi')}</p>
      )}

      <div className="overflow-x-auto -mx-4 px-4 sm:mx-0 sm:px-0">
      <div className="overflow-x-auto rounded-xl border border-zinc-800 bg-zinc-900">
        <table className="w-full">
          <thead>
            <tr className="border-b border-zinc-800">
              <th className={th}>{t('performanceSections.period')}</th>
              <th className={thRight}>
                <abbr className="cursor-help no-underline" title={t('performance.mwrrDefinition')}>PLN MWRR</abbr>
              </th>
              <th className={thRight}>
                <abbr className="cursor-help no-underline" title={t('performance.twrDefinition')}>PLN TWR</abbr>
              </th>
              <th className={thRight}>
                <abbr className="cursor-help no-underline" title={t('performance.mwrrDefinition')}>USD MWRR</abbr>
              </th>
              <th className={thRight}>
                <abbr className="cursor-help no-underline" title={t('performance.twrDefinition')}>USD TWR</abbr>
              </th>
              <th className={thRight}>{t('performanceSections.annualizedPln')}</th>
              {!isReal && <th className={thRight}>{t('performanceSections.days')}</th>}
            </tr>
          </thead>
          <tbody>
            {data.periods.map((p) => {
              const pln = isReal ? p.realPln : p.nominalPln
              const usd = isReal ? p.realUsd : p.nominalUsd
              return (
                <tr
                  key={p.key}
                  className={`${tr} ${p.key === selectedPeriod?.key ? 'bg-zinc-800/30' : p.key === 'MAX' ? 'bg-zinc-800/20' : ''}`}
                >
                  <td className={`${td} font-medium text-zinc-200`}>
                    {p.label}
                    {p.clippedToInception && (
                      <span className="ml-1.5 text-xs text-zinc-400">
                        {t('performanceSections.clipped')}
                      </span>
                    )}
                  </td>
                  <td className={tdRight}>
                    <ReturnValue value={pln?.moneyWeightedReturn} available={returnsDisplayAvailable} />
                    {isReal && <RealReturnCoverage periodKey={p.key} from={p.inflationFrom} until={p.inflationUntil} />}
                  </td>
                  <td className={tdRight}>
                    <ReturnValue value={pln?.timeWeightedReturn} available={returnsDisplayAvailable} />
                  </td>
                  <td className={tdRight}>
                    <ReturnValue value={usd?.moneyWeightedReturn} available={returnsDisplayAvailable} />
                    {isReal && <RealReturnCoverage periodKey={p.key} from={p.usdInflationFrom} until={p.usdInflationUntil} />}
                    {isReal && returnsDisplayAvailable && !usd && (
                      <p className="mt-1 text-xs text-zinc-400">
                        {p.usdInflationMissingMonth
                          ? formatMessage(t('performanceSections.usCpiMissingMonth'), { month: formatYearMonth(p.usdInflationMissingMonth) })
                          : t('performanceSections.realUsdUnavailable')}
                      </p>
                    )}
                    {isReal && p.usdInflationFromCache && (
                      <p className="text-xs text-amber-300">{t('performanceSections.usCpiCached')}</p>
                    )}
                  </td>
                  <td className={tdRight}>
                    <ReturnValue value={usd?.timeWeightedReturn} available={returnsDisplayAvailable} />
                  </td>
                  <td className={tdRight}>
                    <ReturnValue value={pln?.annualizedMoneyWeightedReturn} available={returnsDisplayAvailable} />
                  </td>
                  {!isReal && <td className={`${tdRight} text-zinc-400`}>{p.dayCount}</td>}
                </tr>
              )
            })}
          </tbody>
        </table>
      </div>
      </div>

      {selectedBenchmarkPeriod ? (
        <div key={selectedBenchmarkPeriod.key} className={`${card} animate-fade-in`}>
          <div className="mb-4 flex flex-col gap-4 xl:flex-row xl:items-start xl:justify-between">
            <div>
              <h3 className="text-sm font-semibold text-zinc-200">
                {t('performanceSections.benchmarks')}
              </h3>
              <p className="mt-1 text-sm text-zinc-400">
                {formatMessage(t('performanceSections.benchmarkExcessDetail'), { label: selectedBenchmarkPeriod.label })}
              </p>
            </div>
          </div>
          <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
            {selectedBenchmarkPeriod.benchmarks.map((benchmark) => (
              <BenchmarkCard
                key={`${selectedBenchmarkPeriod.key}:${benchmark.key}`}
                benchmark={benchmark}
                returnsDisplayAvailable={returnsDisplayAvailable}
              />
            ))}
          </div>
        </div>
      ) : null}
    </div>
  )
}

export function filterByPeriod(points: PortfolioDailyHistoryPoint[], period: Period) {
  if (period === 'MAX' || points.length === 0) return points
  const latest = new Date(points.at(-1)!.date)
  if (period === 'YTD') {
    const cutoff = `${latest.getUTCFullYear() - 1}-12-31`
    return points.filter((p) => p.date >= cutoff)
  }
  const months = period === '1Y' ? 12 : period === '3Y' ? 36 : 60
  const cutoff = new Date(latest)
  cutoff.setUTCMonth(cutoff.getUTCMonth() - months)
  const cutoffStr = cutoff.toISOString().slice(0, 10)
  return points.filter((p) => p.date >= cutoffStr)
}

export function seriesForUnit(unit: Unit) {
  switch (unit) {
    case 'USD':
      return { valueKey: 'totalCurrentValueUsd' as const, contributionsKey: 'netContributionsUsd' as const }
    case 'AU':
      return { valueKey: 'totalCurrentValueAu' as const, contributionsKey: 'netContributionsAu' as const }
    default:
      return { valueKey: 'totalCurrentValuePln' as const, contributionsKey: 'netContributionsPln' as const }
  }
}

export function findReturnPeriod(
  periods: PortfolioReturnPeriod[],
  key: PortfolioReturnPeriod['key'],
) {
  return periods.find((period) => period.key === key)
}

function findSelectedReturnPeriod(periods: PortfolioReturnPeriod[], period: Period) {
  const selectedKey = periodToReturnKey(period)
  return periods.find((candidate) => candidate.key === selectedKey) ?? periods.find((candidate) => candidate.key === 'MAX') ?? periods[0] ?? null
}

function periodToReturnKey(period: Period): PortfolioReturnPeriod['key'] {
  switch (period) {
    case 'YTD':
      return 'YTD'
    case '1Y':
      return 'ONE_YEAR'
    case '3Y':
      return 'THREE_YEARS'
    case '5Y':
      return 'FIVE_YEARS'
    case 'MAX':
      return 'MAX'
  }
}

export function formatReturn(
  value: string | null | undefined,
  available = true,
  language: UiLanguage = getActiveUiLanguage(),
) {
  if (!available) {
    return missingDataLabel(language)
  }

  return formatPercent(value, { scale: 100, signed: true })
}

export function returnChange(
  value: string | null | undefined,
  available = true,
): 'positive' | 'negative' | 'neutral' | undefined {
  if (!available || value == null) return undefined
  const n = Number(value)
  if (n > 0) return 'positive'
  if (n < 0) return 'negative'
  return 'neutral'
}

function BenchmarkCard({
  benchmark,
  returnsDisplayAvailable,
}: {
  benchmark: BenchmarkComparison
  returnsDisplayAvailable: boolean
}) {
  const { language } = useI18n()
  const statusTone =
    benchmark.status === 'UNAVAILABLE'
      ? 'border-red-500/20 bg-red-500/5'
      : benchmark.status === 'STALE'
        ? 'border-amber-500/20 bg-amber-500/5'
        : 'border-zinc-800/50 bg-zinc-800/30'
  return (
    <div className={`rounded-lg border p-3 ${statusTone}`}>
      <div className="flex flex-wrap items-center gap-x-2 gap-y-0.5">
        <p className="text-xs font-medium text-zinc-400">{translateBenchmarkLabel(benchmark.label)}</p>
        {benchmark.pinned ? (
          <span className="shrink-0 whitespace-nowrap rounded-md bg-blue-500/15 px-1.5 py-0.5 text-[10px] font-medium uppercase tracking-wide text-blue-300">
            {t('performanceSections.pinned')}
          </span>
        ) : null}
        {benchmark.status !== 'HEALTHY' ? (
          <span
            className={`shrink-0 whitespace-nowrap rounded-md px-1.5 py-0.5 text-[10px] font-medium uppercase tracking-wide ${
              benchmark.status === 'STALE'
                ? 'bg-amber-500/15 text-amber-300'
                : 'bg-red-500/15 text-red-300'
            }`}
          >
            {benchmarkStatusLabel(benchmark.status)}
          </span>
        ) : null}
      </div>
      <p className={`mt-1 text-lg font-bold tabular-nums ${returnColor(benchmark.excessTimeWeightedReturn, returnsDisplayAvailable)}`}>
        {formatReturn(benchmark.excessTimeWeightedReturn, returnsDisplayAvailable, language)}
      </p>
      <p className="mt-0.5 text-xs text-zinc-400">
        {t('performanceSections.benchTwr')} {formatReturn(benchmark.nominalPln?.timeWeightedReturn, returnsDisplayAvailable, language)}
      </p>
      {benchmark.status !== 'HEALTHY' ? (
        <p className="mt-1 text-xs text-zinc-400">
          {benchmark.status === 'STALE'
            ? t('performanceSections.benchmarkStatusStale')
            : t('performanceSections.benchmarkStatusUnavailable')}
        </p>
      ) : null}
    </div>
  )
}

function benchmarkStatusLabel(status: BenchmarkComparison['status']) {
  switch (status) {
    case 'STALE':
      return t('performanceSections.benchmarkStale')
    case 'UNAVAILABLE':
      return t('performanceSections.benchmarkUnavailable')
    default:
      return t('dataQuality.statusPass')
  }
}

function ReturnsBreakdownCard({
  scope,
  period,
  returnsDisplayAvailable,
}: {
  scope: PortfolioPerformanceScope
  period: PortfolioReturnPeriod
  returnsDisplayAvailable: boolean
}) {
  const breakdown = period.breakdown
  const skippedFxTransactionCount = breakdown?.skippedFxTransactionCount ?? 0

  return (
    <div className={card}>
      <div className="mb-4">
        <h3 className="text-sm font-semibold text-zinc-200">{t('performanceSections.valueBridge')}</h3>
        <p className="mt-1 text-sm text-zinc-400">
          {returnsDisplayAvailable
            ? formatMessage(t('performanceSections.bridgeAvailableDetail'), { label: period.label })
            : formatMessage(t('performanceSections.bridgeUnavailableDetail'), { label: period.label })}
        </p>
      </div>

      {breakdown ? (
        <>
          <div className="mb-4 flex flex-wrap gap-3 text-xs text-zinc-400 sm:text-sm">
            <span>{t('performanceSections.from')} {period.from}</span>
            <span>{t('performanceSections.until')} {period.until}</span>
            <span>{t('performanceSections.netChange')} {formatSignedCurrencyPln(breakdown.netChangePln)}</span>
          </div>

          <div className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4">
            <BreakdownMetric
              label={t('performanceSections.opening')}
              value={formatCurrencyPln(breakdown.openingValuePln)}
              tone="neutral"
            />
            <BreakdownMetric
              label={t(scope === 'ALL' ? 'performanceSections.depositsWithdrawals' : 'performance.scopeNetFlows')}
              value={formatSignedCurrencyPln(breakdown.netExternalFlowsPln)}
              tone={numericTone(breakdown.netExternalFlowsPln)}
              subtitle={t('performanceSections.externalFlows')}
            />
            <BreakdownMetric
              label={t('performanceSections.interestCoupons')}
              value={formatSignedCurrencyPln(breakdown.interestAndCouponsPln)}
              tone={numericTone(breakdown.interestAndCouponsPln)}
            />
            <BreakdownMetric
              label={t('performanceSections.fees')}
              value={formatSignedCurrencyPln(breakdown.feesPln)}
              tone={numericTone(breakdown.feesPln)}
            />
            <BreakdownMetric
              label={t('performanceSections.taxes')}
              value={formatSignedCurrencyPln(breakdown.taxesPln)}
              tone={numericTone(breakdown.taxesPln)}
            />
            <BreakdownMetric
              label={t('performanceSections.marketFx')}
              value={formatSignedCurrencyPln(breakdown.marketAndFxPln)}
              tone={numericTone(breakdown.marketAndFxPln)}
              subtitle={t('performanceSections.marketFxSubtitle')}
            />
            <BreakdownMetric
              label={t('performanceSections.netInvestmentResult')}
              value={formatSignedCurrencyPln(breakdown.netInvestmentResultPln)}
              tone={numericTone(breakdown.netInvestmentResultPln)}
              subtitle={t('performanceSections.netInvestmentSubtitle')}
            />
            <BreakdownMetric
              label={t('performanceSections.closing')}
              value={formatCurrencyPln(breakdown.closingValuePln)}
              tone="neutral"
            />
          </div>
          {skippedFxTransactionCount > 0 ? (
            <p className="mt-3 rounded-lg border border-amber-900/60 bg-amber-950/30 px-3 py-2 text-xs text-amber-100">
              {formatMessage(t('performanceSections.skippedFxTransactions'), {
                count: formatNumber(skippedFxTransactionCount, { maximumFractionDigits: 0 }),
              })}
            </p>
          ) : null}
        </>
      ) : (
        <StatePanel
          eyebrow={t('performanceSections.bridgeEyebrow')}
          title={t('performanceSections.noBridgeTitle')}
          description={t('performanceSections.noBridgeDescription')}
        />
      )}
    </div>
  )
}

function RollingReturnsAndDrawdownsCard({
  returns,
  returnsDisplayAvailable,
}: {
  returns: PortfolioReturns
  returnsDisplayAvailable: boolean
}) {
  const { language } = useI18n()
  const rollingWindows = returns.rollingReturns ?? []
  const drawdowns = returns.drawdowns ?? EMPTY_DRAWDOWNS
  const largestEpisodes = drawdowns.episodes.slice(0, 4)
  const hasRollingData = rollingWindows.some((window) => window.latest != null)
  const hasDrawdownData = drawdowns.current != null || drawdowns.max != null

  if (!hasRollingData && !hasDrawdownData) {
    return (
      <StatePanel
        eyebrow={t('performanceSections.riskEyebrow')}
        title={t('performanceSections.riskEmptyTitle')}
        description={t('performanceSections.riskEmptyDescription')}
      />
    )
  }

  return (
    <div className={card}>
      <div className="mb-4 flex flex-col gap-2 sm:flex-row sm:items-end sm:justify-between">
        <div>
          <h3 className="text-sm font-semibold text-zinc-200">{t('performanceSections.riskTitle')}</h3>
          <p className="mt-1 text-sm text-zinc-400">{t('performanceSections.riskDescription')}</p>
        </div>
        <p className="text-xs text-zinc-400">
          {formatMessage(t('performanceSections.riskAsOf'), { date: formatDate(returns.asOf) })}
        </p>
      </div>

      <div className="grid gap-3 lg:grid-cols-3">
        {rollingWindows.map((window) => (
          <RollingReturnWindowView
            key={window.key}
            window={window}
            returnsDisplayAvailable={returnsDisplayAvailable}
            language={language}
          />
        ))}
      </div>

      <div className="mt-5 grid gap-4 xl:grid-cols-[minmax(0,0.9fr)_minmax(0,1.4fr)]">
        <DrawdownSummary
          drawdowns={drawdowns}
          returnsDisplayAvailable={returnsDisplayAvailable}
          language={language}
        />
        <DrawdownEpisodes
          episodes={largestEpisodes}
          returnsDisplayAvailable={returnsDisplayAvailable}
          language={language}
        />
      </div>
    </div>
  )
}

const EMPTY_DRAWDOWNS: PortfolioDrawdowns = {
  current: null,
  max: null,
  episodes: [],
  observations: [],
}

function RollingReturnWindowView({
  window,
  returnsDisplayAvailable,
  language,
}: {
  window: RollingReturnWindow
  returnsDisplayAvailable: boolean
  language: UiLanguage
}) {
  return (
    <div className="rounded-lg border border-zinc-800/50 bg-zinc-800/30 p-3">
      <div className="flex items-center justify-between gap-3">
        <p className="text-xs font-medium uppercase tracking-wide text-zinc-400">{window.label}</p>
        <span className="text-xs text-zinc-400">
          {formatMessage(t('performanceSections.observations'), {
            count: formatNumber(window.observationCount, { maximumFractionDigits: 0 }),
          })}
        </span>
      </div>
      <p className={`mt-2 text-2xl font-semibold tabular-nums ${returnColor(window.latest?.totalReturn, returnsDisplayAvailable)}`}>
        {formatReturn(window.latest?.totalReturn, returnsDisplayAvailable, language)}
      </p>
      <div className="mt-3 grid grid-cols-2 gap-2 text-xs">
        <MetricLine
          label={t('performanceSections.best')}
          value={formatReturn(window.best?.totalReturn, returnsDisplayAvailable, language)}
          tone={returnColor(window.best?.totalReturn, returnsDisplayAvailable)}
        />
        <MetricLine
          label={t('performanceSections.worst')}
          value={formatReturn(window.worst?.totalReturn, returnsDisplayAvailable, language)}
          tone={returnColor(window.worst?.totalReturn, returnsDisplayAvailable)}
        />
      </div>
    </div>
  )
}

function DrawdownSummary({
  drawdowns,
  returnsDisplayAvailable,
  language,
}: {
  drawdowns: PortfolioDrawdowns
  returnsDisplayAvailable: boolean
  language: UiLanguage
}) {
  return (
    <div className="space-y-3">
      <h4 className="text-xs font-medium uppercase tracking-wide text-zinc-400">{t('performanceSections.drawdowns')}</h4>
      <div className="grid grid-cols-2 gap-3">
        <MetricBlock
          label={t('performanceSections.currentDrawdown')}
          value={formatReturn(drawdowns.current?.drawdown, returnsDisplayAvailable, language)}
          tone={returnColor(drawdowns.current?.drawdown, returnsDisplayAvailable)}
          subtitle={drawdowns.current ? formatDate(drawdowns.current.date) : undefined}
        />
        <MetricBlock
          label={t('performanceSections.maxDrawdown')}
          value={formatReturn(drawdowns.max?.drawdown, returnsDisplayAvailable, language)}
          tone={returnColor(drawdowns.max?.drawdown, returnsDisplayAvailable)}
          subtitle={drawdowns.max ? formatDate(drawdowns.max.date) : undefined}
        />
      </div>
    </div>
  )
}

function DrawdownEpisodes({
  episodes,
  returnsDisplayAvailable,
  language,
}: {
  episodes: DrawdownEpisode[]
  returnsDisplayAvailable: boolean
  language: UiLanguage
}) {
  if (episodes.length === 0) {
    return (
      <div>
        <h4 className="mb-3 text-xs font-medium uppercase tracking-wide text-zinc-400">{t('performanceSections.drawdownEpisodes')}</h4>
        <div className="rounded-lg border border-zinc-800/50 bg-zinc-800/30 p-3 text-sm text-zinc-400">
          {t('performanceSections.noDrawdownEpisodes')}
        </div>
      </div>
    )
  }

  return (
    <div className="overflow-x-auto">
      <h4 className="mb-3 text-xs font-medium uppercase tracking-wide text-zinc-400">{t('performanceSections.drawdownEpisodes')}</h4>
      <table className="w-full min-w-[520px]">
        <thead>
          <tr className="border-b border-zinc-800">
            <th className={th}>{t('performanceSections.trough')}</th>
            <th className={thRight}>{t('performanceSections.depth')}</th>
            <th className={thRight}>{t('performanceSections.duration')}</th>
            <th className={th}>{t('performanceSections.status')}</th>
          </tr>
        </thead>
        <tbody>
          {episodes.map((episode) => (
            <tr key={`${episode.peakDate}:${episode.troughDate}:${episode.status}`} className={tr}>
              <td className={td}>
                <div className="font-medium text-zinc-200">{formatDate(episode.troughDate)}</div>
                <div className="text-xs text-zinc-400">
                  {formatMessage(t('performanceSections.peakDate'), { date: formatDate(episode.peakDate) })}
                </div>
              </td>
              <td className={tdRight}>
                <span className={returnColor(episode.depth, returnsDisplayAvailable)}>
                  {formatReturn(episode.depth, returnsDisplayAvailable, language)}
                </span>
              </td>
              <td className={`${tdRight} text-zinc-400`}>
                {formatMessage(t('performanceSections.dayCount'), {
                  count: formatNumber(episode.durationDays, { maximumFractionDigits: 0 }),
                })}
              </td>
              <td className={td}>
                <span className={episode.status === 'ONGOING' ? 'text-amber-300' : 'text-zinc-400'}>
                  {episode.status === 'ONGOING'
                    ? t('performanceSections.ongoing')
                    : formatMessage(t('performanceSections.recovered'), {
                      date: formatDate(episode.recoveredDate),
                    })}
                </span>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function MetricBlock({
  label,
  value,
  tone,
  subtitle,
}: {
  label: string
  value: string
  tone: string
  subtitle?: string
}) {
  return (
    <div className="rounded-lg border border-zinc-800/50 bg-zinc-800/30 p-3">
      <p className="text-xs font-medium uppercase tracking-wide text-zinc-400">{label}</p>
      <p className={`mt-2 text-xl font-semibold tabular-nums ${tone}`}>{value}</p>
      {subtitle ? <p className="mt-1 text-xs text-zinc-400">{subtitle}</p> : null}
    </div>
  )
}

function MetricLine({
  label,
  value,
  tone,
}: {
  label: string
  value: string
  tone: string
}) {
  return (
    <div>
      <p className="text-zinc-400">{label}</p>
      <p className={`font-medium tabular-nums ${tone}`}>{value}</p>
    </div>
  )
}

function BreakdownMetric({
  label,
  value,
  tone,
  subtitle,
}: {
  label: string
  value: string
  tone: 'positive' | 'negative' | 'neutral'
  subtitle?: string
}) {
  return (
    <div className="rounded-lg border border-zinc-800/50 bg-zinc-800/30 p-3">
      <p className="text-xs font-medium uppercase tracking-wide text-zinc-400">{label}</p>
      <p
        className={`mt-2 text-lg font-semibold tabular-nums ${
          tone === 'positive' ? 'text-emerald-400' : tone === 'negative' ? 'text-red-400' : 'text-zinc-100'
        }`}
      >
        {value}
      </p>
      {subtitle ? <p className="mt-1 text-xs text-zinc-400">{subtitle}</p> : null}
    </div>
  )
}

function ReturnValue({
  value,
  available = true,
}: {
  value: string | null | undefined
  available?: boolean
}) {
  return (
    <span className={`font-medium ${returnColor(value, available)}`}>
      {formatReturn(value, available)}
    </span>
  )
}

function numericTone(value: string | null | undefined): 'positive' | 'negative' | 'neutral' {
  if (value == null) {
    return 'neutral'
  }

  const numericValue = Number(value)
  if (Number.isNaN(numericValue)) {
    return 'neutral'
  }
  if (numericValue > 0) {
    return 'positive'
  }
  if (numericValue < 0) {
    return 'negative'
  }
  return 'neutral'
}

function returnColor(value: string | null | undefined, available = true) {
  if (!available || value == null) return 'text-zinc-400'
  const n = Number(value)
  if (n > 0) return 'text-emerald-400'
  if (n < 0) return 'text-red-400'
  return 'text-zinc-400'
}

function RealReturnCoverage({ periodKey, from, until }: {
  periodKey: PortfolioReturnPeriod['key']
  from?: string | null
  until?: string | null
}) {
  const start = parseMonth(from)
  const end = parseMonth(until)
  if (!start || !end || end <= start) return null
  const months = (end.getUTCFullYear() - start.getUTCFullYear()) * 12 + end.getUTCMonth() - start.getUTCMonth()
  const lastMonth = new Date(Date.UTC(end.getUTCFullYear(), end.getUTCMonth() - 1, 1))
  return (
    <div className="text-xs text-zinc-400">
      <p className="whitespace-nowrap">{formatYearMonth(from)} – {formatYearMonth(lastMonth.toISOString().slice(0, 7))}</p>
      {periodKey === 'ONE_YEAR' && months < 12 && (
        <p className="font-medium text-zinc-300">{formatMessage(t('performanceSections.partialYear'), { months })}</p>
      )}
    </div>
  )
}

function parseMonth(value?: string | null) {
  return value && /^\d{4}-(0[1-9]|1[0-2])$/.test(value) ? new Date(`${value}-01T00:00:00Z`) : null
}
