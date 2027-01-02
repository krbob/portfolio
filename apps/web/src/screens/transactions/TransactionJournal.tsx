import { useUnsavedChanges } from '../../lib/unsaved-changes'
import { Modal } from '../../components/ui/Modal'
import { formatCurrency, formatDate, formatDateTime, formatNumber } from '../../lib/format'
import { labelTransactionType } from '../../lib/labels'
import { formatMessage, t } from '../../lib/messages'
import { badge, btnDanger, btnPrimary } from '../../lib/styles'
import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react'
import { useLocation, useNavigate } from 'react-router-dom'
import { useQuery, type UseMutationResult } from '@tanstack/react-query'
import { previewEdoRedemptionLots } from '../../api/write-model'
import type { Account, Instrument, Transaction } from '../../api/write-model'
import type { CreateTransactionPayload, UpdateTransactionPayload } from '../../api/write-model'
import { usePortfolioHoldings } from '../../hooks/use-read-model'
import { useI18n } from '../../lib/i18n'
import { usePortfolioDay } from '../../lib/portfolio-day'
import type { TransactionComposerDraft, TransactionRouteState } from '../../lib/transaction-composer'
import {
  buildRedeemPreview,
  buildInstrumentAvailabilityAsOf,
  compareAccountsByDisplayOrder,
  compareEdoLotsByPurchaseDate,
  compareInstrumentsByName,
  compareJournalRows,
  createInitialTransactionForm,
  initialJournalFilters,
  formatTransactionSubmitError,
  multiplyDecimalInputs,
  normalizeDecimalForPayload,
  transactionFormRules,
  normalizeOptionalDecimalForPayload,
  quantityExceedsAvailability,
  type JournalFilters,
  type JournalRow,
} from './transactions-helpers'
import { TransactionJournalComposer } from './journal/TransactionJournalComposer'
import { TransactionJournalReview } from './journal/TransactionJournalReview'
import { DangerConfirmInline } from '../../components/DangerConfirmInline'

export interface TransactionJournalProps {
  accounts: Account[]
  instruments: Instrument[]
  transactions: Transaction[]
  holdingsQuery: ReturnType<typeof usePortfolioHoldings>
  createTransactionMutation: UseMutationResult<Transaction, Error, CreateTransactionPayload>
  updateTransactionMutation: UseMutationResult<Transaction, Error, UpdateTransactionPayload>
  deleteTransactionMutation: UseMutationResult<void, Error, string>
}

