import { useRowDetails } from '../hooks/use-row-details'
import { InvestorTable, SelectionDetails } from '../components/ui/InvestorTable'
import { useAccounts } from '../hooks/use-write-model'
import { CatalogActions, CatalogFallback } from '../components/CatalogActions'
import { useEffect, useMemo, useState } from 'react'
import type { PortfolioAccountSummary } from '../api/read-model'
import { AccountsSection } from '../components/AccountsSection'
import { PageHeader } from '../components/layout'
import { Card, EmptyState, FadeIn, LoadingState, RefreshIndicator, SectionHeader, SortableHeader } from '../components/ui'
import type { SortState, SortDirection } from '../components/ui'
import { useBackgroundRefreshing } from '../hooks/use-background-refreshing'
import { usePortfolioAccounts, usePortfolioHoldings } from '../hooks/use-read-model'
import { formatCurrencyPln, formatPercent } from '../lib/format'
import { useI18n } from '../lib/i18n'
import { labelAccountType } from '../lib/labels'
import { t } from '../lib/messages'
import { cashComplete, investedValue, hasReliableGain, holdingValue } from '../lib/valuation'
import { usePersistentState } from '../lib/persistence'
import {
  calculateGainPct,
  describeHoldingGainRate,
  formatBalance,
  formatPortfolioGainDisplay,
  labelPortfolioValuationState,
  parsePortfolioNumber,
  portfolioValuationStateVariant,
} from '../lib/portfolio-presentation'
import { AccountDetailsCard } from './accounts/AccountsScreenSections'
import { badge, td, tdRight, thRight, tr } from '../lib/styles'

type AccountSortField =
  | 'accountName'
  | 'type'
  | 'holdingCount'
  | 'cashBalancePln'
  | 'totalCurrentValuePln'
  | 'unrealizedGainPln'

type AccountsSortState = SortState<AccountSortField>

const defaultSort: AccountsSortState = { field: 'totalCurrentValuePln', direction: 'desc' }

const ACCOUNTS_PREFERENCE_KEYS = {
  sortState: 'portfolio:view:accounts:sort-state',
} as const

export function AccountsScreen() {
  return (
    <>
      <PageHeader title={t('accountsScreen.title')} />
      <AccountsContent />
    </>
  )
}

