import { useEffect, useId, useState, type FormEvent } from 'react'
import type {
  PortfolioAllocationSummary,
  PortfolioContributionPlan,
  PortfolioManualContributionPreview,
} from '../api/read-model'
import { usePortfolioContributionPlan, usePortfolioManualContributionPreview } from '../hooks/use-read-model'
import { formatCurrencyPln, formatPercent } from '../lib/format'
import { labelAssetClass } from '../lib/labels'
import { t } from '../lib/messages'
import { btnGhost, btnPrimary, btnSecondary, input, label as labelClass } from '../lib/styles'

interface ContributionPlannerPanelProps {
  allocation: PortfolioAllocationSummary | undefined
  autoFocus?: boolean
}

type ContributionBucket = PortfolioContributionPlan['buckets'][number]
type MixSegment = {
  assetClass: ContributionBucket['assetClass']
  weightPct?: string | null
}

const MIX_ASSET_CLASSES: Array<ContributionBucket['assetClass']> = ['EQUITIES', 'BONDS', 'CASH']

export function ContributionPlannerPanel({
  allocation,
  autoFocus = false,
}: ContributionPlannerPanelProps) {
  const contributionAmountInputId = useId()
  const manualEquitiesInputId = useId()
  const manualBondsInputId = useId()
  const manualCashInputId = useId()
  const [contributionAmountInput, setContributionAmountInput] = useState('')
  const [submittedContributionAmount, setSubmittedContributionAmount] = useState<string | null>(null)
  const [contributionPlanRevision, setContributionPlanRevision] = useState(0)
  const [contributionPlannerActionError, setContributionPlannerActionError] = useState<string | null>(null)
  const [manualEquitiesInput, setManualEquitiesInput] = useState('')
  const [manualBondsInput, setManualBondsInput] = useState('')
  const [manualCashInput, setManualCashInput] = useState('')
  const [manualContributionActionError, setManualContributionActionError] = useState<string | null>(null)
  const [isManualSectionOpen, setIsManualSectionOpen] = useState(false)
  const assumptions = JSON.stringify(allocation)
  const [submittedAssumptions, setSubmittedAssumptions] = useState(assumptions)
  const contributionPlanQuery = usePortfolioContributionPlan(submittedContributionAmount, contributionPlanRevision)
  const manualContributionPreviewMutation = usePortfolioManualContributionPreview()

  const resetManual = manualContributionPreviewMutation.reset
  useEffect(() => {
    if (submittedAssumptions === assumptions) return
    setSubmittedContributionAmount(null)
    setSubmittedAssumptions(assumptions)
    resetManual()
  }, [assumptions, submittedAssumptions, resetManual])

  function changeAmount(value: string) {
    setContributionAmountInput(sanitizeMoneyInput(value))
    setSubmittedContributionAmount(null)
    setContributionPlannerActionError(null)
    resetManual()
  }

  function changeManual(setValue: (value: string) => void, value: string) {
    setValue(value)
    setManualContributionActionError(null)
    resetManual()
  }

  function handleContributionPlanSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setContributionPlannerActionError(null)

    if (!allocation?.configured) {
      setContributionPlannerActionError(t('targets.noConfigDescription'))
      return
    }

    const sanitizedAmount = sanitizeMoneyInput(contributionAmountInput)
    const numericAmount = Number(sanitizedAmount)
    if (!Number.isFinite(numericAmount) || numericAmount <= 0) {
      setContributionPlannerActionError(t('targets.contributionAmountInvalid'))
      return
    }

    submitContributionPlanAmount(numericAmount.toFixed(2))
  }

  function handleManualContributionSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setManualContributionActionError(null)

    if (!allocation?.configured) {
      setManualContributionActionError(t('targets.noConfigDescription'))
      return
    }

    const {
      sanitizedEquities,
      sanitizedBonds,
      sanitizedCash,
      totalContribution,
    } = manualContributionInputsSummary(
      manualEquitiesInput,
      manualBondsInput,
      manualCashInput,
    )

    if (totalContribution <= 0) {
      setManualContributionActionError(t('targets.manualContributionAmountInvalid'))
      return
    }

    setIsManualSectionOpen(true)
    setManualEquitiesInput(sanitizedEquities)
    setManualBondsInput(sanitizedBonds)
    setManualCashInput(sanitizedCash)
    manualContributionPreviewMutation.mutate({
      equitiesAmountPln: toMoneyPayload(sanitizedEquities),
      bondsAmountPln: toMoneyPayload(sanitizedBonds),
      cashAmountPln: toMoneyPayload(sanitizedCash),
    })
  }

  function copySuggestedSplitToManualPreview() {
    if (!contributionPlanQuery.data) {
      return
    }

    const equitiesAmount = plannedContributionForAssetClass(contributionPlanQuery.data.buckets, 'EQUITIES')
    const bondsAmount = plannedContributionForAssetClass(contributionPlanQuery.data.buckets, 'BONDS')
    const cashAmount = plannedContributionForAssetClass(contributionPlanQuery.data.buckets, 'CASH')

    setIsManualSectionOpen(true)
    setManualContributionActionError(null)
    setManualEquitiesInput(equitiesAmount)
    setManualBondsInput(bondsAmount)
    setManualCashInput(cashAmount)
    manualContributionPreviewMutation.mutate({
      equitiesAmountPln: equitiesAmount,
      bondsAmountPln: bondsAmount,
      cashAmountPln: cashAmount,
    })
  }

  function clearManualContributionInputs() {
    setManualContributionActionError(null)
    setManualEquitiesInput('')
    setManualBondsInput('')
    setManualCashInput('')
    manualContributionPreviewMutation.reset()
  }

  function submitContributionPlanAmount(amountPln: string) {
    setContributionAmountInput(amountPln)
    setSubmittedContributionAmount(amountPln)
    setContributionPlanRevision((current) => current + 1)
  }

  const currentMix = buildCurrentMix(allocation)
  const targetMix = MIX_ASSET_CLASSES.map(assetClass => ({
    assetClass,
    weightPct: allocation?.buckets.find(bucket => bucket.assetClass === assetClass)?.targetWeightPct,
  }))
  const suggestedSplitBuckets = visibleContributionSplit(contributionPlanQuery.data?.buckets)
  const manualSplitBuckets = visibleContributionSplit(manualContributionPreviewMutation.data?.buckets)

  return (
    <div className="space-y-6">
      <section className="space-y-5">
        <div>
          <h4 className="text-sm font-semibold text-zinc-100">{t('targets.contributionSuggestedTitle')}</h4>
          <p className="mt-1 text-sm text-zinc-400">{t('targets.contributionPlannerDescription')}</p>
          <p className="mt-2 text-xs text-zinc-400">{t('targets.contributionPlannerAssumption')}</p>
        </div>

        <form className="flex flex-wrap items-end gap-3" onSubmit={handleContributionPlanSubmit}>
          <div className="min-w-0 flex-auto">
            <label htmlFor={contributionAmountInputId} className={labelClass}>{t('targets.contributionAmount')}</label>
            <div className="relative">
              <input
                id={contributionAmountInputId}
                className={`${input} pr-14`}
                inputMode="decimal"
                value={contributionAmountInput}
                autoFocus={autoFocus}
                onChange={(event) => changeAmount(event.target.value)}
              />
              <span className="pointer-events-none absolute inset-y-0 right-3 flex items-center text-sm text-zinc-400">
                {t('targets.contributionCurrency')}
              </span>
            </div>
          </div>
          <button
            type="submit"
            className={btnPrimary}
            disabled={contributionPlanQuery.isFetching}
          >
            {contributionPlanQuery.isFetching ? t('targets.calculatingContributionPlan') : t('targets.calculateContributionPlan')}
          </button>
        </form>

        {contributionPlannerActionError ? <p className="text-sm text-red-400">{contributionPlannerActionError}</p> : null}
        {contributionPlanQuery.isError ? <p className="text-sm text-red-400">{contributionPlanQuery.error.message}</p> : null}

        {contributionPlanQuery.isFetching ? (
          <p className="text-sm text-zinc-400">{t('targets.calculatingContributionPlan')}</p>
        ) : submittedContributionAmount && submittedAssumptions === assumptions && !contributionPlanQuery.isError && contributionPlanQuery.data ? (
          <div className="space-y-4">
            <ContributionResultCard
              mode="suggested"
              amountPln={contributionPlanQuery.data.amountPln}
              splitBuckets={suggestedSplitBuckets}
              currentMix={currentMix} targetMix={targetMix}
              projectedMix={buildProjectedMix(contributionPlanQuery.data.buckets)}
            />
            <div className="flex flex-wrap gap-2">
              <button
                type="button"
                className={btnSecondary}
                onClick={copySuggestedSplitToManualPreview}
                disabled={manualContributionPreviewMutation.isPending}
              >
                {t('targets.manualContributionUseSuggested')}
              </button>
            </div>
          </div>
        ) : null}
      </section>

      <section className="rounded-lg border border-zinc-800/50 p-4">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h4 className="text-sm font-semibold text-zinc-100">{t('targets.manualContributionTitle')}</h4>
            <p className="mt-1 text-sm text-zinc-400">{t('targets.manualContributionDescription')}</p>
          </div>
          <button
            type="button"
            className={`${btnSecondary} w-full sm:w-auto sm:shrink-0`}
            onClick={() => setIsManualSectionOpen((current) => !current)}
          >
            {isManualSectionOpen ? t('targets.manualContributionHide') : t('targets.manualContributionReveal')}
          </button>
        </div>

        {isManualSectionOpen ? (
          <div className="mt-4 space-y-4">
            <form className="space-y-3" onSubmit={handleManualContributionSubmit}>
              <div className="grid grid-cols-1 gap-3 sm:grid-cols-3">
                <MoneyField
                  id={manualEquitiesInputId}
                  label={t('targets.manualContributionEquities')}
                  value={manualEquitiesInput}
                  onChange={value => changeManual(setManualEquitiesInput, value)}
                />
                <MoneyField
                  id={manualBondsInputId}
                  label={t('targets.manualContributionBonds')}
                  value={manualBondsInput}
                  onChange={value => changeManual(setManualBondsInput, value)}
                />
                <MoneyField
                  id={manualCashInputId}
                  label={t('targets.manualContributionCash')}
                  value={manualCashInput}
                  onChange={value => changeManual(setManualCashInput, value)}
                />
              </div>
              <div className="flex flex-wrap gap-2">
                <button
                  type="submit"
                  className={btnPrimary}
                  disabled={manualContributionPreviewMutation.isPending}
                >
                  {manualContributionPreviewMutation.isPending ? t('targets.manualContributionCalculating') : t('targets.manualContributionCalculate')}
                </button>
                <button
                  type="button"
                  className={btnGhost}
                  onClick={clearManualContributionInputs}
                  disabled={manualContributionPreviewMutation.isPending}
                >
                  {t('targets.manualContributionClear')}
                </button>
              </div>
            </form>

            {manualContributionActionError ? <p className="text-sm text-red-400">{manualContributionActionError}</p> : null}
            {manualContributionPreviewMutation.isError ? (
              <p className="text-sm text-red-400">
                {manualContributionPreviewMutation.error instanceof Error
                  ? manualContributionPreviewMutation.error.message
                  : t('targets.manualContributionFailed')}
              </p>
            ) : null}

            {manualContributionPreviewMutation.isPending ? (
              <p className="text-sm text-zinc-400">{t('targets.manualContributionCalculating')}</p>
            ) : submittedAssumptions === assumptions && manualContributionPreviewMutation.data ? (
              <ContributionResultCard
                mode="manual"
                amountPln={manualContributionPreviewMutation.data.amountPln}
                splitBuckets={manualSplitBuckets}
                currentMix={currentMix} targetMix={targetMix}
                projectedMix={buildProjectedMix(manualContributionPreviewMutation.data.buckets)}
              />
            ) : null}
          </div>
        ) : null}
      </section>
    </div>
  )
}

