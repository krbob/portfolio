import type { PortfolioAccountSummary, PortfolioDailyHistory, PortfolioHolding, PortfolioOverview, PortfolioReturnPeriod, PortfolioReturns } from '../api/read-model'

export function isMarketValuationState(value: string | null | undefined) {
  return value === 'MARK_TO_MARKET' || value === 'STALE'
}

export function isBookOnlyValuationState(value: string | null | undefined) {
  return value === 'BOOK_ONLY'
}

export function isMarketValuedStatus(value: string | null | undefined) {
  return value === 'VALUED' || value === 'STALE'
}

type Balance = PortfolioOverview | PortfolioAccountSummary

// A partial response from an older server may predate the per-balance flags.
function conversionsComplete(summary: Balance, field: 'cashBalanceComplete' | 'netContributionsComplete') {
  return summary[field] ?? ('missingFxTransactions' in summary
    ? !summary.missingFxTransactions
    : summary.valuationState !== 'PARTIALLY_VALUED')
}

export function cashComplete(summary: Balance) {
  return conversionsComplete(summary, 'cashBalanceComplete') && !summary.cashBalances?.some(item => item.conversionComplete === false)
}

// The legacy investment sum can fall back to a partial book cost when a quote is missing.
// Only present a standalone market value if every holding has been priced.
export function investedValue(summary: Balance) {
  if (!cashComplete(summary) && (!summary.activeHoldingCount || summary.valuedHoldingCount !== summary.activeHoldingCount)) {
    return null
  }
  return summary.investedCurrentValuePln
}

export function contributionsComplete(summary: Balance) {
  return conversionsComplete(summary, 'netContributionsComplete') && !summary.netContributionBalances?.some(item => item.conversionComplete === false)
}

export function hasReliableGain(summary: Balance) {
  return summary.costBasisComplete !== false && cashComplete(summary) && isMarketValuationState(summary.valuationState) &&
    summary.activeHoldingCount === summary.valuedHoldingCount &&
    !('unsupportedCorrectionTransactions' in summary && summary.unsupportedCorrectionTransactions)
}

export function holdingValue(holding: PortfolioHolding) {
  return holding.currentValuePln ?? (holding.costBasisComplete === false ? null : holding.bookValuePln)
}

export function holdingGain(holding: PortfolioHolding) {
  return holding.costBasisComplete === false || !isMarketValuedStatus(holding.valuationStatus)
    ? null : holding.unrealizedGainPln
}

// Both endpoints may independently serve a saved preview. Never combine incomplete inputs.
export function hasReliableReturns(history?: PortfolioDailyHistory, returns?: PortfolioReturns) {
  return !!history?.points.length && isMarketValuationState(history.valuationState) &&
    !history.missingFxTransactions && !history.unsupportedCorrectionTransactions &&
    history.points.every(point => point.valuedHoldingCount === point.activeHoldingCount) &&
    returns?.returnInputsComplete !== false
}

export function periodAvailable(inputsComplete: boolean, period?: PortfolioReturnPeriod | null) {
  return inputsComplete && !period?.breakdown?.skippedFxTransactionCount
}
