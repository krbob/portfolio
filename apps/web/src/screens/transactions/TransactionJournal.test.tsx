import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { MemoryRouter } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Account, Instrument, Transaction } from '../../api/write-model'
import { I18nProvider } from '../../lib/i18n'
import { PortfolioDayProvider } from '../../lib/portfolio-day'
import { TransactionJournal } from './TransactionJournal'

describe('TransactionJournal', () => {
  beforeEach(() => {
    document.body.replaceChildren()
    Object.defineProperty(window.navigator, 'language', { configurable: true, value: 'en-GB' })
    Object.defineProperty(window.navigator, 'languages', { configurable: true, value: ['en-GB'] })
  })

  afterEach(() => {
    cleanup()
    vi.restoreAllMocks()
    vi.useRealTimers()
  })

  it('marks future trades until UTC midnight, even with later settlement, and refreshes portfolio views', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2027-04-29T23:59:59Z'))
    const client = new QueryClient()
    const views = [['portfolio-overview'], ['portfolio-returns', 'EQUITIES'], ['portfolio-daily-history']]
    for (const key of [...views, ['transactions']]) client.setQueryData(key, {})
    const payment = {
      ...buy('tax', 'account-a', 'unused', '2027-04-30', '1'),
      instrumentId: null, type: 'TAX', quantity: null, unitPrice: null, settlementDate: '2027-05-01',
    }
    render(
      <QueryClientProvider client={client}>
        <PortfolioDayProvider>
          <MemoryRouter>
            <I18nProvider>
              <TransactionJournal
                accounts={[account('account-a', 'Primary')]}
                instruments={[]}
                transactions={[
                  payment,
                  { ...payment, id: 'deposit', type: 'DEPOSIT' },
                  { ...payment, id: 'earlier', tradeDate: '2027-04-29' },
                ]}
                holdingsQuery={queryStub()}
                createTransactionMutation={mutationStub()}
                updateTransactionMutation={mutationStub()}
                deleteTransactionMutation={mutationStub()}
              />
            </I18nProvider>
          </MemoryRouter>
        </PortfolioDayProvider>
      </QueryClientProvider>,
    )

    expect(screen.getAllByText('Scheduled')).toHaveLength(2)
    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0])
    const dialog = within(screen.getByRole('dialog'))
    expect(dialog.getByRole('status')).toHaveTextContent('00:00 UTC')
    expect(dialog.getByText(/leave Tax amount at 0/)).toBeInTheDocument()
    const tradeDate = dialog.getByLabelText('Trade date')
    fireEvent.change(tradeDate, { target: { value: '2027-04-29' } })
    expect(dialog.queryByText('Scheduled')).not.toBeInTheDocument()
    fireEvent.change(tradeDate, { target: { value: '2027-04-30' } })
    expect(dialog.getByText('Scheduled')).toBeInTheDocument()

    act(() => vi.advanceTimersByTime(1000))
    expect(screen.queryAllByText('Scheduled')).toHaveLength(0)
    expect(tradeDate).toHaveValue('2027-04-30')
    for (const key of views) expect(client.getQueryState(key)?.isInvalidated).toBe(true)
    expect(client.getQueryState(['transactions'])?.isInvalidated).toBe(false)
    client.clear()
  })

  it('preserves a scheduled EDO redemption while loading lots through the draft date', async () => {
    const fetchPreview = vi.spyOn(globalThis, 'fetch').mockImplementation(async (_, init) => {
      const { tradeDate } = JSON.parse(String(init?.body))
      return Response.json(tradeDate < '2099-03-10' ? [] : [
        { instrumentId: 'bond', purchaseDate: '2099-03-10', quantity: '5' },
      ])
    })
    const purchase = buy('purchase', 'primary', 'bond', '2099-03-10', '5')
    render(
      <QueryClientProvider client={new QueryClient()}>
        <MemoryRouter>
          <I18nProvider>
            <TransactionJournal
              accounts={[account('primary', 'Primary')]}
              instruments={[{ ...instrument('bond', 'EDO'), kind: 'BOND_EDO', assetClass: 'BONDS' }]}
              transactions={[
                purchase,
                { ...buy('redemption', 'primary', 'bond', '2099-03-12', '5'), type: 'REDEEM' },
              ]}
              holdingsQuery={queryStub()}
              createTransactionMutation={mutationStub()}
              updateTransactionMutation={mutationStub()}
              deleteTransactionMutation={mutationStub()}
            />
          </I18nProvider>
        </MemoryRouter>
      </QueryClientProvider>,
    )
    fireEvent.click(screen.getAllByRole('button', { name: 'Edit' })[0])
    const scope = within(await screen.findByRole('dialog'))
    const select = scope.getByLabelText('Instrument')
    expect(await scope.findByText('5 units')).toBeInTheDocument()
    expect(select).toHaveValue('bond')
    expect(scope.getByRole('button', { name: 'Save changes' })).toBeEnabled()
    expect(JSON.parse(String(fetchPreview.mock.calls[0][1]?.body))).toEqual({
      accountId: 'primary', tradeDate: '2099-03-12', excludeTransactionId: 'redemption',
    })
    fireEvent.change(scope.getByLabelText('Trade date'), { target: { value: '2099-03-09' } })
    await waitFor(() => expect(select).toHaveValue(''))
    expect(scope.getByRole('button', { name: 'Save changes' })).toBeDisabled()
  })

  it('previews the original fractional redemption and blocks direct submission after a fractional shortfall', async () => {
    vi.spyOn(globalThis, 'fetch').mockImplementation(async (_, init) => {
      const { tradeDate } = JSON.parse(String(init?.body))
      return Response.json([
        { instrumentId: 'bond', purchaseDate: '2026-03-01', quantity: tradeDate === '2026-03-03' ? '10' : '1.49999999' },
      ])
    })
    const bond = { ...instrument('bond', 'EDO'), kind: 'BOND_EDO', assetClass: 'BONDS' }
    const row = { ...buy('redemption', 'account-a', 'bond', '2026-03-03', '1.5'), type: 'REDEEM' }
    const { update } = renderJournal([row], [bond])
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }))
    const scope = within(await screen.findByRole('dialog'))
    expect(await scope.findByText('FIFO: 1.5 units')).toBeVisible()
    expect(scope.getByText('FIFO preview leaves 8.5 units in this lot.')).toBeVisible()
    const save = scope.getByRole('button', { name: 'Save changes' })
    expect(save).toBeEnabled()
    fireEvent.click(save)
    expect(update).toHaveBeenCalledWith(expect.objectContaining({ quantity: '1.5' }), expect.anything())

    fireEvent.change(scope.getByLabelText('Trade date'), { target: { value: '2026-03-02' } })
    expect(await scope.findByText(/exceeds available lots by 0.00000001 units/)).toHaveAttribute('role', 'alert')
    expect(save).toBeDisabled()
    const quantity = scope.getByLabelText('Quantity')
    fireEvent.submit(quantity.closest('form')!)
    expect(update).toHaveBeenCalledTimes(1)
    fireEvent.click(scope.getByRole('button', { name: 'Insert 1.49999999 units' }))
    expect(quantity).toHaveValue('1.49999999')
    expect(save).toBeDisabled()
    fireEvent.change(quantity, { target: { value: '1' } })
    expect(save).toBeEnabled()
    fireEvent.click(scope.getByRole('button', { name: 'Redeem all' }))
    expect(quantity).toHaveValue('1.49999999')
    expect(save).toBeDisabled()
  })

  it('preserves imported scale when the lot and total shortcuts select the same fractional amount', async () => {
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json([
      { instrumentId: 'bond', purchaseDate: '2026-03-01', quantity: '1.50' },
    ]))
    const row = { ...buy('redemption', 'account-a', 'bond', '2026-03-03', '1.500'), type: 'REDEEM' }
    renderJournal([row], [{ ...instrument('bond', 'EDO'), kind: 'BOND_EDO', assetClass: 'BONDS' }])
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }))
    const scope = within(await screen.findByRole('dialog'))
    fireEvent.click(await scope.findByRole('button', { name: 'Insert 1.5 units' }))
    fireEvent.click(scope.getByRole('button', { name: 'Redeem all' }))
    expect(scope.getByLabelText('Quantity')).toHaveValue('1.500')
    expect(scope.getByRole('button', { name: 'Save changes' })).toBeEnabled()
  })

  it('keeps the selected EDO lot at midnight while holdings still reflect yesterday', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2027-01-02T23:59:59Z'))
    const client = new QueryClient()
    const draft = { accountId: 'primary', tradeDate: '2027-01-03', instrumentId: 'bond', type: 'REDEEM', quantity: '5' }
    const lots = [{ instrumentId: 'bond', purchaseDate: draft.tradeDate, quantity: '5' }]
    client.setQueryData(['transactions', 'edo-lots', {
      accountId: draft.accountId, tradeDate: draft.tradeDate, excludeTransactionId: null,
    }], lots)
    vi.spyOn(globalThis, 'fetch').mockResolvedValue(Response.json(lots))
    render(
      <QueryClientProvider client={client}>
        <PortfolioDayProvider>
          <MemoryRouter initialEntries={[{ pathname: '/transactions', state: { transactionDraft: draft } }]}>
            <I18nProvider>
              <TransactionJournal
                accounts={[account('primary', 'Primary')]}
                instruments={[{ ...instrument('bond', 'EDO'), kind: 'BOND_EDO', assetClass: 'BONDS' }]}
                transactions={[buy('purchase', 'primary', 'bond', draft.tradeDate, '5')]}
                holdingsQuery={queryStub()}
                createTransactionMutation={mutationStub()}
                updateTransactionMutation={mutationStub()}
                deleteTransactionMutation={mutationStub()}
              />
            </I18nProvider>
          </MemoryRouter>
        </PortfolioDayProvider>
      </QueryClientProvider>,
    )
    const dialog = within(screen.getByRole('dialog'))
    expect(dialog.getByLabelText('Instrument')).toHaveValue('bond')
    act(() => vi.advanceTimersByTime(1000))
    expect(dialog.queryByText('Scheduled')).not.toBeInTheDocument()
    expect(dialog.getByLabelText('Instrument')).toHaveValue('bond')
    expect(dialog.getByText('5 units')).toBeInTheDocument()
    client.clear()
  })

  it.each(['INTEREST', 'FEE', 'TAX'])('keeps the existing %s instrument unless explicitly unlinked', type => {
    const row = {
      ...buy('charge', 'account-a', 'instrument-a', '2026-03-01', '1'),
      type, quantity: null, unitPrice: null, settlementDate: null, notes: 'Original',
    }
    const { update } = renderJournal([row])
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }))
    const scope = within(screen.getByRole('dialog'))
    const instrument = scope.getByLabelText('Instrument (optional)')
    const save = scope.getByRole('button', { name: 'Save changes' })
    expect(instrument).toHaveValue('instrument-a')
    fireEvent.change(scope.getByLabelText('Notes'), { target: { value: 'Updated' } })
    fireEvent.click(save)
    expect(update).toHaveBeenLastCalledWith(expect.objectContaining({
      type, notes: 'Updated', instrumentId: 'instrument-a', quantity: null, unitPrice: null, settlementDate: null,
    }), expect.anything())
    fireEvent.change(instrument, { target: { value: '' } })
    fireEvent.click(save)
    expect(update).toHaveBeenLastCalledWith(expect.objectContaining({ instrumentId: null }), expect.anything())
  })

  it('preserves imported fractional units on edit, while rejecting new fractional quantities', () => {
    const row = { ...buy('buy', 'account-a', 'instrument-a', '2026-03-01', '0.99990001'), notes: 'Original' }
    const { update } = renderJournal([row])
    fireEvent.click(screen.getByRole('button', { name: 'Edit' }))
    const scope = within(screen.getByRole('dialog'))
    const quantity = scope.getByLabelText('Quantity')
    const save = scope.getByRole('button', { name: 'Save changes' })
    expect(scope.getByText(/exact quantity will be kept/i)).toBeVisible()
    fireEvent.change(scope.getByLabelText('Notes'), { target: { value: 'Updated' } })
    fireEvent.click(save)
    expect(update).toHaveBeenCalledWith(expect.objectContaining({
      quantity: '0.99990001', notes: 'Updated',
    }), expect.anything())
    fireEvent.change(quantity, { target: { value: '0.99990002' } })
    expect(save).toBeDisabled()
    fireEvent.submit(quantity.closest('form')!)
    expect(update).toHaveBeenCalledTimes(1)
    fireEvent.change(quantity, { target: { value: '2' } })
    expect(save).toBeEnabled()
  })

  it('requires a visible, non-blank reason before submitting a correction', () => {
    const { create } = renderJournal([])
    fireEvent.click(screen.getByRole('button', { name: /new transaction/i }))
    const scope = within(screen.getByRole('dialog'))
    fireEvent.change(scope.getByLabelText('Account'), { target: { value: 'account-a' } })
    fireEvent.change(scope.getByLabelText('Type'), { target: { value: 'CORRECTION' } })
    fireEvent.change(scope.getByLabelText('Gross amount'), { target: { value: '1' } })
    const reason = scope.getByLabelText('Reason for correction (required)')
    const save = scope.getByRole('button', { name: 'Add transaction' })
    expect(reason).toBeVisible()
    expect(reason).toBeRequired()
    expect(save).toBeDisabled()
    fireEvent.change(reason, { target: { value: '   ' } })
    fireEvent.submit(reason.closest('form')!)
    expect(create).not.toHaveBeenCalled()
    fireEvent.change(reason, { target: { value: 'Broker adjustment' } })
    fireEvent.click(save)
    expect(create).toHaveBeenCalledWith(expect.objectContaining({
      type: 'CORRECTION', notes: 'Broker adjustment',
    }), expect.anything())
  })

  it('updates sellable instruments when account and trade date change', async () => {
    render(
      <MemoryRouter>
        <I18nProvider>
          <TransactionJournal
            accounts={[account('account-a', 'Primary'), account('account-b', 'Pension')]}
            instruments={[instrument('instrument-a', 'VWCE'), instrument('instrument-b', 'IWDA')]}
            transactions={[
              buy('buy-a', 'account-a', 'instrument-a', '2026-03-01', '10'),
              buy('buy-b', 'account-b', 'instrument-b', '2026-03-03', '0.99990001'),
            ]}
            holdingsQuery={queryStub()}
            createTransactionMutation={mutationStub()}
            updateTransactionMutation={mutationStub()}
            deleteTransactionMutation={mutationStub()}
          />
        </I18nProvider>
      </MemoryRouter>,
      { wrapper: ({ children }) => <QueryClientProvider client={new QueryClient()}>{children}</QueryClientProvider> },
    )

    fireEvent.click(screen.getByRole('button', { name: /new transaction/i }))
    const dialog = await screen.findByRole('dialog', { name: /new transaction/i })
    const scope = within(dialog)
    const accountSelect = scope.getByLabelText(/^account$/i)
    const typeSelect = scope.getByLabelText(/^type$/i)
    const tradeDateInput = scope.getByLabelText(/^trade date$/i)

    fireEvent.change(typeSelect, { target: { value: 'SELL' } })
    fireEvent.change(accountSelect, { target: { value: 'account-a' } })
    fireEvent.change(tradeDateInput, { target: { value: '2026-03-02' } })

    let instrumentSelect = scope.getByLabelText(/^instrument$/i) as HTMLSelectElement
    expect(optionLabels(instrumentSelect)).toEqual(['Select instrument', 'VWCE · 10 available'])

    fireEvent.change(instrumentSelect, { target: { value: 'instrument-a' } })
    fireEvent.change(tradeDateInput, { target: { value: '2026-02-28' } })
    await waitFor(() => expect(scope.getByLabelText(/^instrument$/i)).toHaveValue(''))
    expect(optionLabels(scope.getByLabelText(/^instrument$/i) as HTMLSelectElement)).toEqual(['Select instrument'])

    fireEvent.change(accountSelect, { target: { value: 'account-b' } })
    fireEvent.change(tradeDateInput, { target: { value: '2026-03-04' } })
    instrumentSelect = scope.getByLabelText(/^instrument$/i) as HTMLSelectElement
    expect(optionLabels(instrumentSelect)).toEqual(['Select instrument', 'IWDA · 0.99990001 available'])
  })
})

