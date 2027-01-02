import type { Dispatch, SetStateAction } from 'react'
import { Link } from 'react-router-dom'
import { appRoutes } from '../../../lib/routes'
import { EmptyState, FilterBar } from '../../../components/ui'
import { formatCurrency, formatDate } from '../../../lib/format'
import { labelTransactionType } from '../../../lib/labels'
import { formatMessage, t } from '../../../lib/messages'
import { usePortfolioDay } from '../../../lib/portfolio-day'
import {
  badge,
  badgeVariants,
  btnPrimary,
  btnSecondary,
  filterInput,
  label as labelClass,
  txBadgeVariants,
} from '../../../lib/styles'
import type { Account, Instrument, Transaction } from '../../../api/write-model'
import { transactionTypes, type JournalRow, type JournalFilters } from '../transactions-helpers'

interface TransactionJournalReviewProps {
  transactions: Transaction[]
  pagedRows: JournalRow[]
  sortedRows: JournalRow[]
  journalRowsCount: number
  sortedAccountOptions: Account[]
  sortedInstrumentOptions: Instrument[]
  journalFilters: JournalFilters
  currencyOptions: string[]
  currentPage: number
  totalPages: number
  onUpdateJournalFilter: (name: keyof JournalFilters, value: string) => void
  onResetJournalFilters: () => void
  onSetCurrentPage: Dispatch<SetStateAction<number>>
  onOpenComposerForCreate: () => void
  onStartEditing: (transaction: Transaction) => void
  onDetails: (id: string) => void
}

