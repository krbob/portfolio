import { useRowDetails } from '../hooks/use-row-details'
import { InvestorTable, SelectionDetails } from '../components/ui/InvestorTable'
import { CatalogActions, CatalogFallback } from '../components/CatalogActions'
import { useEffect, useMemo, useState } from 'react'
import { InstrumentsSection } from '../components/InstrumentsSection'
import { PageHeader } from '../components/layout'
import { Badge, Card, EmptyState, ErrorState, FadeIn, LoadingState, RefreshIndicator, SectionHeader, SortableHeader } from '../components/ui'
import { useAppMeta } from '../hooks/use-app-meta'
import { useBackgroundRefreshing } from '../hooks/use-background-refreshing'
import { usePortfolioHoldings } from '../hooks/use-read-model'
import { useInstruments } from '../hooks/use-write-model'
import { formatCurrencyPln } from '../lib/format'
import { useI18n } from '../lib/i18n'
import { labelAssetClass, labelInstrumentKind, labelValuationSource } from '../lib/labels'
import { t } from '../lib/messages'
import { holdingValue } from '../lib/valuation'
import { usePersistentState } from '../lib/persistence'
import {
  describeHoldingGainRate,
  formatHoldingQuantity,
  formatPortfolioGainDisplay,
  parsePortfolioNumber,
} from '../lib/portfolio-presentation'
import { buildStockAnalystAnalysisUrl } from '../lib/stock-analyst'
import { appLinkPreferencesForLocale } from '../lib/app-links'
import { badge, td, tdRight, tr } from '../lib/styles'
import { InstrumentDetailsCard } from './instruments/InstrumentsScreenSections'
import { buildInstrumentRows, compareRows, defaultSort, isSortState, labelInstrumentStatus, statusVariant } from './instruments/InstrumentsScreenModel'
import type { SortState } from './instruments/InstrumentsScreenModel'

const INSTRUMENTS_PREFERENCE_KEYS = {
  sortState: 'portfolio:view:instruments:sort-state',
} as const

export function InstrumentsScreen() {
  return (
    <>
      <PageHeader title={t('instrumentsScreen.title')}>
        <InstrumentsPageHeaderContent />
      </PageHeader>
      <InstrumentsManagement />
    </>
  )
}

function InstrumentsPageHeaderContent() {
  const instrumentsQuery = useInstruments()
  const holdingsQuery = usePortfolioHoldings()
  const catalog = useMemo(() => instrumentsQuery.data ?? [], [instrumentsQuery.data])
  const holdings = useMemo(() => holdingsQuery.data ?? [], [holdingsQuery.data])
  const rows = useMemo(() => buildInstrumentRows(catalog, holdings), [catalog, holdings])
  const totalValuePln = rows.some(row => row.totalCurrentValuePln == null)
    ? null : rows.reduce((sum, row) => sum + parsePortfolioNumber(row.totalCurrentValuePln), 0)

  if (instrumentsQuery.isLoading || holdingsQuery.isLoading || rows.length === 0) {
    return null
  }

  return (
    <>
      <Badge variant="default">
        {rows.length} {rows.length === 1 ? t('instrumentsScreen.instrumentBadgeSingular') : t('instrumentsScreen.instrumentBadge')}
      </Badge>
      {rows.length > 0 && (
        <span className="text-sm tabular-nums text-zinc-400">{formatCurrencyPln(totalValuePln)}</span>
      )}
    </>
  )
}

