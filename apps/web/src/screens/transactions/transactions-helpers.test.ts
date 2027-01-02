import { describe, expect, it } from 'vitest'
import type { Transaction } from '../../api/write-model'
import {
  buildInstrumentAvailabilityAsOf,
  buildRedeemPreview,
  createInitialTransactionForm,
  formatTransactionSubmitError,
  isWholeQuantity,
  localDateInputValue,
  quantityExceedsAvailability,
  transactionFormRules,
} from './transactions-helpers'

it('accepts whole units and never truncates a fractional or malformed input', () => {
  for (const invalid of ['1,5', '1.5', '-1', '0', '1e3', '2a', '0.00000001']) expect(isWholeQuantity(invalid)).toBe(false)
  for (const valid of ['1', '1.00000000', '10,0']) expect(isWholeQuantity(valid)).toBe(true)
})

describe('fractional EDO redemptions', () => {
  it('consumes imported lots in FIFO order without floating-point shortfalls', () => {
    const lots = [
      { purchaseDate: '2025-01-01', quantity: '0.1' },
      { purchaseDate: '2025-01-02', quantity: '0.2' },
    ]
    const exact = buildRedeemPreview(lots, '0,3')
    expect(exact.totalAvailableQuantity).toBe('0.3')
    expect(exact.hasShortfall).toBe(false)
    expect(exact.byPurchaseDate.get('2025-01-02')).toEqual({ consumedQuantity: '0.2', remainingQuantity: '0' })
    const partial = buildRedeemPreview(lots, '0.29999999')
    expect(partial.byPurchaseDate.get('2025-01-02')).toEqual({ consumedQuantity: '0.19999999', remainingQuantity: '0.00000001' })
    const excess = buildRedeemPreview(lots, '0.300000000000000001')
    expect(excess.hasShortfall).toBe(true)
    expect(excess.unmatchedQuantity).toBe('0.000000000000000001')
  })

  it('allows only an existing unchanged fractional redemption to retain its units', () => {
    const original = transaction({ type: 'REDEEM', quantity: '1.5' })
    const form = {
      ...createInitialTransactionForm(), type: 'REDEEM', quantity: '1.5',
      accountId: original.accountId, instrumentId: original.instrumentId!,
    }
    expect(transactionFormRules(form, original).valid).toBe(true)
    expect(transactionFormRules(form, null).valid).toBe(false)
    expect(transactionFormRules({ ...form, quantity: '1.6' }, original).valid).toBe(false)
    expect(transactionFormRules({ ...form, quantity: '1' }, null).valid).toBe(true)
  })
})

describe('transaction disposal availability', () => {
  it('replays only the selected account through the selected trade date', () => {
    const transactions = [
      transaction({ id: 'buy-a', accountId: 'account-a', instrumentId: 'instrument-a', type: 'BUY', tradeDate: '2026-03-01', quantity: '10' }),
      transaction({ id: 'sell-a', accountId: 'account-a', instrumentId: 'instrument-a', type: 'SELL', tradeDate: '2026-03-02', quantity: '4' }),
      transaction({ id: 'future-buy', accountId: 'account-a', instrumentId: 'instrument-a', type: 'BUY', tradeDate: '2026-03-04', quantity: '5' }),
      transaction({ id: 'other-account', accountId: 'account-b', instrumentId: 'instrument-a', type: 'BUY', tradeDate: '2026-03-01', quantity: '99' }),
      transaction({ id: 'fractional-buy', accountId: 'account-a', instrumentId: 'instrument-b', type: 'BUY', tradeDate: '2026-03-01', quantity: '3.5' }),
      transaction({ id: 'fractional-sell', accountId: 'account-a', instrumentId: 'instrument-b', type: 'SELL', tradeDate: '2026-03-02', quantity: '1.2' }),
    ]

    const availability = buildInstrumentAvailabilityAsOf(
      transactions,
      'account-a',
      '2026-03-02',
    )

    expect(Object.fromEntries(availability)).toEqual({
      'instrument-a': '6',
      'instrument-b': '2.3',
    })
  })

  it('excludes the edited transaction before calculating availability', () => {
    const transactions = [
      transaction({ id: 'buy', type: 'BUY', quantity: '10' }),
      transaction({ id: 'edited-sell', type: 'SELL', quantity: '6' }),
    ]

    expect(buildInstrumentAvailabilityAsOf(transactions, 'account-a', '2026-03-02').get('instrument-a')).toBe('4')
    expect(
      buildInstrumentAvailabilityAsOf(
        transactions,
        'account-a',
        '2026-03-02',
        'edited-sell',
      ).get('instrument-a'),
    ).toBe('10')
  })

  it('compares requested and available quantities without floating point rounding', () => {
    expect(quantityExceedsAvailability('2.3', '2.30')).toBe(false)
    expect(quantityExceedsAvailability('2.300000000000000001', '2.3')).toBe(true)
    expect(quantityExceedsAvailability('', '2.3')).toBe(false)
    expect(quantityExceedsAvailability('1', null)).toBe(false)
  })

  it('adds recovery guidance to long-only errors returned by the server', () => {
    const serverMessage =
      'SELL transaction exceeds the available quantity. Long-only portfolios cannot have negative instrument positions.'

    const message = formatTransactionSubmitError(serverMessage)

    expect(message).toContain(serverMessage)
    expect(message).not.toBe(serverMessage)
  })
})

describe('transaction date defaults', () => {
  it('uses local calendar fields rather than converting the instant to UTC', () => {
    const localLateEvening = new Date(2026, 0, 2, 23, 30, 0)

    expect(localDateInputValue(localLateEvening)).toBe('2026-01-02')
  })

  it('evaluates today whenever a fresh composer form is created', () => {
    const beforeMidnight = createInitialTransactionForm(new Date(2026, 4, 9, 23, 59))
    const afterMidnight = createInitialTransactionForm(new Date(2026, 4, 10, 0, 1))

    expect(beforeMidnight.tradeDate).toBe('2026-05-09')
    expect(beforeMidnight.settlementDate).toBe('2026-05-09')
    expect(afterMidnight.tradeDate).toBe('2026-05-10')
    expect(afterMidnight.settlementDate).toBe('2026-05-10')
  })
})

function transaction(overrides: Partial<Transaction>): Transaction {
  return {
    id: 'transaction-id',
    accountId: 'account-a',
    instrumentId: 'instrument-a',
    type: 'BUY',
    tradeDate: '2026-03-02',
    settlementDate: '2026-03-02',
    quantity: '1',
    unitPrice: '100',
    grossAmount: '100',
    feeAmount: '0',
    taxAmount: '0',
    currency: 'PLN',
    fxRateToPln: null,
    notes: '',
    createdAt: '2026-03-02T12:00:00Z',
    updatedAt: '2026-03-02T12:00:00Z',
    ...overrides,
  }
}
