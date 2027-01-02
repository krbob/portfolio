import { Link } from 'react-router-dom'
import type { Transaction } from '../../api/write-model'
import { useAccounts, useInstruments } from '../../hooks/use-write-model'
import { formatCurrency, formatDate } from '../../lib/format'
import { labelTransactionType } from '../../lib/labels'
import { t } from '../../lib/messages'
import { appRoutes } from '../../lib/routes'

export function splitActivity(transactions: Transaction[], day: string) {
  const recent: Transaction[] = []
  const upcoming: Transaction[] = []
  for (const transaction of transactions) {
    const list = transaction.tradeDate > day ? upcoming : recent
    list.push(transaction)
  }
  recent.sort((a, b) => b.tradeDate.localeCompare(a.tradeDate) || b.createdAt.localeCompare(a.createdAt))
  upcoming.sort((a, b) => a.tradeDate.localeCompare(b.tradeDate) || a.createdAt.localeCompare(b.createdAt))
  return { recent: recent.slice(0, 5), upcoming: upcoming.slice(0, 5) }
}

export function ActivityList({ kind, rows }: { kind: 'recent' | 'upcoming'; rows: Transaction[] }) {
  const accounts = useAccounts()
  const instruments = useInstruments()
  return (
    <section className={`activity ${kind}`}>
      <h2>{t(kind === 'recent' ? 'ui.recent' : 'ui.upcoming')}</h2>
      <div className="activity-rows">
        {rows.map(row => {
          const instrument = instruments.data?.find(item => item.id === row.instrumentId)
          const account = accounts.data?.find(item => item.id === row.accountId)
          return (
            <Link key={row.id} to={appRoutes.transactions + '?entry=' + encodeURIComponent(row.id)}>
              <time dateTime={row.tradeDate}>{formatDate(row.tradeDate)}</time>
              <span>{labelTransactionType(row.type)}</span>
              <span>{instrument?.symbol || instrument?.name || account?.name}</span>
              <strong>{formatCurrency(row.grossAmount, row.currency)}</strong>
            </Link>
          )
        })}
      </div>
    </section>
  )
}