export function AccountsContent() {
  const { language } = useI18n()
  const accountsQuery = usePortfolioAccounts()
  const holdingsQuery = usePortfolioHoldings()
  const isRefreshing = useBackgroundRefreshing([accountsQuery, holdingsQuery])
  const accounts = useMemo(() => accountsQuery.data ?? [], [accountsQuery.data])
  const holdings = useMemo(() => holdingsQuery.data ?? [], [holdingsQuery.data])
  const [detailKey, showDetails] = useRowDetails()
  const [sortState, setSortState] = usePersistentState<AccountsSortState>(ACCOUNTS_PREFERENCE_KEYS.sortState, defaultSort, { validate: isAccountsSortState })
  const [selectedAccountId, setSelectedAccountId] = useState<string | null>(detailKey)
  const catalogQuery = useAccounts()
  const catalog = catalogQuery.data ?? []
  const sortedAccounts = useMemo(
    () => [...accounts].sort((a, b) => compareAccounts(a, b, sortState)),
    [accounts, sortState],
  )
  const weightsAvailable = accounts.every(cashComplete)
  const selectedAccount = sortedAccounts.find((account) => account.accountId === selectedAccountId) ?? sortedAccounts[0] ?? null
  const selectedAccountHoldings = useMemo(
    () => holdings
      .filter((holding) => holding.accountId === selectedAccount?.accountId)
      .sort((left, right) => parsePortfolioNumber(holdingValue(right)) - parsePortfolioNumber(holdingValue(left))),
    [holdings, selectedAccount?.accountId],
  )

  useEffect(() => {
    if (accountsQuery.isError || holdingsQuery.isError) return
    if (accountsQuery.isLoading) return
    if (sortedAccounts.length === 0) {
      setSelectedAccountId(null)
      return
    }

    if (!selectedAccountId || !sortedAccounts.some((account) => account.accountId === selectedAccountId)) {
      setSelectedAccountId(sortedAccounts[0]?.accountId ?? null)
    }
  }, [sortedAccounts, selectedAccountId, accountsQuery.isError, holdingsQuery.isError, accountsQuery.isLoading])

  const selected = catalog.find(item => item.id === (selectedAccountId ?? selectedAccount?.accountId))
  const actions = <CatalogActions selected={selected?.id} add={t('accounts.addAccount')} edit={t('ui.editAccount')}
    render={(id, editor) => <AccountsSection account={catalog.find(item => item.id === id)} {...editor} />} />
  if (accountsQuery.isError || holdingsQuery.isError) {
    return <CatalogFallback retry={() => void Promise.all([accountsQuery.refetch(), holdingsQuery.refetch(), catalogQuery.refetch()])}>
      {actions}
      {catalogQuery.isError && <p role="alert">{t('accountsScreen.errorTitle')}</p>}
      {catalog.map(account => <button key={account.id} className="block p-3" aria-pressed={account.id === selectedAccountId}
        onClick={() => setSelectedAccountId(account.id)}>{account.name} · {account.institution} · {account.id}</button>)}
    </CatalogFallback>
  }
  if (accountsQuery.isLoading || holdingsQuery.isLoading) {
    return <LoadingState title={t('accountsScreen.loadingTitle')} description={t('accountsScreen.loadingDescription')} blocks={4} />
  }

  return (
    <>
      <RefreshIndicator active={isRefreshing} />
      <FadeIn>
      {catalogQuery.isError && <button className="mb-2" onClick={() => void catalogQuery.refetch()}>{t('ui.editAccount')} · {t('common.retry')}</button>}
      {actions}
      <div className="catalog-grid">
          <Card flush>
            <div className="border-b border-zinc-800 px-5 py-4">
              <SectionHeader
                title={t('accountsScreen.accountOverview')}
              />
            </div>

            {accounts.length === 0 ? (
              <div className="p-5">
                <EmptyState
                  title={t('accountsScreen.noAccountsTitle')}
                  description={t('accountsScreen.noAccountsDescription')}
                />
              </div>
            ) : (
              <InvestorTable>
                <table className="min-w-full">
                  <thead className="bg-zinc-950/30">
                    <tr>
                      <SortableHeader sort={sortState} field="accountName" label={t('accountsScreen.accountColumn')} onToggle={setSortState} />
                      <SortableHeader sort={sortState} field="type" label={t('accountsScreen.type')} onToggle={setSortState} />
                      <SortableHeader sort={sortState} field="holdingCount" label={t('accountsScreen.holdingsColumn')} onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="cashBalancePln" label={t('accountsScreen.cash')} onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="totalCurrentValuePln" label={t('accountsScreen.value')} onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="unrealizedGainPln" label={t('accountsScreen.pl')} onToggle={setSortState} align="right" />
                      <th className={thRight}>{t('accountsScreen.statusColumn')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {sortedAccounts.map((account) => {
                      const gainAvailable = hasReliableGain(account)
                      const gainPct = gainAvailable ? calculateGainPct(account.totalCurrentValuePln, account.totalBookValuePln) : null
                      const isSelected = selectedAccount?.accountId === account.accountId
                      return (
                        <tr
                          className={`${tr} cursor-pointer focus-visible:outline focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-blue-400 ${isSelected ? 'bg-blue-500/10 ring-1 ring-inset ring-blue-500/30' : ''}`}
                          key={account.accountId}
                          aria-selected={isSelected}
                          onClick={() => { setSelectedAccountId(account.accountId); showDetails(account.accountId) }}
                          onKeyDown={(event) => {
                            if (event.key === 'Enter' || event.key === ' ') {
                              event.preventDefault()
                              setSelectedAccountId(account.accountId)
                              showDetails(account.accountId)
                            }
                          }}
                          tabIndex={0}
                        >
                          <td className={td}>
                            <div>
                              <p className="font-medium text-zinc-100">{account.accountName}</p>
                              {accounts.some(item => item.accountName === account.accountName && item.accountId !== account.accountId) && <small>{account.accountId}</small>}
                              <p className="text-xs text-zinc-400">
                                {account.institution} · {account.baseCurrency}
                              </p>
                            </div>
                          </td>
                          <td className={td}>
                            <div>
                              <p className="text-zinc-200">{labelAccountType(account.type)}</p>
                              <p className="text-xs text-zinc-400">
                                {formatPercent(weightsAvailable ? account.portfolioWeightPct : null)} {t('accountsScreen.ofPortfolio')}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className="tabular-nums text-zinc-100">{account.activeHoldingCount}</p>
                              <p className="text-xs text-zinc-400">
                                {account.valuedHoldingCount}/{account.activeHoldingCount} {t('accountsScreen.marketBacked')}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className="tabular-nums text-zinc-100">{formatBalance(account, 'cash')}</p>
                              <p className="text-xs text-zinc-400">
                                {t('accountsScreen.netContributions')} {formatBalance(account, 'contributions')}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className="tabular-nums text-zinc-100">{formatCurrencyPln(cashComplete(account) ? account.totalCurrentValuePln : null)}</p>
                              <p className="text-xs text-zinc-400">
                                {t('accountsScreen.invested')} {formatCurrencyPln(investedValue(account))}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className={`tabular-nums ${
                                !gainAvailable || account.valuedHoldingCount === 0
                                  ? 'text-zinc-400'
                                  : parsePortfolioNumber(account.totalUnrealizedGainPln) >= 0
                                    ? 'text-emerald-400'
                                    : 'text-red-400'
                              }`}>
                                {formatPortfolioGainDisplay(gainAvailable ? parsePortfolioNumber(account.totalUnrealizedGainPln) : null, account.valuedHoldingCount, language)}
                              </p>
                              <p className="text-xs text-zinc-400">
                                {describeHoldingGainRate(account.activeHoldingCount, account.valuedHoldingCount, gainPct, language)}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <span className={`${badge} ${portfolioValuationStateVariant(account.valuationState)}`}>
                              {labelPortfolioValuationState(account.valuationState, language)}
                            </span>
                          </td>
                        </tr>
                      )
                    })}
                  </tbody>
                </table>
              </InvestorTable>
            )}
          </Card>

          <SelectionDetails open={detailKey != null && detailKey === selectedAccountId} onClose={() => showDetails(null)} token={selectedAccount?.accountId}>
            {selectedAccount && (
              <AccountDetailsCard
                account={selectedAccount}
                holdings={selectedAccountHoldings}
                language={language}
              />
            )}
          </SelectionDetails>
      </div>
      </FadeIn>
    </>
  )
}

function isAccountSortField(value: unknown): value is AccountSortField {
  return value === 'accountName'
    || value === 'type'
    || value === 'holdingCount'
    || value === 'cashBalancePln'
    || value === 'totalCurrentValuePln'
    || value === 'unrealizedGainPln'
}

function isSortDirection(value: unknown): value is SortDirection {
  return value === 'asc' || value === 'desc'
}

function isAccountsSortState(value: unknown): value is AccountsSortState {
  if (typeof value !== 'object' || value == null) {
    return false
  }

  const candidate = value as Partial<AccountsSortState>
  return isAccountSortField(candidate.field) && isSortDirection(candidate.direction)
}

function compareAccounts(a: PortfolioAccountSummary, b: PortfolioAccountSummary, sort: AccountsSortState) {
  const f = sort.direction === 'asc' ? 1 : -1
  switch (sort.field) {
    case 'accountName': return f * a.accountName.localeCompare(b.accountName)
    case 'type': return f * labelAccountType(a.type).localeCompare(labelAccountType(b.type))
    case 'holdingCount': return f * (a.activeHoldingCount - b.activeHoldingCount)
    case 'cashBalancePln': return f * (parsePortfolioNumber(a.cashBalancePln) - parsePortfolioNumber(b.cashBalancePln))
    case 'totalCurrentValuePln': return f * (parsePortfolioNumber(a.totalCurrentValuePln) - parsePortfolioNumber(b.totalCurrentValuePln))
    case 'unrealizedGainPln': {
      if (!hasReliableGain(a) || !hasReliableGain(b)) return Number(hasReliableGain(b)) - Number(hasReliableGain(a))
      return f * (parsePortfolioNumber(a.totalUnrealizedGainPln) - parsePortfolioNumber(b.totalUnrealizedGainPln))
    }
    default: return 0
  }
}
