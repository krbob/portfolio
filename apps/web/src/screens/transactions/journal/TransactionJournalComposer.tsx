import { useState, type FormEvent } from 'react'
import type { Account, Instrument } from '../../../api/write-model'
import { Modal } from '../../../components/ui/Modal'
import { formatCurrency, formatDate, formatNumber } from '../../../lib/format'
import { labelTransactionType } from '../../../lib/labels'
import { formatMessage, t } from '../../../lib/messages'
import { usePortfolioDay } from '../../../lib/portfolio-day'
import {
  badge,
  badgeVariants,
  btnGhost,
  btnPrimary,
  btnSecondary,
  input,
  label as labelClass,
} from '../../../lib/styles'
import {
  type transactionFormRules,
  type buildRedeemPreview,
  transactionTypes,
  type TransactionFormState,
} from '../transactions-helpers'

interface TransactionJournalComposerProps {
  open: boolean
  editingTransactionId: string | null
  form: TransactionFormState
  sortedAccountOptions: Account[]
  selectableInstrumentOptions: Instrument[]
  sellAvailabilityByInstrumentId: ReadonlyMap<string, string>
  selectedSellAvailableQuantity: string | null
  sellQuantityExceedsAvailable: boolean
  rules: ReturnType<typeof transactionFormRules>
  decimalSeparator: '.' | ','
  grossAmountMode: 'auto' | 'manual'
  showSettlementDateField: boolean
  selectedRedeemLots: Array<{
    purchaseDate: string
    quantity: string
    costBasisPln?: string | null
    costBasisComplete?: boolean | null
    currentValuePln?: string | null
    unrealizedGainPln?: string | null
    valuationIssue?: string | null
  }>
  redeemPreview: ReturnType<typeof buildRedeemPreview>
  isHoldingsLoading: boolean
  refreshingLots?: boolean
  holdingsErrorMessage: string | null
  redeemableEdoHoldingsCount: number
  hasSelectedRedeemHolding: boolean
  createPending: boolean
  updatePending: boolean
  submitErrorMessage: string | null
  onClose: () => void
  onSubmit: (event: FormEvent<HTMLFormElement>) => void
  onAccountChange: (accountId: string) => void
  onTypeChange: (type: string) => void
  onTradeDateChange: (tradeDate: string) => void
  onInstrumentChange: (instrumentId: string) => void
  onQuantityChange: (quantity: string) => void
  onUnitPriceChange: (unitPrice: string) => void
  onGrossAmountChange: (grossAmount: string) => void
  onApplySuggestedGrossAmount: () => void
  onFeeAmountChange: (feeAmount: string) => void
  onTaxAmountChange: (taxAmount: string) => void
  onCurrencyChange: (currency: string) => void
  onFxRateChange: (fxRateToPln: string) => void
  onNotesChange: (notes: string) => void
  onOpenSettlementDateField: () => void
  onResetSettlementDateToTradeDate: () => void
  onSettlementDateChange: (settlementDate: string) => void
}

function transactionHint(type: string) {
  if (type === 'TAX') return t('journal.taxPaymentHint')
  if (type === 'SELL') return t('journal.saleTaxHint')
  return null
}

