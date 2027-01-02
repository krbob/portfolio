import clsx from 'clsx'
import { useState } from 'react'
import { Link } from 'react-router-dom'
import type { PortfolioAllocationBucket, PortfolioAllocationSummary } from '../../api/read-model'
import { ContributionPlannerPanel } from '../../components/ContributionPlannerPanel'
import { Badge, ErrorState, Modal } from '../../components/ui'
import { formatCurrencyPln, formatPercent } from '../../lib/format'
import { labelAssetClass } from '../../lib/labels'
import { formatMessage, t } from '../../lib/messages'
import { appRoutes } from '../../lib/routes'
import { btnSecondary, card } from '../../lib/styles'

export function TargetStatus({ allocation }: { allocation?: PortfolioAllocationSummary }) {
  if (!allocation) return <Badge>{t('ui.targetUnknown')}</Badge>
  if (!allocation.configured) return <Badge>{t('ui.noTarget')}</Badge>
  if (allocation.valuationState !== 'MARK_TO_MARKET') return <Badge>{t('ui.targetUnknown')}</Badge>
  return allocation.breachedBucketCount > 0
    ? <Badge variant="warning">{t('ui.targetMissed')}</Badge>
    : <Badge variant="success">{t('ui.targetMet')}</Badge>
}

export function DashboardTargetDriftCard({
  allocation,
  isLoading,
  isError,
  onRetry,
  inlinePlanner = false,
}: {
  inlinePlanner?: boolean
  allocation: PortfolioAllocationSummary | undefined
  isLoading: boolean
  isError: boolean
  onRetry: () => void
}) {
  const buckets = allocation?.buckets ?? []
  const [isContributionPlannerOpen, setIsContributionPlannerOpen] = useState(false)

  return (
    <div className={card}>
      <div className="status-heading mb-3">
        <div>
          <h3 className="font-semibold">{t('ui.allocation')}</h3>
          {allocation?.valuationState && allocation.valuationState !== 'MARK_TO_MARKET' ? (
            <p className="mt-1 text-xs text-ui-text-secondary">
              {allocation.valuationState === 'BOOK_ONLY'
                ? t('dashboardSections.allocationBookBasis')
                : allocation.valuationState === 'STALE'
                  ? t('dashboardSections.allocationStale')
                  : t('dashboardSections.allocationMixed')}
            </p>
          ) : null}
        </div>
        {allocation?.configured ? (
          <Badge variant={allocationActionVariant(allocation.recommendedAction)}>
            {labelAllocationAction(allocation.recommendedAction)}
          </Badge>
        ) : (
          <Badge variant="default">{t('dashboardSections.notConfigured')}</Badge>
        )}
      </div>

      {isLoading ? (
        <div className="space-y-3 py-4">
          <div className="h-4 w-3/4 animate-pulse rounded bg-zinc-800/50" />
          <div className="h-3 w-1/2 animate-pulse rounded bg-zinc-800/30" />
          <div className="mt-2 space-y-2">
            <div className="h-2.5 animate-pulse rounded-full bg-zinc-800/50" />
            <div className="h-2.5 animate-pulse rounded-full bg-zinc-800/50" />
            <div className="h-2.5 animate-pulse rounded-full bg-zinc-800/50" />
          </div>
        </div>
      ) : isError && !allocation ? (
        <ErrorState title={t('dashboardSections.targetDriftUnavailable')} description={t('dashboardSections.targetDriftErrorDescription')} onRetry={onRetry} />
      ) : allocation ? (
        <div className="space-y-4">
          {!allocation.configured && <Link className="text-sm text-ui-action" to={appRoutes.strategy.targets}>{t('dashboardSections.noTargetTitle')} →</Link>}
          {/* Per-bucket bars */}
          <div className="space-y-2.5">
            {buckets.map((bucket) => (
              <AllocationBucketBar key={bucket.assetClass} bucket={bucket} recommendedAction={allocation.recommendedAction} />
            ))}
          </div>

          {allocation.configured && <>
          <RecommendationHero allocation={allocation} />
          <div className="flex flex-col gap-3">
            {allocation.recommendedAction !== 'WITHIN_TOLERANCE' && <p className="text-xs text-ui-text-secondary">
              ±{formatPercent(allocation.toleranceBandPctPoints, { suffix: '\u00a0pp' })} {t('dashboardSections.toleranceMeta')} · {allocation.breachedBucketCount} {t('dashboardSections.outsideBand')}
            </p>}
            <div className="flex flex-wrap items-center gap-2">
              {!inlinePlanner && <button
                type="button"
                className={`${btnSecondary} px-3 py-1.5 text-xs`}
                onClick={() => setIsContributionPlannerOpen(true)}
              >
                {t('ui.plan')}
              </button>}
              <Link to={appRoutes.strategy.targets} className="text-xs font-medium text-zinc-400 transition-colors hover:text-zinc-100">
                {t('dashboardSections.openTargetAllocation')} →
              </Link>
            </div>
          </div>

          </>}
          <Modal
            open={isContributionPlannerOpen}
            onClose={() => setIsContributionPlannerOpen(false)}
            title={t('targets.contributionPlannerTitle')}
            size="2xl"
          >
            <p className="mb-3 text-sm text-ui-action">{t('ui.simulation')}</p>
            <ContributionPlannerPanel allocation={allocation} autoFocus />
          </Modal>
        </div>
      ) : null}
    </div>
  )
}