export function TransactionJournal({
  accounts,
  instruments,
  transactions,
  holdingsQuery,
  createTransactionMutation,
  updateTransactionMutation,
  deleteTransactionMutation,
}: TransactionJournalProps) {
  const { language } = useI18n()
  const location = useLocation()
  const navigate = useNavigate()

  const [form, setForm] = useState(() => createInitialTransactionForm())
  const [editingTransaction, setEditingTransaction] = useState<Transaction | null>(null)
  const editingTransactionId = editingTransaction?.id ?? null
  const [pendingDeleteTransactionId, setPendingDeleteTransactionId] = useState<string | null>(null)
  const [journalFilters, setJournalFilters] = useState(initialJournalFilters)
  const [currentPage, setCurrentPage] = useState(1)
  const [showComposer, setShowComposer] = useState(false)
  const [showSettlementDateField, setShowSettlementDateField] = useState(false)
  const [hasCustomSettlementDate, setHasCustomSettlementDate] = useState(false)
  const [grossAmountMode, setGrossAmountMode] = useState<'auto' | 'manual'>('auto')

  const routeState = (location.state as TransactionRouteState | null) ?? {}
  const pendingTransactionDraft = routeState.transactionDraft ?? null

  const composerOpen = showComposer || editingTransactionId != null
  const [original, setOriginal] = useState(form)
  const dirty = composerOpen && (Object.keys(form) as Array<keyof typeof form>).some(key => form[key] !== original[key])
  useUnsavedChanges(dirty)
  const rules = transactionFormRules(form, editingTransaction)
  const { requiresInstrument, optionalInstrument } = rules
  const decimalSeparator = language === 'pl' ? ',' : '.'
  const accountOptions = accounts
  const instrumentOptions = instruments

  const sortedAccountOptions = useMemo(
    () => [...accountOptions].sort(compareAccountsByDisplayOrder),
    [accountOptions],
  )
  const lastUsedByInstrumentId = useMemo(() => {
    const map = new Map<string, string>()
    for (const tx of transactions) {
      if (tx.instrumentId && (!map.has(tx.instrumentId) || tx.tradeDate > map.get(tx.instrumentId)!)) {
        map.set(tx.instrumentId, tx.tradeDate)
      }
    }
    return map
  }, [transactions])

  const sortedInstrumentOptions = useMemo(() => {
    return [...instrumentOptions].sort((a, b) => {
      const aDate = lastUsedByInstrumentId.get(a.id)
      const bDate = lastUsedByInstrumentId.get(b.id)
      if (aDate && bDate) return bDate.localeCompare(aDate)
      if (aDate) return -1
      if (bDate) return 1
      return compareInstrumentsByName(a, b)
    })
  }, [instrumentOptions, lastUsedByInstrumentId])

  const suggestedGrossAmount = useMemo(() => {
    if (!requiresInstrument) {
      return ''
    }

    return multiplyDecimalInputs(form.quantity, form.unitPrice, decimalSeparator)
  }, [decimalSeparator, form.quantity, form.unitPrice, requiresInstrument])

  const accountNameById = useMemo(
    () => new Map(accountOptions.map((account) => [account.id, account.name])),
    [accountOptions],
  )
  const instrumentById = useMemo(
    () => new Map(instrumentOptions.map((instrument) => [instrument.id, instrument])),
    [instrumentOptions],
  )

  const portfolioDay = usePortfolioDay()
  // Current holdings already include the transaction being edited and omit scheduled purchases.
  // Keep the draft preview across UTC midnight until today's holdings have arrived.
  const datedRedemption = form.type === 'REDEEM' && (
    editingTransactionId != null || form.tradeDate !== portfolioDay || holdingsQuery.dataUpdatedAt < Date.parse(portfolioDay)
  )
  const lotRequest = { accountId: form.accountId, tradeDate: form.tradeDate, excludeTransactionId: editingTransactionId }
  const datedLots = useQuery({
    queryKey: ['transactions', 'edo-lots', lotRequest],
    queryFn: ({ signal }) => previewEdoRedemptionLots(lotRequest, signal),
    enabled: composerOpen && datedRedemption && !!form.accountId && !!form.tradeDate,
    placeholderData: undefined,
    staleTime: 0,
  })
  const lotsQuery = datedRedemption ? datedLots : holdingsQuery
  const redeemableLots = useMemo(() => {
    if (form.type !== 'REDEEM' || !form.accountId || !form.tradeDate) return []
    if (datedRedemption) return datedLots.data ?? []
    return (holdingsQuery.data ?? [])
      .filter((holding) => holding.kind === 'BOND_EDO' && holding.accountId === form.accountId)
      .flatMap((holding) => (holding.edoLots ?? []).map((lot) => ({
        ...lot, instrumentId: holding.instrumentId,
      })))
  }, [datedLots.data, datedRedemption, form.accountId, form.tradeDate, form.type, holdingsQuery.data])

  const redeemableInstrumentIds = useMemo(
    () => new Set(redeemableLots.map((lot) => lot.instrumentId)),
    [redeemableLots],
  )

  const sellAvailabilityByInstrumentId = useMemo(
    () =>
      buildInstrumentAvailabilityAsOf(
        transactions,
        form.accountId,
        form.tradeDate,
        editingTransactionId,
      ),
    [editingTransactionId, form.accountId, form.tradeDate, transactions],
  )

  const selectableInstrumentOptions = useMemo(() => {
    if (form.type === 'REDEEM') {
      return sortedInstrumentOptions.filter((instrument) => redeemableInstrumentIds.has(instrument.id))
    }
    if (form.type === 'SELL') {
      return sortedInstrumentOptions.filter(
        (instrument) =>
          instrument.kind !== 'BOND_EDO' && sellAvailabilityByInstrumentId.has(instrument.id),
      )
    }
    return sortedInstrumentOptions
  }, [form.type, redeemableInstrumentIds, sellAvailabilityByInstrumentId, sortedInstrumentOptions])

  const selectedSellAvailableQuantity =
    form.type === 'SELL' && form.instrumentId !== ''
      ? sellAvailabilityByInstrumentId.get(form.instrumentId) ?? null
      : null
  const sellQuantityExceedsAvailable =
    form.type === 'SELL' && quantityExceedsAvailability(form.quantity, selectedSellAvailableQuantity)

  const selectedRedeemLots = useMemo(
    () => redeemableLots.filter((lot) => lot.instrumentId === form.instrumentId).sort(compareEdoLotsByPurchaseDate),
    [form.instrumentId, redeemableLots],
  )
  const redeemPreview = useMemo(
    () => buildRedeemPreview(selectedRedeemLots, form.quantity),
    [form.quantity, selectedRedeemLots],
  )

  const journalRows = useMemo<JournalRow[]>(() => {
    return (transactions ?? []).map((transaction) => {
      const instrument = transaction.instrumentId ? instrumentById.get(transaction.instrumentId) ?? null : null
      return {
        transaction,
        accountName: accountNameById.get(transaction.accountId) ?? transaction.accountId.slice(0, 8),
        instrumentName: instrument?.name ?? null,
        instrumentSymbol: instrument?.symbol ?? null,
      }
    })
  }, [transactions, accountNameById, instrumentById])

  const entry = new URLSearchParams(location.search).get('entry')
  const selected = entry ? journalRows.find(row => row.transaction.id === entry) : undefined
  function closeDetails() {
    setPendingDeleteTransactionId(null)
    const params = new URLSearchParams(location.search)
    params.delete('entry')
    navigate({ search: params.toString() }, { replace: true })
  }

  const transaction = selected?.transaction
  const currencyOptions = useMemo(() => {
    return Array.from(new Set(journalRows.map((row) => row.transaction.currency))).sort()
  }, [journalRows])

  const filteredRows = useMemo(() => {
    const search = journalFilters.search.trim().toLowerCase()
    return journalRows.filter((row) => {
      if (journalFilters.accountId !== 'ALL' && row.transaction.accountId !== journalFilters.accountId) {
        return false
      }
      if (
        journalFilters.instrumentId !== 'ALL' &&
        (row.transaction.instrumentId ?? '') !== journalFilters.instrumentId
      ) {
        return false
      }
      if (journalFilters.type !== 'ALL' && row.transaction.type !== journalFilters.type) {
        return false
      }
      if (journalFilters.currency !== 'ALL' && row.transaction.currency !== journalFilters.currency) {
        return false
      }
      if (search === '') {
        return true
      }

      const haystack = [
        row.transaction.type,
        labelTransactionType(row.transaction.type),
        row.transaction.id,
        row.transaction.tradeDate,
        row.transaction.settlementDate ?? '',
        row.transaction.grossAmount,
        row.transaction.quantity ?? '',
        row.transaction.unitPrice ?? '',
        row.transaction.currency,
        row.transaction.notes,
        row.accountName,
        row.instrumentName ?? '',
        row.instrumentSymbol ?? '',
      ]
        .join(' ')
        .toLowerCase()

      return haystack.includes(search)
    })
  }, [journalFilters, journalRows])

  const sortedRows = useMemo(() => {
    const rows = [...filteredRows]
    rows.sort((left, right) => compareJournalRows(left, right, journalFilters.sort))
    return rows
  }, [filteredRows, journalFilters.sort])

  const pageSize = Number(journalFilters.pageSize)
  const totalPages = Math.max(1, Math.ceil(sortedRows.length / pageSize))
  const pagedRows = useMemo(() => {
    const start = (currentPage - 1) * pageSize
    return sortedRows.slice(start, start + pageSize)
  }, [currentPage, pageSize, sortedRows])

  const rawSubmitErrorMessage = createTransactionMutation.error?.message ?? updateTransactionMutation.error?.message ?? null
  const submitErrorMessage = rawSubmitErrorMessage == null
    ? null
    : formatTransactionSubmitError(rawSubmitErrorMessage)
  const deleteErrorMessage = deleteTransactionMutation.error?.message ?? null
  const holdingsErrorMessage = lotsQuery.error?.message ?? null

  const openComposerWithDraft = useCallback((draft: TransactionComposerDraft | null) => {
    setPendingDeleteTransactionId(null)
    setEditingTransaction(null)
    const customDate = !!draft?.settlementDate && draft.settlementDate !== draft.tradeDate
    setShowSettlementDateField(customDate)
    setHasCustomSettlementDate(customDate)
    setGrossAmountMode(draft?.grossAmount ? 'manual' : 'auto')
    const initialForm = createInitialTransactionForm()
    const draftInstrument = draft?.instrumentId ? instrumentOptions.find((i) => i.id === draft.instrumentId) : null
    const defaultUnitPrice = draft?.unitPrice ?? (draftInstrument?.kind === 'BOND_EDO' ? '100' : initialForm.unitPrice)
    const draftForm = {
      ...initialForm,
      accountId: draft?.accountId ?? initialForm.accountId,
      instrumentId: draft?.instrumentId ?? initialForm.instrumentId,
      type: draft?.type ?? initialForm.type,
      tradeDate: draft?.tradeDate ?? initialForm.tradeDate,
      settlementDate: draft?.settlementDate ?? draft?.tradeDate ?? initialForm.settlementDate,
      quantity: draft?.quantity ?? initialForm.quantity,
      unitPrice: defaultUnitPrice,
      grossAmount: draft?.grossAmount ?? initialForm.grossAmount,
      feeAmount: draft?.feeAmount ?? initialForm.feeAmount,
      taxAmount: draft?.taxAmount ?? initialForm.taxAmount,
      currency: draft?.currency ?? initialForm.currency,
      fxRateToPln: draft?.fxRateToPln ?? initialForm.fxRateToPln,
      notes: draft?.notes ?? initialForm.notes,
    }
    setOriginal(draftForm)
    setForm(draftForm)
    setShowComposer(true)
  }, [instrumentOptions])

  useEffect(() => {
    if (!requiresInstrument || grossAmountMode !== 'auto') {
      return
    }

    setForm((current) =>
      current.grossAmount === suggestedGrossAmount
        ? current
        : {
            ...current,
            grossAmount: suggestedGrossAmount,
          },
    )
  }, [grossAmountMode, requiresInstrument, suggestedGrossAmount])

  useEffect(() => {
    if (!requiresInstrument || form.instrumentId === '') {
      return
    }

    // Keep an edited instrument selected while its date-specific inventory is loading.
    if (form.type === 'REDEEM' && (lotsQuery.isPending || lotsQuery.isError)) return

    if (selectableInstrumentOptions.some((instrument) => instrument.id === form.instrumentId)) {
      return
    }

    setForm((current) => ({
      ...current,
      instrumentId: '',
    }))
  }, [form.instrumentId, form.type, lotsQuery.isPending, lotsQuery.isError, requiresInstrument, selectableInstrumentOptions])

  useEffect(() => {
    setCurrentPage(1)
  }, [
    journalFilters.accountId,
    journalFilters.currency,
    journalFilters.instrumentId,
    journalFilters.pageSize,
    journalFilters.search,
    journalFilters.sort,
    journalFilters.type,
  ])

  useEffect(() => {
    if (currentPage > totalPages) {
      setCurrentPage(totalPages)
    }
  }, [currentPage, totalPages])

  useEffect(() => {
    if (pendingTransactionDraft == null) {
      return
    }
    if (accounts == null || instruments == null) {
      return
    }
    openComposerWithDraft(pendingTransactionDraft)
    navigate(
      {
        pathname: location.pathname,
        search: location.search,
        hash: location.hash,
      },
      { replace: true },
    )
  }, [
    accounts,
    instruments,
    location.hash,
    location.pathname,
    location.search,
    navigate,
    openComposerWithDraft,
    pendingTransactionDraft,
  ])

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (
      !rules.valid || createTransactionMutation.isPending || updateTransactionMutation.isPending ||
      (form.type === 'SELL' &&
        (selectedSellAvailableQuantity == null || sellQuantityExceedsAvailable)) ||
      (form.type === 'REDEEM' && (!selectedRedeemLots.length || lotsQuery.isError || lotsQuery.isFetching || redeemPreview.unmatchedQuantity > 0))
    ) {
      return
    }

    const unchangedType = editingTransaction?.type === form.type ? editingTransaction : null
    const payload = {
      accountId: form.accountId,
      instrumentId: requiresInstrument || optionalInstrument ? form.instrumentId || null : unchangedType?.instrumentId ?? null,
      type: form.type,
      tradeDate: form.tradeDate,
      settlementDate: editingTransaction?.settlementDate === null && !hasCustomSettlementDate
        ? null : form.settlementDate || null,
      quantity: requiresInstrument ? normalizeOptionalDecimalForPayload(form.quantity) : unchangedType?.quantity ?? null,
      unitPrice: requiresInstrument ? normalizeOptionalDecimalForPayload(form.unitPrice) : unchangedType?.unitPrice ?? null,
      grossAmount: normalizeDecimalForPayload(form.grossAmount),
      feeAmount: normalizeDecimalForPayload(form.feeAmount),
      taxAmount: normalizeDecimalForPayload(form.taxAmount),
      currency: form.currency,
      fxRateToPln: form.currency === 'PLN' ? null : normalizeOptionalDecimalForPayload(form.fxRateToPln),
      notes: form.notes,
    }

    if (editingTransactionId) {
      updateTransactionMutation.mutate(
        {
          id: editingTransactionId,
          ...payload,
        },
        {
          onSuccess: () => closeComposer(),
        },
      )
      return
    }

    createTransactionMutation.mutate(payload, {
      onSuccess: () => closeComposer(),
    })
  }

  function startEditing(transaction: Transaction) {
    const settlementDate = transaction.settlementDate ?? transaction.tradeDate
    setShowComposer(true)
    setShowSettlementDateField(settlementDate !== transaction.tradeDate)
    setHasCustomSettlementDate(settlementDate !== transaction.tradeDate)
    setGrossAmountMode('manual')
    setPendingDeleteTransactionId(null)
    setEditingTransaction(transaction)
    const savedForm = {
      accountId: transaction.accountId,
      instrumentId: transaction.instrumentId ?? '',
      type: transaction.type,
      tradeDate: transaction.tradeDate,
      settlementDate,
      quantity: transaction.quantity ?? '',
      unitPrice: transaction.unitPrice ?? '',
      grossAmount: transaction.grossAmount,
      feeAmount: transaction.feeAmount,
      taxAmount: transaction.taxAmount,
      currency: transaction.currency,
      fxRateToPln: transaction.fxRateToPln ?? '',
      notes: transaction.notes,
    }
    setOriginal(savedForm)
    setForm(savedForm)
  }

  function resetForm() {
    setEditingTransaction(null)
    setShowSettlementDateField(false)
    setHasCustomSettlementDate(false)
    setGrossAmountMode('auto')
    setForm(createInitialTransactionForm())
  }

  function openComposerForCreate() {
    openComposerWithDraft(null)
  }

  function closeComposer() {
    resetForm()
    setShowComposer(false)
  }

  function handleTradeDateChange(nextTradeDate: string) {
    setForm((current) => ({
      ...current,
      tradeDate: nextTradeDate,
      settlementDate: hasCustomSettlementDate ? current.settlementDate : nextTradeDate,
    }))
  }

  function handleSettlementDateChange(nextSettlementDate: string) {
    setForm((current) => ({
      ...current,
      settlementDate: nextSettlementDate,
    }))
    setHasCustomSettlementDate(nextSettlementDate !== form.tradeDate)
  }

  function openSettlementDateField() {
    setShowSettlementDateField(true)
  }

  function resetSettlementDateToTradeDate() {
    setForm((current) => ({
      ...current,
      settlementDate: current.tradeDate,
    }))
    setHasCustomSettlementDate(false)
    setShowSettlementDateField(false)
  }

  function handleTypeChange(nextType: string) {
    setForm((current) => ({
      ...current,
      type: nextType,
    }))
  }

  function handleAccountChange(nextAccountId: string) {
    const selectedAccount = accountOptions.find((account) => account.id === nextAccountId)
    setForm((current) => {
      const nextCurrency = selectedAccount?.baseCurrency ?? current.currency
      return {
        ...current,
        accountId: nextAccountId,
        currency: nextCurrency,
        fxRateToPln: nextCurrency === 'PLN' ? '' : current.fxRateToPln,
      }
    })
  }

  function handleInstrumentChange(nextInstrumentId: string) {
    const selectedInstrument = instrumentOptions.find((instrument) => instrument.id === nextInstrumentId)
    setForm((current) => ({
      ...current,
      instrumentId: nextInstrumentId,
      unitPrice:
        selectedInstrument?.kind === 'BOND_EDO' && (current.unitPrice === '' || current.unitPrice === '0')
          ? '100'
          : current.unitPrice,
    }))
  }

  function handleQuantityChange(nextQuantity: string) {
    setForm((current) => ({
      ...current,
      quantity: nextQuantity,
    }))
  }

  function handleUnitPriceChange(nextUnitPrice: string) {
    setForm((current) => ({
      ...current,
      unitPrice: nextUnitPrice,
    }))
  }

  function handleGrossAmountChange(nextGrossAmount: string) {
    setGrossAmountMode('manual')
    setForm((current) => ({
      ...current,
      grossAmount: nextGrossAmount,
    }))
  }

  function applySuggestedGrossAmount() {
    setGrossAmountMode('auto')
    setForm((current) => ({
      ...current,
      grossAmount: suggestedGrossAmount,
    }))
  }

  function handleFeeAmountChange(nextFeeAmount: string) {
    setForm((current) => ({
      ...current,
      feeAmount: nextFeeAmount,
    }))
  }

  function handleTaxAmountChange(nextTaxAmount: string) {
    setForm((current) => ({
      ...current,
      taxAmount: nextTaxAmount,
    }))
  }

  function handleCurrencyChange(nextCurrency: string) {
    const normalizedCurrency = nextCurrency.toUpperCase()
    setForm((current) => ({
      ...current,
      currency: normalizedCurrency,
      fxRateToPln: normalizedCurrency === 'PLN' ? '' : current.fxRateToPln,
    }))
  }

  function handleFxRateChange(nextFxRateToPln: string) {
    setForm((current) => ({
      ...current,
      fxRateToPln: nextFxRateToPln,
    }))
  }

  function handleNotesChange(nextNotes: string) {
    setForm((current) => ({
      ...current,
      notes: nextNotes,
    }))
  }

  function updateJournalFilter(name: keyof JournalFilters, value: string) {
    setJournalFilters((current) => ({
      ...current,
      [name]: value,
    }))
  }

  function resetJournalFilters() {
    setJournalFilters(initialJournalFilters)
    setCurrentPage(1)
  }

  function confirmDeleteTransaction(transactionId: string) {
    deleteTransactionMutation.mutate(transactionId, {
      onSuccess: () => {
        closeDetails()
      },
    })
  }

  return (
    <>
        {selected && transaction && !composerOpen && (
          <Modal open onClose={closeDetails} title={t('ui.details')}>
            <div className="space-y-3">
              <h3>{labelTransactionType(transaction.type)} · {formatDate(transaction.tradeDate)}</h3>
              <p>{selected.accountName}{selected.instrumentName && ' · ' + selected.instrumentName}</p>
              {transaction.tradeDate > portfolioDay && <p className="text-ui-highlight">{t('journal.scheduled')} · {t('journal.scheduledHint')}</p>}
              {transaction.settlementDate && <p>{t('journal.settlementDate')} · {formatDate(transaction.settlementDate)}</p>}
              <strong>{formatCurrency(transaction.grossAmount, transaction.currency)}</strong>
              <div className="mt-1 flex flex-wrap gap-2">
                {transaction.quantity ? (
                  <span className={`${badge} bg-zinc-800 text-zinc-400`}>
                    {t('journal.qtyBadge')} {formatNumber(transaction.quantity, { minimumFractionDigits: 0, maximumFractionDigits: 8 })}
                  </span>
                ) : null}
                {transaction.unitPrice ? (
                  <span className={`${badge} bg-zinc-800 text-zinc-400`}>
                    {t('journal.pxBadge')} {formatCurrency(transaction.unitPrice, transaction.currency)}
                  </span>
                ) : null}
                {Number(transaction.feeAmount) !== 0 ? (
                  <span className={`${badge} bg-zinc-800 text-zinc-400`}>
                    {t('journal.feeBadge')} {formatCurrency(transaction.feeAmount, transaction.currency)}
                  </span>
                ) : null}
                {Number(transaction.taxAmount) !== 0 ? (
                  <span className={`${badge} bg-zinc-800 text-zinc-400`}>
                    {t('journal.taxBadge')} {formatCurrency(transaction.taxAmount, transaction.currency)}
                  </span>
                ) : null}
                {transaction.fxRateToPln ? (
                  <span className={`${badge} bg-zinc-800 text-zinc-400`}>
                    fx {formatNumber(transaction.fxRateToPln, { maximumFractionDigits: 6, minimumFractionDigits: 0 })}
                  </span>
                ) : null}
              </div>
              <p>{transaction.notes}</p>
              <p className="text-sm text-ui-text-secondary">{t('journal.created')} {formatDateTime(transaction.createdAt)}</p>
              <p className="text-xs text-ui-text-muted">{transaction.id}</p>
              <div className="flex flex-wrap gap-2">
              <button type="button" className={btnPrimary} onClick={() => {
                closeDetails()
                startEditing(selected.transaction)
              }}>{t('journal.editTransaction')}</button>
              {pendingDeleteTransactionId !== transaction.id && (
                <button
                  type="button"
                  className={btnDanger}
                  onClick={() => setPendingDeleteTransactionId(transaction.id)}
                  disabled={deleteTransactionMutation.isPending}
                >
                  {t('journal.delete')}
                </button>
              )}
            </div>

            {pendingDeleteTransactionId === transaction.id && (
              <DangerConfirmInline
                title={formatMessage(t('journal.deleteConfirmTitle'), { type: labelTransactionType(transaction.type), date: transaction.tradeDate })}
                description={t('journal.deleteDescription')}
                confirmLabel={t('journal.deleteTransaction')}
                confirmPendingLabel={t('journal.deleting')}
                isPending={deleteTransactionMutation.isPending}
                onCancel={() => setPendingDeleteTransactionId(null)}
                onConfirm={() => confirmDeleteTransaction(transaction.id)}
              />
            )}
            {deleteErrorMessage && <p role="alert" className="text-ui-danger">{deleteErrorMessage}</p>}
            </div>
          </Modal>
        )}
        {composerOpen && <TransactionJournalComposer
          open={composerOpen}
          editingTransactionId={editingTransactionId}
          form={form}
          sortedAccountOptions={sortedAccountOptions}
          selectableInstrumentOptions={selectableInstrumentOptions}
          sellAvailabilityByInstrumentId={sellAvailabilityByInstrumentId}
          selectedSellAvailableQuantity={selectedSellAvailableQuantity}
          sellQuantityExceedsAvailable={sellQuantityExceedsAvailable}
          rules={rules}
          decimalSeparator={decimalSeparator}
          grossAmountMode={grossAmountMode}
          showSettlementDateField={showSettlementDateField}
          selectedRedeemLots={selectedRedeemLots}
          redeemPreview={redeemPreview}
          isHoldingsLoading={lotsQuery.isLoading}
          refreshingLots={lotsQuery.isFetching}
          holdingsErrorMessage={holdingsErrorMessage}
          redeemableEdoHoldingsCount={redeemableInstrumentIds.size}
          hasSelectedRedeemHolding={selectedRedeemLots.length > 0}
          createPending={createTransactionMutation.isPending}
          updatePending={updateTransactionMutation.isPending}
          submitErrorMessage={submitErrorMessage}
          onClose={() => {
            if (createTransactionMutation.isPending || updateTransactionMutation.isPending) return
            if (!dirty || window.confirm(t('ui.discard'))) closeComposer()
          }}
          onSubmit={handleSubmit}
          onAccountChange={handleAccountChange}
          onTypeChange={handleTypeChange}
          onTradeDateChange={handleTradeDateChange}
          onInstrumentChange={handleInstrumentChange}
          onQuantityChange={handleQuantityChange}
          onUnitPriceChange={handleUnitPriceChange}
          onGrossAmountChange={handleGrossAmountChange}
          onApplySuggestedGrossAmount={applySuggestedGrossAmount}
          onFeeAmountChange={handleFeeAmountChange}
          onTaxAmountChange={handleTaxAmountChange}
          onCurrencyChange={handleCurrencyChange}
          onFxRateChange={handleFxRateChange}
          onNotesChange={handleNotesChange}
          onOpenSettlementDateField={openSettlementDateField}
          onResetSettlementDateToTradeDate={resetSettlementDateToTradeDate}
          onSettlementDateChange={handleSettlementDateChange}
        />}

      <TransactionJournalReview
        transactions={transactions}
        pagedRows={pagedRows}
        sortedRows={sortedRows}
        journalRowsCount={journalRows.length}
        sortedAccountOptions={sortedAccountOptions}
        sortedInstrumentOptions={sortedInstrumentOptions}
        journalFilters={journalFilters}
        currencyOptions={currencyOptions}
        currentPage={currentPage}
        totalPages={totalPages}
        onUpdateJournalFilter={updateJournalFilter}
        onResetJournalFilters={resetJournalFilters}
        onSetCurrentPage={setCurrentPage}
        onOpenComposerForCreate={openComposerForCreate}
        onStartEditing={startEditing}
        onDetails={id => navigate({ search: new URLSearchParams({ entry: id }).toString() }, { replace: true })}
      />
    </>
  )
}