export function TransactionJournalComposer({
  open,
  editingTransactionId,
  form,
  sortedAccountOptions,
  selectableInstrumentOptions,
  sellAvailabilityByInstrumentId,
  selectedSellAvailableQuantity,
  sellQuantityExceedsAvailable,
  rules,
  decimalSeparator,
  grossAmountMode,
  showSettlementDateField,
  selectedRedeemLots,
  redeemPreview,
  isHoldingsLoading,
  refreshingLots,
  holdingsErrorMessage,
  redeemableEdoHoldingsCount,
  hasSelectedRedeemHolding,
  createPending,
  updatePending,
  submitErrorMessage,
  onClose,
  onSubmit,
  onAccountChange,
  onTypeChange,
  onTradeDateChange,
  onInstrumentChange,
  onQuantityChange,
  onUnitPriceChange,
  onGrossAmountChange,
  onApplySuggestedGrossAmount,
  onFeeAmountChange,
  onTaxAmountChange,
  onCurrencyChange,
  onFxRateChange,
  onNotesChange,
  onOpenSettlementDateField,
  onResetSettlementDateToTradeDate,
  onSettlementDateChange,
}: TransactionJournalComposerProps) {
  const portfolioDay = usePortfolioDay()
  const { requiresInstrument, optionalInstrument, requiresNote, keepsFraction, quantityValid } = rules
  const [optionalOpen, setOptionalOpen] = useState(() =>
    !!(Number(form.feeAmount) || Number(form.taxAmount) || (!requiresNote && form.notes) || showSettlementDateField),
  )
  const scheduled = form.tradeDate > portfolioDay
  function displayUnits(quantity: string) {
    const [whole, fraction] = quantity.split('.')
    const digits = fraction?.replace(/0+$/, '')
    return digits ? whole + decimalSeparator + digits : whole
  }
  function selectUnits(quantity: string) {
    // Preserve the imported representation, e.g. 1.500, when a shortcut selects the same quantity.
    if (!keepsFraction || displayUnits(quantity) !== displayUnits(form.quantity)) onQuantityChange(quantity)
  }
  const redeemQuantityExceedsAvailable = form.type === 'REDEEM' && redeemPreview.hasShortfall
  const canSubmit =
    rules.valid &&
    (form.type !== 'SELL' || selectedSellAvailableQuantity != null) &&
    (form.type !== 'REDEEM' || (hasSelectedRedeemHolding && !isHoldingsLoading && !refreshingLots && !holdingsErrorMessage)) &&
    !sellQuantityExceedsAvailable &&
    !redeemQuantityExceedsAvailable

  return (
    <Modal
      open={open}
      onClose={onClose}
      title={editingTransactionId ? t('journal.editTransaction') : t('journal.newTransaction')}
      variant="editor"
      size="2xl"
      footer={
          <div className="flex w-full items-center justify-between gap-2">
            <button
              className={btnPrimary}
              type="submit" form="transaction-form"
              disabled={!canSubmit || createPending || updatePending}
            >
              {createPending || updatePending
                ? t('common.saving')
                : editingTransactionId
                  ? t('journal.saveChanges')
                  : t('journal.addTransaction')}
            </button>

            <button type="button" className={btnSecondary} onClick={onClose}>
              {editingTransactionId ? t('journal.cancelEdit') : t('journal.closeEditor')}
            </button>
          </div>
      }
    >
      <div className="space-y-5">
        <div className="space-y-2 text-sm text-ui-text-secondary">
          {transactionHint(form.type) && <p>{transactionHint(form.type)}</p>}
          {scheduled && (
            <p role="status" className="flex flex-wrap items-baseline gap-2">
              <span className={`${badge} ${badgeVariants.warning}`}>{t('journal.scheduled')}</span>
              <span className="min-w-48 flex-1">{t('journal.scheduledHint')}</span>
            </p>
          )}
        </div>

        <form id="transaction-form" className="grid grid-cols-1 gap-3 sm:grid-cols-2 [&>*]:min-w-0" onSubmit={onSubmit}>
          <label>
            <span className={labelClass}>{t('journal.account')}</span>
            <select
              className={input}
              value={form.accountId}
              onChange={(event) => onAccountChange(event.target.value)}
              required
            >
              <option value="">{t('journal.selectAccount')}</option>
              {sortedAccountOptions.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name}{sortedAccountOptions.some(a => a.id !== account.id && a.name === account.name) && ' · ' + account.id}
                </option>
              ))}
            </select>
          </label>

          <label>
            <span className={labelClass}>{t('journal.type')}</span>
            <select className={input} value={form.type} onChange={(event) => onTypeChange(event.target.value)}>
              {transactionTypes.map((type) => (
                <option key={type} value={type}>
                  {labelTransactionType(type)}
                </option>
              ))}
            </select>
          </label>

          <label className="overflow-hidden">
            <span className={labelClass}>{t('journal.tradeDate')}</span>
            <input
              className={input}
              type="date"
              value={form.tradeDate}
              onChange={(event) => onTradeDateChange(event.target.value)}
              required
            />
          </label>

          {(requiresInstrument || optionalInstrument) && (
            <label>
              <span className={labelClass}>{t(optionalInstrument ? 'journal.optionalInstrument' : 'journal.instrument')}</span>
              <select
                className={input}
                aria-label={t(optionalInstrument ? 'journal.optionalInstrument' : 'journal.instrument')}
                value={form.instrumentId}
                onChange={(event) => onInstrumentChange(event.target.value)}
                required={requiresInstrument}
              >
                <option value="">{t(optionalInstrument ? 'journal.noInstrument' : 'journal.selectInstrument')}</option>
                {selectableInstrumentOptions.map((instrument) => (
                  <option key={instrument.id} value={instrument.id}>
                    {form.type === 'SELL'
                      ? `${instrument.name} · ${formatMessage(t('journal.availableToSellOption'), {
                          quantity: formatNumber(sellAvailabilityByInstrumentId.get(instrument.id) ?? '0', {
                            minimumFractionDigits: 0, maximumFractionDigits: 8,
                          }),
                        })}`
                      : instrument.name}{selectableInstrumentOptions.some(item => item.id !== instrument.id && item.name === instrument.name) && ' · ' + instrument.id}
                  </option>
                ))}
              </select>
              {form.type === 'SELL' && form.accountId !== '' && form.tradeDate !== '' && selectableInstrumentOptions.length === 0 && (
                <span className="mt-1 block text-xs text-zinc-400">{t('journal.noSellableInstruments')}</span>
              )}
            </label>
          )}

          {requiresInstrument && (
            <div>
              <label>
                <span className={labelClass}>{t('journal.quantity')}</span>
                <input
                  className={input}
                  inputMode="numeric"
                  aria-invalid={!!form.quantity && !quantityValid}
                  value={form.quantity}
                  onChange={(event) => onQuantityChange(event.target.value)}
                  placeholder="10"
                  required
                />
              </label>
              <p className="mt-1 text-xs text-zinc-400">{t(keepsFraction ? 'journal.keptFraction' : 'journal.wholeUnitsOnly')}</p>
              {form.quantity && !quantityValid && <p role="alert" className="text-sm text-ui-negative">{t('ui.whole')}</p>}
              {form.type === 'SELL' && selectedSellAvailableQuantity != null && (
                <p
                  className={`mt-1 text-xs ${sellQuantityExceedsAvailable ? 'text-red-400' : 'text-zinc-400'}`}
                  role={sellQuantityExceedsAvailable ? 'alert' : undefined}
                  aria-live="polite"
                >
                  {formatMessage(t('journal.sellAvailability'), {
                    date: formatDate(form.tradeDate),
                    quantity: formatNumber(selectedSellAvailableQuantity, { minimumFractionDigits: 0, maximumFractionDigits: 8 }),
                  })}
                  {sellQuantityExceedsAvailable ? ` ${t('journal.sellQuantityExceeded')}` : ''}
                </p>
              )}
            </div>
          )}

          {form.type === 'REDEEM' && (
            <div className="col-span-full rounded-xl border border-zinc-800 bg-zinc-950/40 p-4">
              <div className="flex flex-col gap-3 lg:flex-row lg:items-start lg:justify-between">
                <div>
                  <p className="text-sm font-medium text-zinc-200">{t('journal.activeEdoLots')}</p>
                  <p className="mt-1 text-sm text-zinc-400">{t('journal.redeemFifoHint')}</p>
                </div>

                {selectedRedeemLots.length > 0 && (
                  <button
                    type="button"
                    className={btnGhost}
                    onClick={() => selectUnits(redeemPreview.totalAvailableQuantity)}
                  >
                    {t('journal.redeemAll')}
                  </button>
                )}
              </div>

              {isHoldingsLoading ? (
                <p className="mt-4 text-sm text-zinc-400">{t('journal.loadingEdoLots')}</p>
              ) : holdingsErrorMessage ? (
                <p className="mt-4 text-sm text-amber-300">
                  {formatMessage(t('journal.edoLotsError'), { message: holdingsErrorMessage })}
                </p>
              ) : form.accountId === '' ? (
                <p className="mt-4 text-sm text-zinc-400">{t('journal.selectAccountForLots')}</p>
              ) : redeemableEdoHoldingsCount === 0 ? (
                <p className="mt-4 text-sm text-zinc-400">{t('journal.noEdoLots')}</p>
              ) : !hasSelectedRedeemHolding ? (
                <p className="mt-4 text-sm text-zinc-400">{t('journal.selectEdoSeries')}</p>
              ) : (
                <div className="mt-4 space-y-4">
                  <div className="grid gap-3 lg:grid-cols-3">
                    <div className="rounded-xl border border-zinc-800 bg-zinc-950/60 p-3">
                      <p className="text-xs uppercase tracking-wider text-zinc-400">{t('journal.availableUnits')}</p>
                      <p className="mt-2 text-lg font-semibold text-zinc-100">
                        {displayUnits(redeemPreview.totalAvailableQuantity)}
                      </p>
                    </div>
                    <div className="rounded-xl border border-zinc-800 bg-zinc-950/60 p-3">
                      <p className="text-xs uppercase tracking-wider text-zinc-400">{t('journal.selectedForRedemption')}</p>
                      <p className="mt-2 text-lg font-semibold text-zinc-100">
                        {displayUnits(redeemPreview.requestedQuantity)}
                      </p>
                    </div>
                    <div className="rounded-xl border border-zinc-800 bg-zinc-950/60 p-3">
                      <p className="text-xs uppercase tracking-wider text-zinc-400">{t('journal.previewShortfall')}</p>
                      <p className="mt-2 text-lg font-semibold text-zinc-100">
                        {displayUnits(redeemPreview.unmatchedQuantity)}
                      </p>
                    </div>
                  </div>

                  <div className="space-y-3">
                    {selectedRedeemLots.map((lot) => {
                      const lotPreview = redeemPreview.byPurchaseDate.get(lot.purchaseDate)
                      const fullyConsumed =
                        lotPreview != null &&
                        lotPreview.consumedQuantity !== '0' &&
                        lotPreview.remainingQuantity === '0'

                      return (
                        <div key={lot.purchaseDate} className="rounded-xl border border-zinc-800 bg-zinc-950/60 p-3">
                          <div className="flex flex-col gap-3 lg:flex-row lg:items-start lg:justify-between">
                            <div>
                              <p className="text-sm font-medium text-zinc-100">{formatDate(lot.purchaseDate)}</p>
                              <p className="mt-1 text-sm text-zinc-400">
                                {`${displayUnits(lot.quantity)} ${t('journal.lotUnits')}`}
                                {lot.costBasisPln != null && lot.costBasisComplete !== false && ` · ${t('journal.lotCost')} ${formatCurrency(lot.costBasisPln, 'PLN')}`}
                              </p>
                              {lot.costBasisComplete === false && <p className="text-sm text-ui-highlight">{t('ui.costIncomplete')}</p>}
                              {lot.costBasisPln != null && (
                                <p className="mt-1 text-sm text-zinc-400">
                                  {lot.currentValuePln != null
                                    ? `${t('journal.lotCurrentValue')} ${formatCurrency(lot.currentValuePln, 'PLN')} · ${t('journal.lotPL')} ${formatCurrency(lot.costBasisComplete === false ? null : lot.unrealizedGainPln, 'PLN')}`
                                    : lot.valuationIssue ?? t('journal.lotValuationUnavailable')}
                                </p>
                              )}
                            </div>

                            <div className="flex flex-wrap items-center gap-2">
                              {lotPreview != null && lotPreview.consumedQuantity !== '0' && (
                                <span className={badge}>
                                  {fullyConsumed
                                    ? t('journal.fullyConsumedFifo')
                                    : formatMessage(t('journal.fifoUnits'), { count: displayUnits(lotPreview.consumedQuantity) })}
                                </span>
                              )}
                              <button
                                type="button"
                                className={btnGhost}
                                onClick={() => selectUnits(lot.quantity)}
                              >
                                {formatMessage(t('journal.redeemThisLot'), { count: displayUnits(lot.quantity) })}
                              </button>
                            </div>
                          </div>

                          {lotPreview != null && lotPreview.consumedQuantity !== '0' && (
                            <p className="mt-3 text-sm text-zinc-400">
                              {formatMessage(t('journal.fifoRemainder'), { count: displayUnits(lotPreview.remainingQuantity) })}
                            </p>
                          )}
                        </div>
                      )
                    })}
                  </div>

                  {redeemPreview.hasShortfall && (
                    <p className="text-sm text-red-400" role="alert">
                      {formatMessage(t('journal.quantityExceedsLots'), { count: displayUnits(redeemPreview.unmatchedQuantity) })}
                    </p>
                  )}
                </div>
              )}
            </div>
          )}

          {requiresInstrument && (
            <label>
              <span className={labelClass}>{t('journal.unitPrice')}</span>
              <input
                className={input}
                inputMode="decimal"
                value={form.unitPrice}
                onChange={(event) => onUnitPriceChange(event.target.value)}
                placeholder={decimalSeparator === ',' ? '123,45' : '123.45'}
                required
              />
            </label>
          )}

          <div>
            <label className={labelClass} htmlFor="transaction-gross-amount">
              {t('journal.grossAmount')}
            </label>
            <input
              id="transaction-gross-amount"
              className={input}
              inputMode="decimal"
              value={form.grossAmount}
              onChange={(event) => onGrossAmountChange(event.target.value)}
              placeholder={decimalSeparator === ',' ? '246,90' : '246.90'}
              required
            />
            {requiresInstrument && (
              <div className="mt-1 flex flex-wrap items-center justify-between gap-1 text-xs text-zinc-400">
                <span>{grossAmountMode === 'auto' ? t('journal.grossAmountAuto') : t('journal.grossAmountManual')}</span>
                <button type="button" className={btnGhost} onClick={onApplySuggestedGrossAmount}>
                  {t('journal.recalculate')}
                </button>
              </div>
            )}
          </div>

          <label>
            <span className={labelClass}>{t('journal.currency')}</span>
            <input
              className={input}
              value={form.currency}
              onChange={(event) => onCurrencyChange(event.target.value)}
              maxLength={3}
              required
            />
          </label>

          {form.currency !== 'PLN' && (
            <div>
              <label className={labelClass} htmlFor="transaction-fx-rate-to-pln">
                {t('journal.fxRateToPln')}
              </label>
              <input
                id="transaction-fx-rate-to-pln"
                className={input}
                inputMode="decimal"
                value={form.fxRateToPln}
                onChange={(event) => onFxRateChange(event.target.value)}
                placeholder={decimalSeparator === ',' ? '4,0321' : '4.0321'}
              />
              <p className="mt-1 text-xs text-zinc-400">{t('journal.fxRateHint')}</p>
            </div>
          )}

          {requiresNote && (
            <label className="col-span-full">
              <span className={labelClass}>{t('journal.correctionNote')}</span>
              <input
                className={input}
                value={form.notes}
                onChange={(event) => onNotesChange(event.target.value)}
                required
              />
            </label>
          )}

          <details className="col-span-full" open={optionalOpen} onToggle={event => setOptionalOpen(event.currentTarget.open)}>
            <summary className="py-3 text-sm text-ui-action">{t(requiresNote ? 'journal.costsAndSettlement' : 'ui.optional')}</summary>
            <div className="grid grid-cols-1 gap-3 sm:grid-cols-2">
          <label>
            <span className={labelClass}>{t('journal.feeAmount')}</span>
            <input
              className={input}
              inputMode="decimal"
              value={form.feeAmount}
              onChange={(event) => onFeeAmountChange(event.target.value)}
              placeholder={decimalSeparator === ',' ? '0,00' : '0.00'}
            />
          </label>

          <label>
            <span className={labelClass}>{t('journal.taxAmount')}</span>
            <input
              className={input}
              inputMode="decimal"
              value={form.taxAmount}
              onChange={(event) => onTaxAmountChange(event.target.value)}
              placeholder={decimalSeparator === ',' ? '0,00' : '0.00'}
            />
          </label>

          {!requiresNote && (
            <label className="col-span-full">
              <span className={labelClass}>{t('journal.notes')}</span>
              <input
                className={input}
                value={form.notes}
                onChange={(event) => onNotesChange(event.target.value)}
                placeholder={t('journal.notesPlaceholder')}
              />
            </label>
          )}

          <div className="col-span-full rounded-xl border border-zinc-800 bg-zinc-950/40 p-4">
            <div className="flex flex-col gap-3 lg:flex-row lg:items-center lg:justify-between">
              <div>
                <p className="text-sm font-medium text-zinc-200">{t('journal.settlementDate')}</p>
                <p className="mt-1 text-sm text-zinc-400">
                  {showSettlementDateField ? t('journal.settlementCustomHint') : t('journal.settlementDefaultHint')}
                </p>
              </div>

              {showSettlementDateField ? (
                <button type="button" className={btnGhost} onClick={onResetSettlementDateToTradeDate}>
                  {t('journal.useTradeDate')}
                </button>
              ) : (
                <button type="button" className={btnGhost} onClick={onOpenSettlementDateField}>
                  {t('journal.setAnotherDate')}
                </button>
              )}
            </div>

            {showSettlementDateField && (
              <div className="mt-4 grid gap-3 lg:max-w-sm">
                <label>
                  <span className={labelClass}>{t('journal.settlementDate')}</span>
                  <input
                    className={input}
                    type="date"
                    value={form.settlementDate}
                    onChange={(event) => onSettlementDateChange(event.target.value)}
                  />
                </label>
              </div>
            )}
          </div>

            </div>
          </details>
          {submitErrorMessage && (
            <p className="col-span-full text-sm text-red-400" role="alert">
              {submitErrorMessage}
            </p>
          )}
        </form>
      </div>
    </Modal>
  )
}