function RecommendationHero({ allocation }: { allocation: PortfolioAllocationSummary }) {
  const amount = formatCurrencyPln(allocation.recommendedContributionPln)
  const assetClass = allocation.recommendedAssetClass ? labelAssetClass(allocation.recommendedAssetClass) : ''
  const band = formatPercent(allocation.toleranceBandPctPoints, { suffix: '\u00a0pp' })

  let hero: string
  let subtitle: string | null = null

  switch (allocation.recommendedAction) {
    case 'WITHIN_TOLERANCE':
      hero = formatMessage(t('dashboardSections.withinToleranceHero'), { band })
      break
    case 'DEPLOY_EXISTING_CASH':
      hero = formatMessage(t('dashboardSections.deployCashHero'), { amount, assetClass })
      subtitle = t('dashboardSections.deployCashSub')
      break
    case 'WAIT_FOR_NEXT_CONTRIBUTION':
      hero = formatMessage(t('dashboardSections.contributionHero'), { assetClass })
      subtitle = formatMessage(t('dashboardSections.contributionSub'), { amount: formatCurrencyPln(allocation.fullRebalanceBuyAmountPln) })
      break
    case 'FULL_REBALANCE':
      hero = formatMessage(t('dashboardSections.fullRebalanceHero'), { amount: formatCurrencyPln(allocation.fullRebalanceBuyAmountPln) })
      subtitle = t('dashboardSections.fullRebalanceSub')
      break
    default:
      hero = ''
  }

  return (
    <div>
      <p className="text-sm font-medium text-zinc-100">{hero}</p>
      {subtitle && <p className="mt-0.5 text-xs text-ui-text-secondary">{subtitle}</p>}
    </div>
  )
}

const bucketColor: Record<string, string> = {
  EQUITIES: 'bg-ui-action',
  BONDS: 'bg-ui-highlight',
  CASH: 'bg-zinc-500',
}

function formatWeight(weight: number) {
  return formatPercent(weight, { maximumFractionDigits: Number.isInteger(weight) ? 0 : 2 })
}

