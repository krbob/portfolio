import { EmptyState, ErrorState, FadeIn, LoadingState, RefreshIndicator } from './ui'
import { useBackgroundRefreshing } from '../hooks/use-background-refreshing'
import { usePortfolioHoldings } from '../hooks/use-read-model'
import { t } from '../lib/messages'
import {
  useAccounts,
  useCreateTransaction,
  useDeleteTransaction,
  useInstruments,
  useTransactions,
  useUpdateTransaction,
} from '../hooks/use-write-model'
import { TransactionJournal } from '../screens/transactions/TransactionJournal'
import { appRoutes } from '../lib/routes'

export function TransactionsSection() {
  const accountsQuery = useAccounts()
  const instrumentsQuery = useInstruments()
  const transactionsQuery = useTransactions()
  const holdingsQuery = usePortfolioHoldings()
  const createTransactionMutation = useCreateTransaction()
  const updateTransactionMutation = useUpdateTransaction()
  const deleteTransactionMutation = useDeleteTransaction()

  const isRefreshing = useBackgroundRefreshing([accountsQuery, instrumentsQuery, transactionsQuery])
  const accountOptions = accountsQuery.data ?? []
  const instrumentOptions = instrumentsQuery.data ?? []
  const transactions = transactionsQuery.data ?? []

  const hasWorkspaceData =
    accountsQuery.data != null &&
    instrumentsQuery.data != null &&
    transactionsQuery.data != null
  const workspaceError =
    accountsQuery.error ??
    instrumentsQuery.error ??
    transactionsQuery.error

  function handleRetryWorkspace() {
    void Promise.all([
      accountsQuery.refetch(),
      instrumentsQuery.refetch(),
      transactionsQuery.refetch(),
    ])
  }

  if (
    !hasWorkspaceData &&
    (accountsQuery.isLoading ||
      instrumentsQuery.isLoading ||
      transactionsQuery.isLoading)
  ) {
    return (
      <LoadingState
        title={t('transactionsOrch.loadingTitle')}
        description={t('transactionsOrch.loadingDescription')}
        blocks={4}
      />
    )
  }

  if (!hasWorkspaceData && workspaceError) {
    return (
      <ErrorState
        title={t('transactionsOrch.errorTitle')}
        description={t('transactionsOrch.errorDescription')}
        onRetry={handleRetryWorkspace}
      />
    )
  }

  if (accountOptions.length === 0) {
    return (
      <EmptyState
        title={t('transactionsOrch.noAccountsTitle')}
        description={t('transactionsOrch.noAccountsDescription')}
        action={{ label: t('transactionsOrch.goToAccounts'), to: appRoutes.portfolio.accounts }}
      />
    )
  }

  return (
    <section className="space-y-6">
      <RefreshIndicator active={isRefreshing} />

      <FadeIn>
      <TransactionJournal
        accounts={accountOptions}
        instruments={instrumentOptions}
        transactions={transactions}
        holdingsQuery={holdingsQuery}
        createTransactionMutation={createTransactionMutation}
        updateTransactionMutation={updateTransactionMutation}
        deleteTransactionMutation={deleteTransactionMutation}
      />
      </FadeIn>
    </section>
  )
}