function renderJournal(transactions: Transaction[], instruments = [instrument('instrument-a', 'VWCE')]) {
  const create = vi.fn()
  const update = vi.fn()
  render(
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <I18nProvider>
          <TransactionJournal
            accounts={[account('account-a', 'Primary')]}
            instruments={instruments}
            transactions={transactions}
            holdingsQuery={queryStub()}
            createTransactionMutation={mutationStub(create)}
            updateTransactionMutation={mutationStub(update)}
            deleteTransactionMutation={mutationStub()}
          />
        </I18nProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  )
  return { create, update }
}

function account(id: string, name: string): Account {
  return {
    id,
    name,
    institution: 'Broker',
    type: 'BROKERAGE',
    baseCurrency: 'PLN',
    isActive: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  }
}

function instrument(id: string, name: string): Instrument {
  return {
    id,
    name,
    kind: 'ETF',
    assetClass: 'EQUITIES',
    symbol: `${name}.DE`,
    currency: 'EUR',
    valuationSource: 'STOCK_ANALYST',
    edoTerms: null,
    isActive: true,
    createdAt: '2026-01-01T00:00:00Z',
    updatedAt: '2026-01-01T00:00:00Z',
  }
}

function buy(
  id: string,
  accountId: string,
  instrumentId: string,
  tradeDate: string,
  quantity: string,
): Transaction {
  return {
    id,
    accountId,
    instrumentId,
    type: 'BUY',
    tradeDate,
    settlementDate: tradeDate,
    quantity,
    unitPrice: '100',
    grossAmount: '100',
    feeAmount: '0',
    taxAmount: '0',
    currency: 'PLN',
    fxRateToPln: null,
    notes: '',
    createdAt: `${tradeDate}T12:00:00Z`,
    updatedAt: `${tradeDate}T12:00:00Z`,
  }
}

function optionLabels(select: HTMLSelectElement): Array<string | null> {
  return Array.from(select.options).map((option) => option.textContent)
}

function queryStub() {
  return {
    data: [],
    dataUpdatedAt: Date.now(),
    isLoading: false,
    error: null,
  } as never
}

function mutationStub(mutate = vi.fn()) {
  return {
    isPending: false,
    error: null,
    mutate,
  } as never
}