export function InstrumentsManagement() {
  const { language, localeTag } = useI18n()
  const appMetaQuery = useAppMeta()
  const instrumentsQuery = useInstruments()
  const holdingsQuery = usePortfolioHoldings()
  const isRefreshing = useBackgroundRefreshing([instrumentsQuery, holdingsQuery])

  const catalog = useMemo(() => instrumentsQuery.data ?? [], [instrumentsQuery.data])
  const holdings = useMemo(() => holdingsQuery.data ?? [], [holdingsQuery.data])
  const rows = useMemo(() => buildInstrumentRows(catalog, holdings), [catalog, holdings])
  const [detailKey, showDetails] = useRowDetails()
  const [sortState, setSortState] = usePersistentState<SortState>(INSTRUMENTS_PREFERENCE_KEYS.sortState, defaultSort, { validate: isSortState })
  const [selectedInstrumentId, setSelectedInstrumentId] = useState<string | null>(detailKey)
  const sortedRows = useMemo(() => [...rows].sort((left, right) => compareRows(left, right, sortState)), [rows, sortState])

  const selectedRow = sortedRows.find((row) => row.instrument.id === selectedInstrumentId) ?? sortedRows[0] ?? null
  const selectedHoldings = useMemo(
    () => holdings
      .filter((holding) => holding.instrumentId === selectedRow?.instrument.id)
      .sort((left, right) => parsePortfolioNumber(holdingValue(right)) - parsePortfolioNumber(holdingValue(left))),
    [holdings, selectedRow?.instrument.id],
  )


  const stockAnalystAnalysisUrl = buildStockAnalystAnalysisUrl(
    appMetaQuery.data?.stockAnalystUiUrl,
    selectedRow?.instrument.valuationSource === 'STOCK_ANALYST' ? selectedRow.instrument.symbol : null,
    appLinkPreferencesForLocale(localeTag),
  )

  useEffect(() => {
    if (instrumentsQuery.isLoading) return
    if (sortedRows.length === 0) {
      setSelectedInstrumentId(null)
      return
    }

    if (!selectedInstrumentId || !sortedRows.some((row) => row.instrument.id === selectedInstrumentId)) {
      setSelectedInstrumentId(sortedRows[0]?.instrument.id ?? null)
    }
  }, [sortedRows, selectedInstrumentId, instrumentsQuery.isLoading])

  const actions = <CatalogActions selected={selectedRow?.instrument.id} add={t('instruments.addInstrument')} edit={t('instruments.editInstrument')}
    render={(id, editor) => <InstrumentsSection instrument={catalog.find(item => item.id === id)} {...editor} />} />
  if (holdingsQuery.isError && instrumentsQuery.data) {
    return <CatalogFallback retry={() => void holdingsQuery.refetch()}>
      {actions}
      {catalog.map(item => <button key={item.id} className="block p-3" aria-pressed={item.id === selectedRow?.instrument.id}
        onClick={() => setSelectedInstrumentId(item.id)}>{item.name} · {item.symbol} · {item.id}</button>)}
    </CatalogFallback>
  }

  if (instrumentsQuery.isLoading || holdingsQuery.isLoading) {
    return (
      <LoadingState
        title={t('instrumentsScreen.loadingTitle')}
        description={t('instrumentsScreen.loadingDescription')}
        blocks={4}
      />
    )
  }

  if (instrumentsQuery.isError || holdingsQuery.isError) {
    return (
      <ErrorState
        title={t('instrumentsScreen.errorTitle')}
        description={t('instrumentsScreen.errorDescription')}
        onRetry={() => {
          void Promise.all([instrumentsQuery.refetch(), holdingsQuery.refetch()])
        }}
      />
    )
  }

  return (
    <>
      <RefreshIndicator active={isRefreshing} />
      <FadeIn>
      {actions}
      <div className="catalog-grid">
          <Card flush>
            <div className="border-b border-zinc-800 px-5 py-4">
              <SectionHeader
                title={t('instrumentsScreen.instrumentOverview')}
              />
            </div>

            {rows.length === 0 ? (
              <div className="p-5">
                <EmptyState
                  title={t('instrumentsScreen.noInstrumentsTitle')}
                  description={t('instrumentsScreen.noInstrumentsDescription')}
                />
              </div>
            ) : (
              <InvestorTable>
                <table className="min-w-full">
                  <thead className="bg-zinc-950/30">
                    <tr>
                      <SortableHeader sort={sortState} field="instrumentName" label={t('instrumentsScreen.instrumentColumn')} onToggle={setSortState} />
                      <SortableHeader sort={sortState} field="catalog" label={t('instrumentsScreen.catalogColumn')} onToggle={setSortState} />
                      <SortableHeader sort={sortState} field="accountCount" label={t('instrumentsScreen.accountsColumn')} onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="quantity" label={t('instrumentsScreen.quantityColumn')} onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="totalCurrentValuePln" label={t('instrumentsScreen.valueColumn')} onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="totalUnrealizedGainPln" label="P/L" onToggle={setSortState} align="right" />
                      <SortableHeader sort={sortState} field="status" label={t('instrumentsScreen.statusColumn')} onToggle={setSortState} align="right" />
                    </tr>
                  </thead>
                  <tbody>
                    {sortedRows.map((row) => {
                      const isSelected = selectedRow?.instrument.id === row.instrument.id
                      return (
                        <tr
                          className={`${tr} cursor-pointer focus-visible:outline focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-blue-400 ${isSelected ? 'bg-blue-500/10 ring-1 ring-inset ring-blue-500/30' : ''}`}
                          key={row.instrument.id}
                          aria-selected={isSelected}
                          onClick={() => { showDetails(row.instrument.id); setSelectedInstrumentId(row.instrument.id) }}
                          onKeyDown={(event) => {
                            if (event.key === 'Enter' || event.key === ' ') {
                              event.preventDefault()
                              showDetails(row.instrument.id)
                              setSelectedInstrumentId(row.instrument.id)
                            }
                          }}
                          tabIndex={0}
                        >
                          <td className={td}>
                            <div>
                              <p className="font-medium text-zinc-100">{row.instrument.name}</p>
                              {catalog.some(item => item.name === row.instrument.name && item.id !== row.instrument.id) && <small>{row.instrument.id}</small>}
                              <p className="text-xs text-zinc-400">
                                {row.instrument.symbol ? `${row.instrument.symbol} · ` : ''}
                                {row.instrument.currency}
                              </p>
                            </div>
                          </td>
                          <td className={td}>
                            <div>
                              <p className="text-zinc-200">
                                {labelInstrumentKind(row.instrument.kind)} · {labelAssetClass(row.instrument.assetClass)}
                              </p>
                              <p className="text-xs text-zinc-400">
                                {labelValuationSource(row.instrument.valuationSource)}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className="tabular-nums text-zinc-100">{row.accountCount}</p>
                              <p className="text-xs text-zinc-400">
                                {row.accountCount === 0
                                  ? t('instrumentsScreen.catalogOnly')
                                  : t('instrumentsScreen.activeAccounts')}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className="tabular-nums text-zinc-100">{row.accountCount === 0 ? '0' : formatHoldingQuantity(row.quantity)}</p>
                              <p className="text-xs text-zinc-400">
                                {row.transactionCount} {t('instrumentsScreen.transactions')}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className="tabular-nums text-zinc-100">{formatCurrencyPln(row.totalCurrentValuePln)}</p>
                              <p className="text-xs text-zinc-400">
                                {t('instrumentsScreen.costBasis')} {formatCurrencyPln(row.totalBookValuePln)}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <div>
                              <p className={`tabular-nums ${
                                row.totalUnrealizedGainPln == null || row.valuedHoldingCount === 0
                                  ? 'text-zinc-400'
                                  : row.totalUnrealizedGainPln >= 0
                                    ? 'text-emerald-400'
                                    : 'text-red-400'
                              }`}>
                                {formatPortfolioGainDisplay(row.totalUnrealizedGainPln, row.valuedHoldingCount, language)}
                              </p>
                              <p className="text-xs text-zinc-400">
                                {describeHoldingGainRate(row.holdingCount, row.valuedHoldingCount, row.gainPct, language)}
                              </p>
                            </div>
                          </td>
                          <td className={tdRight}>
                            <span className={`${badge} ${statusVariant(row.status)}`}>
                              {labelInstrumentStatus(row.status)}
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

          <SelectionDetails open={detailKey != null && detailKey === selectedInstrumentId} onClose={() => showDetails(null)} token={selectedRow?.instrument.id}>
            {selectedRow && (
              <div>
                <InstrumentDetailsCard
                  row={selectedRow}
                  holdings={selectedHoldings}
                  language={language}
                  analysisUrl={stockAnalystAnalysisUrl}
                />
              </div>
            )}
          </SelectionDetails>
      </div>
      </FadeIn>
    </>
  )
}