function ContributionResultCard({
  mode,
  amountPln,
  splitBuckets,
  currentMix,
  targetMix,
  projectedMix,
}: {
  mode: 'suggested' | 'manual'
  amountPln: string
  splitBuckets: ContributionBucket[]
  currentMix: MixSegment[]
  targetMix: MixSegment[]
  projectedMix: MixSegment[]
}) {
  const splitText = splitBuckets
    .map((bucket) => `${labelAssetClass(bucket.assetClass)} ${formatCurrencyPln(bucket.plannedContributionPln)}`)
    .join(' · ')

  return (
    <article className="space-y-4">
      <div className="space-y-2">
        <p className="text-sm font-medium text-zinc-100">
          {mode === 'suggested' ? t('targets.resultSuggestedIntro') : t('targets.resultManualIntro')} {splitText}.
        </p>
        <p className="text-sm text-zinc-400">
          {t('targets.resultProjectedMix')} {formatMixSentence(projectedMix)}
        </p>
        <p className="text-xs text-zinc-400">
          {t('targets.contributionAmount')}: {formatCurrencyPln(amountPln)}
        </p>
      </div>

      <MixComparisonCard currentMix={currentMix} targetMix={targetMix} projectedMix={projectedMix} />
    </article>
  )
}

function MixComparisonCard({
  currentMix,
  targetMix,
  projectedMix,
}: {
  currentMix: MixSegment[]
  targetMix: MixSegment[]
  projectedMix: MixSegment[]
}) {
  return (
    <div className="space-y-3">
      <h5 className="text-xs font-medium uppercase tracking-[0.2em] text-zinc-400">
        {t('targets.currentVsProjected')}
      </h5>
      <table className="w-full table-fixed text-right text-xs sm:text-sm">
        <thead><tr>
          <th className="text-left">{t('holdings.class')}</th>
          <th>{t('ui.today')}</th>
          <th>{t('ui.target')}</th>
          <th>{t('ui.after')}</th>
        </tr></thead>
        <tbody>
          {projectedMix.map(segment => (
            <tr key={segment.assetClass} className="border-t border-ui-border">
              <th className="py-3 text-left font-medium">{labelAssetClass(segment.assetClass)}</th>
              {[currentMix, targetMix, projectedMix].map((mix, index) => (
                <td key={index}>
                  {formatPercent(mix.find(item => item.assetClass === segment.assetClass)?.weightPct, { maximumFractionDigits: 2 })}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function MoneyField({
  id,
  label,
  value,
  onChange,
}: {
  id: string
  label: string
  value: string
  onChange: (value: string) => void
}) {
  return (
    <div>
      <label htmlFor={id} className={labelClass}>{label}</label>
      <div className="relative">
        <input
          id={id}
          className={`${input} pr-14`}
          inputMode="decimal"
          value={value}
          onChange={(event) => onChange(sanitizeMoneyInput(event.target.value))}
        />
        <span className="pointer-events-none absolute inset-y-0 right-3 flex items-center text-sm text-zinc-400">
          {t('targets.contributionCurrency')}
        </span>
      </div>
    </div>
  )
}

function sanitizeMoneyInput(value: string) {
  return value.replace(',', '.').replace(/[^0-9.]/g, '')
}

function toMoneyPayload(value: string) {
  const numeric = Number(value || '0')
  return Number.isFinite(numeric) ? numeric.toFixed(2) : '0.00'
}

function manualContributionInputsSummary(
  equitiesInput: string,
  bondsInput: string,
  cashInput: string,
) {
  const sanitizedEquities = sanitizeMoneyInput(equitiesInput)
  const sanitizedBonds = sanitizeMoneyInput(bondsInput)
  const sanitizedCash = sanitizeMoneyInput(cashInput)
  const totalContribution = [sanitizedEquities, sanitizedBonds, sanitizedCash]
    .map((value) => Number(value || '0'))
    .reduce((sum, value) => sum + (Number.isFinite(value) ? value : 0), 0)

  return {
    sanitizedEquities,
    sanitizedBonds,
    sanitizedCash,
    totalContribution,
  }
}

function visibleContributionSplit(
  buckets: PortfolioContributionPlan['buckets'] | PortfolioManualContributionPreview['buckets'] | undefined,
) {
  return (buckets ?? []).filter((bucket) => {
    if (bucket.assetClass !== 'CASH') {
      return true
    }
    return Number(bucket.plannedContributionPln) > 0
  })
}

function plannedContributionForAssetClass(
  buckets: PortfolioContributionPlan['buckets'] | undefined,
  assetClass: ContributionBucket['assetClass'],
) {
  return toMoneyPayload(
    buckets?.find((bucket) => bucket.assetClass === assetClass)?.plannedContributionPln ?? '0.00',
  )
}

function buildCurrentMix(allocation: PortfolioAllocationSummary | undefined): MixSegment[] {
  if (!allocation) {
    return MIX_ASSET_CLASSES.map((assetClass) => ({ assetClass, weightPct: '0.00' }))
  }

  return MIX_ASSET_CLASSES.map((assetClass) => ({
    assetClass,
    weightPct: allocation.buckets.find((bucket) => bucket.assetClass === assetClass)?.currentWeightPct,
  }))
}

function buildProjectedMix(
  buckets: PortfolioContributionPlan['buckets'] | PortfolioManualContributionPreview['buckets'],
): MixSegment[] {
  return MIX_ASSET_CLASSES.map((assetClass) => ({
    assetClass,
    weightPct: buckets.find((bucket) => bucket.assetClass === assetClass)?.projectedWeightPct,
  }))
}

function formatMixSentence(mix: MixSegment[]) {
  return mix
    .map((segment) => `${formatPercent(segment.weightPct, { maximumFractionDigits: 1 })} ${labelAssetClass(segment.assetClass).toLowerCase()}`)
    .join(' · ')
}