export function TransactionJournalReview({
  transactions,
  pagedRows,
  sortedRows,
  journalRowsCount,
  sortedAccountOptions,
  sortedInstrumentOptions,
  journalFilters,
  currencyOptions,
  currentPage,
  totalPages,
  onUpdateJournalFilter,
  onResetJournalFilters,
  onSetCurrentPage,
  onOpenComposerForCreate,
  onStartEditing,
  onDetails,
}: TransactionJournalReviewProps) {
  const portfolioDay = usePortfolioDay()
  const count = [
    journalFilters.accountId !== 'ALL', journalFilters.instrumentId !== 'ALL',
    journalFilters.type !== 'ALL', journalFilters.currency !== 'ALL',
    journalFilters.sort !== 'tradeDate-desc', !!journalFilters.search.trim(),
  ].filter(Boolean).length

  return (
    <div>
      <div className="journal-tools">
          <label>
            <span className="sr-only">{t('journal.search')}</span>
            <input type="search"
              className={filterInput}
              value={journalFilters.search}
              onChange={(event) => onUpdateJournalFilter('search', event.target.value)}
              placeholder={t('journal.searchPlaceholder')}
            />
          </label>

          <FilterBar collapsible activeCount={count} onClear={onResetJournalFilters}>
          <label>
            <span className={labelClass}>{t('journal.filterAccount')}</span>
            <select
              className={filterInput}
              value={journalFilters.accountId}
              onChange={(event) => onUpdateJournalFilter('accountId', event.target.value)}
            >
              <option value="ALL">{t('journal.allAccounts')}</option>
              {sortedAccountOptions.map((account) => (
                <option key={account.id} value={account.id}>
                  {account.name}{sortedAccountOptions.some(a => a.id !== account.id && a.name === account.name) && ' · ' + account.id}
                </option>
              ))}
            </select>
          </label>

          <label>
            <span className={labelClass}>{t('journal.filterInstrument')}</span>
            <select
              className={filterInput}
              value={journalFilters.instrumentId}
              onChange={(event) => onUpdateJournalFilter('instrumentId', event.target.value)}
            >
              <option value="ALL">{t('journal.allInstruments')}</option>
              {sortedInstrumentOptions.map((instrument) => (
                <option key={instrument.id} value={instrument.id}>
                  {instrument.name}{sortedInstrumentOptions.some(i => i.id !== instrument.id && i.name === instrument.name) && ' · ' + instrument.id}
                </option>
              ))}
            </select>
          </label>

          <label>
            <span className={labelClass}>{t('journal.filterType')}</span>
            <select
              className={filterInput}
              value={journalFilters.type}
              onChange={(event) => onUpdateJournalFilter('type', event.target.value)}
            >
              <option value="ALL">{t('journal.allTypes')}</option>
              {transactionTypes.map((type) => (
                <option key={type} value={type}>
                  {labelTransactionType(type)}
                </option>
              ))}
            </select>
          </label>

          <label>
            <span className={labelClass}>{t('journal.filterCurrency')}</span>
            <select
              className={filterInput}
              value={journalFilters.currency}
              onChange={(event) => onUpdateJournalFilter('currency', event.target.value)}
            >
              <option value="ALL">{t('journal.allCurrencies')}</option>
              {currencyOptions.map((currency) => (
                <option key={currency} value={currency}>
                  {currency}
                </option>
              ))}
            </select>
          </label>

          <label>
            <span className={labelClass}>{t('journal.sort')}</span>
            <select
              className={filterInput}
              value={journalFilters.sort}
              onChange={(event) => onUpdateJournalFilter('sort', event.target.value)}
            >
              <option value="tradeDate-desc">{t('journal.sortTradeDateDesc')}</option>
              <option value="tradeDate-asc">{t('journal.sortTradeDateAsc')}</option>
              <option value="grossAmount-desc">{t('journal.sortGrossAmountDesc')}</option>
              <option value="grossAmount-asc">{t('journal.sortGrossAmountAsc')}</option>
              <option value="type-asc">{t('journal.sortTypeAsc')}</option>
              <option value="account-asc">{t('journal.sortAccountAsc')}</option>
              <option value="createdAt-desc">{t('journal.sortCreatedAtDesc')}</option>
            </select>
          </label>

          </FilterBar>
          <Link className={btnSecondary} to={appRoutes.data.import}>{t('transactionsOrch.import')}</Link>
          <span className="text-sm text-ui-text-secondary" role="status">{sortedRows.length} / {journalRowsCount}</span>
          <button type="button" className={btnPrimary} onClick={onOpenComposerForCreate}>+ {t('journal.newTransaction')}</button>
      </div>
      <div className="space-y-3">
        {transactions.length === 0 && (
          <EmptyState
            title={t('journal.noTransactionsTitle')}
            description={t('journal.noTransactionsDescription')}
            action={{
              label: t('journal.addTransaction'),
              onClick: onOpenComposerForCreate,
            }}
          />
        )}
        {transactions.length !== 0 && pagedRows.length === 0 && (
          <EmptyState
            title={t('journal.noMatchesTitle')}
            description={t('journal.noMatchesDescription')}
            action={{
              label: t('journal.resetFilters'),
              onClick: onResetJournalFilters,
            }}
          />
        )}
        {pagedRows.length > 0 && <table className="journal-list">
          <thead><tr>
            <th>{t('journal.tradeDate')}</th><th>{t('journal.type')}</th>
            <th>{t('journal.instrument')}</th><th>{t('journal.account')}</th>
            <th>{t('journal.grossAmount')}</th><th><span className="sr-only">{t('journal.edit')}</span></th>
          </tr></thead>
          <tbody>
            {pagedRows.map(({ transaction, accountName, instrumentName, instrumentSymbol }) => (
              <tr key={transaction.id} onClick={() => onDetails(transaction.id)}>
                <td><button type="button" aria-label={[t('ui.details'), formatDate(transaction.tradeDate), accountName, instrumentName].filter(Boolean).join(' · ')}>
                  {formatDate(transaction.tradeDate)}
                </button></td>
                <td>
                  <div className="badge-group">
                    <span className={[badge, txBadgeVariants[transaction.type as keyof typeof txBadgeVariants]].join(' ')}>
                      {labelTransactionType(transaction.type)}
                    </span>
                    {transaction.tradeDate > portfolioDay && <span className={[badge, badgeVariants.warning].join(' ')}>{t('journal.scheduled')}</span>}
                  </div>
                </td>
                <td data-empty={!instrumentName && !instrumentSymbol}>{instrumentName ?? instrumentSymbol ?? '—'}</td>
                <td>{accountName}</td>
                <td>{formatCurrency(transaction.grossAmount, transaction.currency)}</td>
                <td><button type="button" className={btnSecondary} onClick={event => {
                  event.stopPropagation()
                  onStartEditing(transaction)
                }}>{t('journal.edit')}</button></td>
              </tr>
            ))}
          </tbody>
        </table>}
        {journalRowsCount > 0 && (
          <div className="flex flex-wrap items-center gap-2">
            <label className="flex items-center gap-2">
              <span>{t('journal.rows')}</span>
              <select
                className={filterInput}
                value={journalFilters.pageSize}
                onChange={(event) => onUpdateJournalFilter('pageSize', event.target.value)}
              >
                <option value="10">10</option>
                <option value="25">25</option>
                <option value="50">50</option>
              </select>
            </label>

            <button
              type="button"
              className={btnSecondary}
              onClick={() => onSetCurrentPage((page) => Math.max(1, page - 1))}
              disabled={currentPage <= 1}
            >
              {t('journal.previous')}
            </button>
            <span>{formatMessage(t('journal.pageLabel'), { current: currentPage, total: totalPages })}</span>
            <button
              type="button"
              className={btnSecondary}
              onClick={() => onSetCurrentPage((page) => Math.min(totalPages, page + 1))}
              disabled={currentPage >= totalPages}
            >
              {t('journal.next')}
            </button>
          </div>
        )}
      </div>
    </div>
  )
}