function AllocationBucketBar({
  bucket,
  recommendedAction,
}: {
  bucket: PortfolioAllocationBucket
  recommendedAction: string
}) {
  const actual = Number(bucket.currentWeightPct)
  const target = Number(bucket.targetWeightPct ?? 0)
  const barWidth = actual
  const markerPos = target
  const withinTolerance = bucket.withinTolerance
  const color = bucketColor[bucket.assetClass] ?? 'bg-zinc-500'
  const adjustment = allocationAdjustmentLabel(bucket, recommendedAction)

  return (
    <div className="grid grid-cols-[1fr_auto] items-center gap-x-3 gap-y-1">
      <span className="text-xs text-ui-text-secondary">{labelAssetClass(bucket.assetClass)}</span>
      <div className="relative col-span-2 row-start-2 h-2 overflow-hidden rounded-full bg-zinc-800">
        <div
          className={`h-full rounded-full ${color} transition-all`}
          style={{ width: `${barWidth}%` }}
        />
        <div
          hidden={bucket.targetWeightPct == null}
          className="absolute top-0 h-full w-0.5 bg-zinc-300/60"
          style={{ left: `${markerPos}%` }}
        />
      </div>
      <span className={clsx('text-right text-xs tabular-nums', withinTolerance ? 'text-zinc-400' : 'text-amber-400')}>
        {formatWeight(actual)}
        {bucket.targetWeightPct != null && <> / {formatWeight(target)}</>}
        {bucket.driftPctPoints != null && <span className="ml-2">{formatPercent(bucket.driftPctPoints, { signed: true, suffix: '\u00a0pp' })}</span>}
      </span>
      {adjustment ? (
        <span className={clsx('col-span-2 text-xs tabular-nums', adjustmentToneColor[adjustment.tone])}>
          <span aria-hidden="true" className="mr-1">{adjustment.sign}</span>
          {adjustment.label}
        </span>
      ) : null}
    </div>
  )
}

const adjustmentToneColor = {
  neutral: 'text-zinc-400',
  over: 'text-amber-400',
  under: 'text-emerald-400',
} as const

type AllocationAdjustment = {
  label: string
  tone: keyof typeof adjustmentToneColor
  sign: '+' | '−'
}

function allocationAdjustmentLabel(
  bucket: PortfolioAllocationBucket,
  recommendedAction: string,
): AllocationAdjustment | null {
  const gapValue = Number(bucket.gapValuePln)
  if (!Number.isFinite(gapValue) || Math.abs(gapValue) < 0.005) {
    return null
  }

  const muted = bucket.withinTolerance || recommendedAction === 'WITHIN_TOLERANCE'

  if (gapValue < 0) {
    const amount = formatCurrencyPln(Math.abs(gapValue))
    const trim = !muted && recommendedAction === 'FULL_REBALANCE'
    return {
      label: formatMessage(
        trim ? t('dashboardSections.allocationTrim') : t('dashboardSections.allocationOverBy'),
        { amount },
      ),
      tone: muted ? 'neutral' : 'over',
      sign: '−',
    }
  }

  const contributionToTarget = Number(bucket.contributionToTargetPln)
  const amount = Number.isFinite(contributionToTarget) && contributionToTarget > 0
    ? formatCurrencyPln(contributionToTarget)
    : formatCurrencyPln(gapValue)

  return {
    label: formatMessage(
      muted ? t('dashboardSections.allocationToTarget') : t('dashboardSections.allocationBuy'),
      { amount },
    ),
    tone: muted ? 'neutral' : 'under',
    sign: '+',
  }
}

function allocationActionVariant(action: string) {
  switch (action) {
    case 'WITHIN_TOLERANCE':
      return 'success' as const
    case 'DEPLOY_EXISTING_CASH':
      return 'info' as const
    case 'WAIT_FOR_NEXT_CONTRIBUTION':
      return 'warning' as const
    case 'FULL_REBALANCE':
      return 'error' as const
    default:
      return 'default' as const
  }
}

function labelAllocationAction(action: string) {
  switch (action) {
    case 'WITHIN_TOLERANCE':
      return t('dashboardSections.withinTolerance')
    case 'DEPLOY_EXISTING_CASH':
      return t('dashboardSections.deployCash')
    case 'WAIT_FOR_NEXT_CONTRIBUTION':
      return t('dashboardSections.waitForContribution')
    case 'FULL_REBALANCE':
      return t('dashboardSections.fullRebalanceAction')
    default:
      return t('dashboardSections.notConfiguredAction')
  }
}
