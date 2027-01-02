import { describe, expect, it } from 'vitest'
import type { Transaction } from '../../api/write-model'
import { splitActivity } from './ActivityList'

function entry(id: string, tradeDate: string, hour = '10'): Transaction {
  const createdAt = '2026-12-01T' + hour + ':00:00Z'
  return {
    id, tradeDate, createdAt, updatedAt: createdAt, type: 'DEPOSIT', accountId: 'cash',
    grossAmount: '100', currency: 'PLN', feeAmount: '0', taxAmount: '0', notes: '',
  }
}

describe('dashboard activity', () => {
  it('uses the portfolio day and keeps the nearest future entries separate from the latest trades', () => {
    const transactions = [
      entry('later', '2027-01-03'), entry('early', '2026-12-18', '09'),
      entry('next', '2026-12-19'), entry('today', '2026-12-18'), entry('past', '2026-12-12'),
    ]
    const { recent, upcoming } = splitActivity(transactions, '2026-12-18')
    expect(recent.map(row => row.id)).toEqual(['today', 'early', 'past'])
    expect(upcoming.map(row => row.id)).toEqual(['next', 'later'])
    expect(splitActivity(transactions, '2026-12-19').recent[0].id).toBe('next')
    expect(transactions[0].id).toBe('later')
  })

  it('limits each group independently, even if future dates dominate the journal', () => {
    const transactions = Array.from({ length: 14 }, (_, day) => entry(String(day), '2026-12-' + (day + 10)))
    const { recent, upcoming } = splitActivity(transactions, '2026-12-16')
    expect(recent.map(row => row.id)).toEqual(['6', '5', '4', '3', '2'])
    expect(upcoming.map(row => row.id)).toEqual(['7', '8', '9', '10', '11'])
    expect(splitActivity(transactions, '2026-12-01').recent).toEqual([])
    expect(splitActivity(transactions, '2027-01-01').upcoming).toEqual([])
  })
})
